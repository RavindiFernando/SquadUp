package dev.squadup.wallet.wallet;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import dev.squadup.wallet.refund.RefundAllocator.RefundableTopup;
import dev.squadup.wallet.wallet.WalletModels.ActivityItem;
import dev.squadup.wallet.wallet.WalletModels.ActivityKind;
import dev.squadup.wallet.wallet.WalletModels.RefundState;
import dev.squadup.wallet.wallet.WalletModels.RefundView;
import dev.squadup.wallet.wallet.WalletModels.TopupMethod;

/** SQL for squad wallets, top-ups, refunds, reservations and spends. */
@Repository
public class WalletRepository {

    public record ReservationRow(long id, UUID squadId, UUID memberId, String sagaId, long amountCents) {
    }

    private final JdbcClient jdbc;

    public WalletRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insertWalletIfAbsent(UUID squadId, UUID leadId) {
        jdbc.sql("INSERT INTO squad_wallets (squad_id, lead_id) VALUES (:id, :leadId) ON CONFLICT DO NOTHING")
                .param("id", squadId).param("leadId", leadId).update();
    }

    public void markIntentSucceeded(String paymentId) {
        jdbc.sql("UPDATE topup_intents SET status = 'SUCCEEDED' WHERE payment_id = :paymentId")
                .param("paymentId", paymentId).update();
    }

    /** Shared lock: spends, top-ups and leaves run side by side, but a close waits for them. */
    public Optional<String> lockWalletShared(UUID squadId) {
        return jdbc.sql("SELECT status FROM squad_wallets WHERE squad_id = :id FOR SHARE")
                .param("id", squadId).query(String.class).optional();
    }

    /** Exclusive lock, taken only by close. */
    public Optional<String> lockWalletExclusive(UUID squadId) {
        return jdbc.sql("SELECT status FROM squad_wallets WHERE squad_id = :id FOR UPDATE")
                .param("id", squadId).query(String.class).optional();
    }

    public Optional<String> walletStatus(UUID squadId) {
        return jdbc.sql("SELECT status FROM squad_wallets WHERE squad_id = :id")
                .param("id", squadId).query(String.class).optional();
    }

    public void markClosed(UUID squadId) {
        jdbc.sql("UPDATE squad_wallets SET status = 'CLOSED', closed_at = now() WHERE squad_id = :id")
                .param("id", squadId).update();
    }

    public long insertTopup(UUID squadId, UUID memberId, TopupMethod method, long amountCents, String gatewayPaymentId,
                            long transactionId) {
        return jdbc.sql("""
                        INSERT INTO topups (squad_id, member_id, method, amount_cents, gateway_payment_id, ledger_transaction_id)
                        VALUES (:squadId, :memberId, :method, :amount, :paymentId, :tx)
                        RETURNING id""")
                .param("squadId", squadId)
                .param("memberId", memberId)
                .param("method", method.name())
                .param("amount", amountCents)
                .param("paymentId", gatewayPaymentId)
                .param("tx", transactionId)
                .query(Long.class)
                .single();
    }

    /** The member's top-ups with money still refundable, newest first, locked. */
    public List<RefundableTopup> lockRefundableTopups(UUID squadId, UUID memberId) {
        return jdbc.sql("""
                        SELECT id, amount_cents - refunded_cents AS remaining FROM topups
                        WHERE squad_id = :squadId AND member_id = :memberId AND refunded_cents < amount_cents
                        ORDER BY created_at DESC, id DESC
                        FOR UPDATE""")
                .param("squadId", squadId)
                .param("memberId", memberId)
                .query((rs, n) -> new RefundableTopup(rs.getLong("id"), rs.getLong("remaining")))
                .list();
    }

    public void addRefunded(long topupId, long deltaCents) {
        jdbc.sql("UPDATE topups SET refunded_cents = refunded_cents + :delta WHERE id = :id")
                .param("delta", deltaCents).param("id", topupId).update();
    }

    public long insertRefund(long topupId, UUID squadId, UUID memberId, long amountCents) {
        return jdbc.sql("""
                        INSERT INTO refunds (topup_id, squad_id, member_id, amount_cents, idempotency_key)
                        VALUES (:topupId, :squadId, :memberId, :amount, :key)
                        RETURNING id""")
                .param("topupId", topupId)
                .param("squadId", squadId)
                .param("memberId", memberId)
                .param("amount", amountCents)
                .param("key", "refund-" + UUID.randomUUID())
                .query(Long.class)
                .single();
    }

