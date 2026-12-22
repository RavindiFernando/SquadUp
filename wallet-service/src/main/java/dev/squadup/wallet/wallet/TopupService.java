package dev.squadup.wallet.wallet;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import dev.squadup.wallet.gateway.PaymentGateway;
import dev.squadup.wallet.gateway.PaymentGateway.Payment;
import dev.squadup.wallet.gateway.PaymentGateway.PaymentRequest;
import dev.squadup.wallet.ledger.LedgerRepository;
import dev.squadup.wallet.ledger.Money;
import dev.squadup.wallet.wallet.WalletExceptions.Conflict;
import dev.squadup.wallet.wallet.WalletExceptions.NotFound;
import dev.squadup.wallet.wallet.WalletModels.TopupMethod;

/**
 * Starts a top-up: checks the per-member cap, records an intent, then asks the gateway for a
 * payment the member completes at checkout. The money is credited only when the gateway's signed
 * webhook arrives ({@link WalletService#confirmTopup}).
 */
@Service
public class TopupService {

    public record TopupIntent(long intentId, String paymentId, String checkoutUrl, long amountCents) {
    }

    /** 422: the top-up would take the member over the per-plan cap. */
    public static class TopupCapExceeded extends RuntimeException {
        public TopupCapExceeded(String message) {
            super(message);
        }
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final WalletRepository wallets;
    private final LedgerRepository accounts;
    private final PaymentGateway gateway;
    private final long capCents;
    private final Duration intentTtl;

    public TopupService(JdbcClient jdbc, TransactionTemplate tx, WalletRepository wallets, LedgerRepository accounts,
                        PaymentGateway gateway,
                        @Value("${squadup.wallet.topup-cap-cents}") long capCents,
                        @Value("${squadup.wallet.topup-intent-ttl}") Duration intentTtl) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.wallets = wallets;
        this.accounts = accounts;
        this.gateway = gateway;
        this.capCents = capCents;
        this.intentTtl = intentTtl;
    }

    public TopupIntent start(UUID squadId, UUID memberId, TopupMethod method, long amountCents) {
        if (amountCents <= 0) {
            throw new IllegalArgumentException("A top-up must be positive");
        }
        long intentId = tx.execute(status -> recordIntent(squadId, memberId, method, amountCents));

        Payment payment;
        try {
            payment = gateway.createPayment(new PaymentRequest("intent-" + intentId, amountCents, method.name(),
                    Map.of("squadId", squadId.toString(), "memberId", memberId.toString(), "intentId", Long.toString(intentId))));
        } catch (PaymentGateway.GatewayUnavailableException e) {
            jdbc.sql("UPDATE topup_intents SET status = 'EXPIRED' WHERE id = :id").param("id", intentId).update();
            throw e;
        }
        jdbc.sql("UPDATE topup_intents SET payment_id = :paymentId, checkout_url = :url WHERE id = :id")
                .param("paymentId", payment.paymentId()).param("url", payment.checkoutUrl()).param("id", intentId).update();
        return new TopupIntent(intentId, payment.paymentId(), payment.checkoutUrl(), amountCents);
    }

    private long recordIntent(UUID squadId, UUID memberId, TopupMethod method, long amountCents) {
        String status = wallets.lockWalletShared(squadId).orElseThrow(() -> new NotFound("No wallet for squad " + squadId));
        if (!"OPEN".equals(status)) {
            throw new Conflict("The wallet for squad " + squadId + " is closed");
        }
        var member = accounts.findAccount("member:" + squadId + ":" + memberId)
                .orElseThrow(() -> new NotFound("Member " + memberId + " is not in squad " + squadId));
        if (member.closed()) {
            throw new Conflict("Member " + memberId + " has left squad " + squadId);
        }
        // Serialises this member's top-up starts, so two at once cannot both slip under the cap.
        accounts.lockBalances(java.util.List.of(member.id()));

        long committed = jdbc.sql("""
                        SELECT (SELECT coalesce(sum(amount_cents), 0) FROM topups
                                WHERE squad_id = :squadId AND member_id = :memberId)
                             + (SELECT coalesce(sum(amount_cents), 0) FROM topup_intents
                                WHERE squad_id = :squadId AND member_id = :memberId AND status = 'PENDING' AND expires_at > now())""")
                .param("squadId", squadId).param("memberId", memberId).query(Long.class).single();
        if (committed + amountCents > capCents) {
            throw new TopupCapExceeded("Top-ups are capped at " + Money.rupees(capCents) + " per member per plan; "
                    + "you can add up to " + Money.rupees(Math.max(0, capCents - committed)) + " more");
        }
        return jdbc.sql("""
                        INSERT INTO topup_intents (squad_id, member_id, method, amount_cents, expires_at)
                        VALUES (:squadId, :memberId, :method, :amount, now() + :ttl * interval '1 second')
                        RETURNING id""")
                .param("squadId", squadId).param("memberId", memberId).param("method", method.name())
                .param("amount", amountCents).param("ttl", intentTtl.toSeconds())
                .query(Long.class).single();
    }
}
