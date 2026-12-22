package dev.squadup.wallet.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import dev.squadup.wallet.IntegrationTest;
import dev.squadup.wallet.gateway.PaymentGateway.GatewayRefund;
import dev.squadup.wallet.gateway.PaymentGateway.RefundStatus;
import dev.squadup.wallet.wallet.WalletModels.RefundState;
import dev.squadup.wallet.wallet.WalletModels.RefundView;

/** A time-out is resolved by asking the gateway, never by sending a second refund. */
class RefundSenderTest extends IntegrationTest {

    /** A gateway that can be down, or accept a refund and then time out before answering. */
    static class FlakyGateway implements PaymentGateway {
        final Map<String, GatewayRefund> refunds = new ConcurrentHashMap<>();
        final Map<String, AtomicInteger> sends = new ConcurrentHashMap<>();
        volatile boolean down;
        volatile boolean timeOutAfterAccepting;

        @Override
        public Payment createPayment(PaymentRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public GatewayRefund sendRefund(RefundRequest request) {
            sends.computeIfAbsent(request.idempotencyKey(), k -> new AtomicInteger()).incrementAndGet();
            if (down) {
                throw new GatewayUnavailableException("connection refused", null);
            }
            GatewayRefund refund = refunds.computeIfAbsent(request.idempotencyKey(),
                    k -> new GatewayRefund("re_" + k, RefundStatus.PENDING));
            if (timeOutAfterAccepting) {
                throw new GatewayUnavailableException("read timed out", null);
            }
            return refund;
        }

        @Override
        public Optional<GatewayRefund> findRefund(String idempotencyKey) {
            if (down) {
                throw new GatewayUnavailableException("connection refused", null);
            }
            return Optional.ofNullable(refunds.get(idempotencyKey));
        }
    }

    @Autowired
    TransactionTemplate tx;

    FlakyGateway gateway;
    RefundSender sender;

    @BeforeEach
    void setUp() {
        // The database is shared by all test classes: park their leftover refunds so only this test's are due.
        jdbc.sql("UPDATE refunds SET next_attempt_at = now() + interval '1 day' WHERE state IN ('REQUESTED', 'SENT')").update();
        gateway = new FlakyGateway();
        sender = new RefundSender(jdbc, tx, gateway, wallet);
    }

    @Test
    void aRefundAcceptedThenTimedOutIsFoundNotResent() {
        RefundView refund = requestRefund();
        gateway.timeOutAfterAccepting = true;

        sender.processDue();
        assertThat(state(refund)).isEqualTo(RefundState.REQUESTED);

        gateway.timeOutAfterAccepting = false;
        makeDue(refund);
        sender.processDue();

        assertThat(state(refund)).isEqualTo(RefundState.SENT);
        assertThat(sendsFor(refund)).isEqualTo(1);
    }

    @Test
    void aRefundTheGatewayNeverReceivedIsSentAgainWithTheSameKey() {
        RefundView refund = requestRefund();
        gateway.down = true;

        sender.processDue();
        gateway.down = false;
        makeDue(refund);
        sender.processDue();

        assertThat(state(refund)).isEqualTo(RefundState.SENT);
        assertThat(sendsFor(refund)).isEqualTo(2);
        assertThat(gateway.refunds).containsKey(key(refund));
    }

    @Test
    void aSentRefundWhoseWebhookNeverCameIsReconciled() {
        RefundView refund = requestRefund();
        sender.processDue();
        assertThat(state(refund)).isEqualTo(RefundState.SENT);

        gateway.refunds.computeIfPresent(key(refund), (k, r) -> new GatewayRefund(r.gatewayRef(), RefundStatus.SUCCEEDED));
        makeDue(refund);
        sender.processDue();

        assertThat(state(refund)).isEqualTo(RefundState.CONFIRMED);
        assertThat(sendsFor(refund)).isEqualTo(1);
    }

    private RefundView requestRefund() {
        var squad = people(1);
        UUID id = newSquad(squad);
        topUp(id, squad.getFirst(), 1_000);
        wallet.leave(id, squad.getFirst());
        return wallet.refunds(id).getFirst();
    }

    private void makeDue(RefundView refund) {
        jdbc.sql("UPDATE refunds SET next_attempt_at = now() - interval '1 second' WHERE id = :id").param("id", refund.id()).update();
    }

    private RefundState state(RefundView refund) {
        return RefundState.valueOf(jdbc.sql("SELECT state FROM refunds WHERE id = :id").param("id", refund.id())
                .query(String.class).single());
    }

    private String key(RefundView refund) {
        return jdbc.sql("SELECT idempotency_key FROM refunds WHERE id = :id").param("id", refund.id()).query(String.class).single();
    }

    private int sendsFor(RefundView refund) {
        AtomicInteger count = gateway.sends.get(key(refund));
        return count == null ? 0 : count.get();
    }
}