    public Optional<RefundView> lockRefund(long refundId) {
        return jdbc.sql("SELECT id, topup_id, member_id, amount_cents, state FROM refunds WHERE id = :id FOR UPDATE")
                .param("id", refundId)
                .query((rs, n) -> new RefundView(rs.getLong("id"), rs.getLong("topup_id"), rs.getObject("member_id", UUID.class),
                        rs.getLong("amount_cents"), RefundState.valueOf(rs.getString("state"))))
                .optional();
    }

    public UUID refundSquad(long refundId) {
        return jdbc.sql("SELECT squad_id FROM refunds WHERE id = :id").param("id", refundId).query(UUID.class).single();
    }

    /**
     * A SENT refund is looked at again after two minutes: if the gateway's webhook has not arrived by
     * then, the refund sender asks the gateway for its status.
     */
    public void setRefundState(long refundId, RefundState state, String gatewayRef) {
        jdbc.sql("""
                        UPDATE refunds SET state = :state, gateway_ref = coalesce(:ref, gateway_ref), updated_at = now(),
                               next_attempt_at = CASE WHEN :state = 'SENT' THEN now() + interval '2 minutes' ELSE NULL END
                        WHERE id = :id""")
                .param("state", state.name()).param("ref", gatewayRef).param("id", refundId).update();
    }

    public List<RefundView> refunds(UUID squadId) {
        return jdbc.sql("SELECT id, topup_id, member_id, amount_cents, state FROM refunds WHERE squad_id = :squadId ORDER BY id")
                .param("squadId", squadId)
                .query((rs, n) -> new RefundView(rs.getLong("id"), rs.getLong("topup_id"), rs.getObject("member_id", UUID.class),
                        rs.getLong("amount_cents"), RefundState.valueOf(rs.getString("state"))))
                .list();
    }

    public void insertReservation(UUID squadId, UUID memberId, String sagaId, long amountCents, Instant expiresAt) {
        jdbc.sql("""
                        INSERT INTO reservations (squad_id, member_id, saga_id, amount_cents, expires_at)
                        VALUES (:squadId, :memberId, :sagaId, :amount, :expiresAt)""")
                .param("squadId", squadId)
                .param("memberId", memberId)
                .param("sagaId", sagaId)
                .param("amount", amountCents)
                .param("expiresAt", expiresAt == null ? null : Timestamp.from(expiresAt))
                .update();
    }

    /** Active reservations of a saga, optionally only for some members, locked in ID order. */
    public List<ReservationRow> lockActiveReservations(String sagaId, Collection<UUID> members) {
        String memberFilter = members == null ? "" : " AND member_id IN (:members)";
        JdbcClient.StatementSpec spec = jdbc.sql("""
                        SELECT id, squad_id, member_id, saga_id, amount_cents FROM reservations
                        WHERE saga_id = :sagaId AND status = 'ACTIVE'""" + memberFilter + " ORDER BY id FOR UPDATE")
                .param("sagaId", sagaId);
        if (members != null) {
            if (members.isEmpty()) {
                return List.of();
            }
            spec = spec.param("members", members);
        }
        return spec.query(this::reservation).list();
    }

    public List<ReservationRow> lockActiveReservationsOfMember(UUID squadId, UUID memberId) {
        return jdbc.sql("""
                        SELECT id, squad_id, member_id, saga_id, amount_cents FROM reservations
                        WHERE squad_id = :squadId AND member_id = :memberId AND status = 'ACTIVE'
                        ORDER BY id FOR UPDATE""")
                .param("squadId", squadId).param("memberId", memberId)
                .query(this::reservation).list();
    }

    public List<ReservationRow> lockActiveReservationsOfSquad(UUID squadId) {
        return jdbc.sql("""
                        SELECT id, squad_id, member_id, saga_id, amount_cents FROM reservations
                        WHERE squad_id = :squadId AND status = 'ACTIVE'
                        ORDER BY id FOR UPDATE""")
                .param("squadId", squadId)
                .query(this::reservation).list();
    }

    public void setReservationStatus(Collection<Long> ids, String status) {
        jdbc.sql("UPDATE reservations SET status = :status WHERE id IN (:ids)")
                .param("status", status).param("ids", ids).update();
    }

