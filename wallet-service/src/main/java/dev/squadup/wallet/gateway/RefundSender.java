package dev.squadup.wallet.gateway;

import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import dev.squadup.wallet.gateway.PaymentGateway.GatewayRefund;
import dev.squadup.wallet.gateway.PaymentGateway.RefundRequest;
import dev.squadup.wallet.wallet.WalletService;

/**
 * Sends requested refunds to the gateway and reconciles sent ones whose webhook never came.
 *
 * <p>Each due refund is claimed in a short transaction (which also pushes its next attempt back),
 * then the gateway is called outside any transaction. After a failed or timed-out attempt, the next
 * attempt first asks the gateway whether it already has the refund, and only sends if it does not:
 * a time-out is never answered with a second refund. The idempotency key is the same on every try.
 */
@Component
public class RefundSender {

    record DueRefund(long id, String idempotencyKey, long amountCents, String state, int attempts, String paymentId) {
    }

    private static final Logger log = LoggerFactory.getLogger(RefundSender.class);
    private static final int BATCH = 20;

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PaymentGateway gateway;
    private final WalletService wallet;

    public RefundSender(JdbcClient jdbc, TransactionTemplate tx, PaymentGateway gateway, WalletService wallet) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.gateway = gateway;
        this.wallet = wallet;
    }

    /** Handles every refund that is due now; returns how many were looked at. */
    public int processDue() {
        List<DueRefund> due = tx.execute(status -> claimDue());
        if (due == null) {
            return 0;
        }
        due.forEach(this::process);
        return due.size();
    }

    void process(DueRefund refund) {
        try {
            boolean mayAlreadyBeAtGateway = refund.attempts() > 0 || "SENT".equals(refund.state());
            if (mayAlreadyBeAtGateway) {
                Optional<GatewayRefund> known = gateway.findRefund(refund.idempotencyKey());
                if (known.isPresent()) {
                    apply(refund, known.get());
                    return;
                }
                if ("SENT".equals(refund.state())) {
                    log.error("Refund {} is SENT but the gateway does not know it; needs an admin", refund.id());
                    return;
                }
            }
            apply(refund, gateway.sendRefund(new RefundRequest(refund.idempotencyKey(), refund.paymentId(),
                    refund.amountCents(), refund.id())));
        } catch (PaymentGateway.GatewayUnavailableException e) {
            log.warn("Refund {} attempt {} did not complete ({}); will check its status next time",
                    refund.id(), refund.attempts() + 1, e.getMessage());
        }
    }

    private void apply(DueRefund refund, GatewayRefund result) {
        switch (result.status()) {
            case PENDING -> wallet.markRefundSent(refund.id(), result.gatewayRef());
            case SUCCEEDED -> {
                wallet.markRefundSent(refund.id(), result.gatewayRef());
                wallet.confirmRefund(refund.id());
            }
            case FAILED -> wallet.failRefund(refund.id());
        }
    }

    private List<DueRefund> claimDue() {
        List<DueRefund> due = jdbc.sql("""
                        SELECT r.id, r.idempotency_key, r.amount_cents, r.state, r.attempts, t.gateway_payment_id
                        FROM refunds r JOIN topups t ON t.id = r.topup_id
                        WHERE r.state IN ('REQUESTED', 'SENT') AND coalesce(r.next_attempt_at, r.created_at) <= now()
                        ORDER BY r.id LIMIT :limit
                        FOR UPDATE OF r SKIP LOCKED""")
                .param("limit", BATCH)
                .query((rs, n) -> new DueRefund(rs.getLong("id"), rs.getString("idempotency_key"), rs.getLong("amount_cents"),
                        rs.getString("state"), rs.getInt("attempts"), rs.getString("gateway_payment_id")))
                .list();
        if (!due.isEmpty()) {
            // Exponential backoff: 2, 4, 8 ... seconds, at most 5 minutes.
            jdbc.sql("""
                            UPDATE refunds SET attempts = attempts + 1,
                                   next_attempt_at = now() + least(power(2, attempts + 1), 300) * interval '1 second'
                            WHERE id IN (:ids)""")
                    .param("ids", due.stream().map(DueRefund::id).toList())
                    .update();
        }
        return due;
    }
}