    public WalletModels.Reconciliation reconcile(UUID squadId, long poolCents) {
        return jdbc.sql("""
                        SELECT (SELECT count(*) FROM topups WHERE squad_id = :id) AS topup_count,
                               (SELECT coalesce(sum(amount_cents), 0) FROM topups WHERE squad_id = :id) AS topped_up,
                               (SELECT count(*) FROM spends WHERE squad_id = :id) AS spend_count,
                               (SELECT coalesce(sum(total_cents), 0) FROM spends WHERE squad_id = :id) AS spent,
                               (SELECT coalesce(sum(amount_cents), 0) FROM reservations WHERE squad_id = :id AND status = 'CAPTURED') AS captured,
                               (SELECT coalesce(sum(amount_cents), 0) FROM refunds WHERE squad_id = :id AND state <> 'FAILED') AS refunded,
                               (SELECT count(*) FROM account_balances b JOIN ledger_accounts a ON a.id = b.account_id
                                WHERE a.squad_id = :id AND b.balance_cents < 0) AS negative""")
                .param("id", squadId)
                .query((rs, n) -> new WalletModels.Reconciliation(squadId, rs.getLong("topup_count"), rs.getLong("topped_up"),
                        rs.getLong("spend_count"), rs.getLong("spent"), rs.getLong("captured"), rs.getLong("refunded"), poolCents,
                        rs.getLong("negative")))
                .single();
    }

    public void insertSpend(UUID squadId, UUID merchantId, long totalCents, String splitMethod, String taggedMembersJson,
                            String description, long transactionId) {
        jdbc.sql("""
                        INSERT INTO spends (squad_id, merchant_id, total_cents, split_method, tagged_members, description,
                                            ledger_transaction_id)
                        VALUES (:squadId, :merchantId, :total, :method, CAST(:tagged AS jsonb), :description, :tx)""")
                .param("squadId", squadId)
                .param("merchantId", merchantId)
                .param("total", totalCents)
                .param("method", splitMethod)
                .param("tagged", taggedMembersJson)
                .param("description", description)
                .param("tx", transactionId)
                .update();
    }

    /** The squad's top-ups, spends and refunds, newest first, with each spend's per-member shares from the ledger. */
    public List<ActivityItem> activity(UUID squadId, int limit) {
        Map<Long, Map<UUID, Long>> shares = new HashMap<>();
        jdbc.sql("""
                        SELECT s.id, a.owner_id, e.amount_cents FROM spends s
                        JOIN ledger_entries e ON e.transaction_id = s.ledger_transaction_id
                        JOIN ledger_accounts a ON a.id = e.account_id
                        WHERE s.squad_id = :squadId AND a.type = 'MEMBER'""")
                .param("squadId", squadId)
                .query(rs -> {
                    shares.computeIfAbsent(rs.getLong("id"), id -> new TreeMap<>())
                            .put(rs.getObject("owner_id", UUID.class), rs.getLong("amount_cents"));
                });
        return jdbc.sql("""
                        SELECT * FROM (
                            SELECT 'TOPUP' AS kind, id, created_at AS at, member_id::text AS member, amount_cents,
                                   method AS detail, NULL AS state
                            FROM topups WHERE squad_id = :squadId
                            UNION ALL
                            SELECT 'SPEND', s.id, s.created_at, t.caller_id, s.total_cents, s.description, NULL
                            FROM spends s JOIN ledger_transactions t ON t.id = s.ledger_transaction_id
                            WHERE s.squad_id = :squadId
                            UNION ALL
                            SELECT 'REFUND', id, created_at, member_id::text, amount_cents, NULL, state
                            FROM refunds WHERE squad_id = :squadId
                        ) activity
                        ORDER BY at DESC, kind, id DESC
                        LIMIT :limit""")
                .param("squadId", squadId)
                .param("limit", limit)
                .query((rs, n) -> {
                    ActivityKind kind = ActivityKind.valueOf(rs.getString("kind"));
                    long id = rs.getLong("id");
                    String state = rs.getString("state");
                    return new ActivityItem(kind, id, rs.getObject("at", OffsetDateTime.class), uuidOrNull(rs.getString("member")),
                            rs.getLong("amount_cents"), rs.getString("detail"), state == null ? null : RefundState.valueOf(state),
                            kind == ActivityKind.SPEND ? shares.getOrDefault(id, Map.of()) : null);
                })
                .list();
    }

    /** Spends record the caller as text: a member's ID, or a support login that is not a UUID. */
    private static UUID uuidOrNull(String value) {
        try {
            return value == null ? null : UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private ReservationRow reservation(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new ReservationRow(rs.getLong("id"), rs.getObject("squad_id", UUID.class), rs.getObject("member_id", UUID.class),
                rs.getString("saga_id"), rs.getLong("amount_cents"));
    }
}
