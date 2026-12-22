package dev.squadup.wallet.ledger;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for ledger accounts, transactions, entries and materialised balances. */
@Repository
public class LedgerRepository {

    public record LockedBalance(long accountId, UUID ownerId, AccountType type, long balanceCents) {
    }

    public record AccountRef(long id, AccountType type, UUID squadId, UUID ownerId, boolean closed) {
    }

    public record StoredTransaction(long id, TransactionType type, UUID squadId, String requestHash) {
    }

    public record MemberEntry(UUID memberId, AccountType type, long amountCents) {
    }

    private final JdbcClient jdbc;

    public LedgerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns the account with this code, creating it (and its balance row, if tracked) when absent. */
    public long openAccount(String code, AccountType type, UUID squadId, UUID ownerId) {
        Optional<Long> created = jdbc.sql("""
                        INSERT INTO ledger_accounts (code, type, squad_id, owner_id)
                        VALUES (:code, :type, :squadId, :ownerId)
                        ON CONFLICT (code) DO NOTHING
                        RETURNING id""")
                .param("code", code)
                .param("type", type.name())
                .param("squadId", squadId)
                .param("ownerId", ownerId)
                .query(Long.class)
                .optional();
        if (created.isPresent()) {
            if (type.balanceTracked()) {
                jdbc.sql("INSERT INTO account_balances (account_id) VALUES (:id)").param("id", created.get()).update();
            }
            return created.get();
        }
        return findAccount(code).orElseThrow().id();
    }

    public Optional<AccountRef> findAccount(String code) {
        return jdbc.sql("SELECT id, type, squad_id, owner_id, closed_at IS NOT NULL AS closed FROM ledger_accounts WHERE code = :code")
                .param("code", code)
                .query((rs, n) -> new AccountRef(rs.getLong("id"), AccountType.valueOf(rs.getString("type")),
                        rs.getObject("squad_id", UUID.class), rs.getObject("owner_id", UUID.class), rs.getBoolean("closed")))
                .optional();
    }

    /** Every member account of the squad, including members who left. */
    public List<AccountRef> allMemberAccounts(UUID squadId) {
        return jdbc.sql("""
                        SELECT id, owner_id, closed_at IS NOT NULL AS closed FROM ledger_accounts
                        WHERE squad_id = :squadId AND type = 'MEMBER'
                        ORDER BY owner_id""")
                .param("squadId", squadId)
                .query((rs, n) -> new AccountRef(rs.getLong("id"), AccountType.MEMBER, squadId,
                        rs.getObject("owner_id", UUID.class), rs.getBoolean("closed")))
                .list();
    }

    public void closeAccounts(UUID squadId, UUID ownerId) {
        jdbc.sql("UPDATE ledger_accounts SET closed_at = now() WHERE squad_id = :squadId AND owner_id = :ownerId AND closed_at IS NULL")
                .param("squadId", squadId)
                .param("ownerId", ownerId)
                .update();
    }

    /**
     * Records the transaction header unless the caller already used this idempotency key.
     * A concurrent duplicate waits on the unique index, then gets {@link Optional#empty()}.
     */
    public Optional<Long> insertTransaction(TransactionType type, UUID squadId, String callerId, String idempotencyKey,
                                            String requestHash) {
        return jdbc.sql("""
                        INSERT INTO ledger_transactions (type, squad_id, caller_id, idempotency_key, request_hash)
                        VALUES (:type, :squadId, :callerId, :key, :hash)
                        ON CONFLICT (caller_id, idempotency_key) DO NOTHING
                        RETURNING id""")
                .param("type", type.name())
                .param("squadId", squadId)
                .param("callerId", callerId)
                .param("key", idempotencyKey)
                .param("hash", requestHash)
                .query(Long.class)
                .optional();
    }

    public StoredTransaction findTransaction(String callerId, String idempotencyKey) {
        return jdbc.sql("""
                        SELECT id, type, squad_id, request_hash FROM ledger_transactions
                        WHERE caller_id = :callerId AND idempotency_key = :key""")
                .param("callerId", callerId)
                .param("key", idempotencyKey)
                .query((rs, n) -> new StoredTransaction(rs.getLong("id"), TransactionType.valueOf(rs.getString("type")),
                        rs.getObject("squad_id", UUID.class), rs.getString("request_hash")))
                .single();
    }

    /** Locks the balance rows in account-ID order, so two postings never wait on each other in a cycle. */
    public List<LockedBalance> lockBalances(Collection<Long> accountIds) {
        if (accountIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        SELECT b.account_id, a.owner_id, a.type, b.balance_cents
                        FROM account_balances b JOIN ledger_accounts a ON a.id = b.account_id
                        WHERE b.account_id IN (:ids)
                        ORDER BY b.account_id
                        FOR UPDATE OF b""")
                .param("ids", accountIds)
                .query((rs, n) -> new LockedBalance(rs.getLong("account_id"), rs.getObject("owner_id", UUID.class),
                        AccountType.valueOf(rs.getString("type")), rs.getLong("balance_cents")))
                .list();
    }

    public long balance(long accountId) {
        return jdbc.sql("SELECT balance_cents FROM account_balances WHERE account_id = :id")
                .param("id", accountId)
                .query(Long.class)
                .single();
    }

    /** Balance of any account, summed from its entries and expressed on the account's normal side. */
    public long balanceFromEntries(long accountId, AccountType type) {
        long signedSum = jdbc.sql("SELECT coalesce(sum(amount_cents), 0) FROM ledger_entries WHERE account_id = :id")
                .param("id", accountId)
                .query(Long.class)
                .single();
        return type.balanceDelta(signedSum);
    }

    public void insertEntries(long transactionId, List<Entry> entries) {
        for (Entry entry : entries) {
            jdbc.sql("INSERT INTO ledger_entries (transaction_id, account_id, amount_cents) VALUES (:tx, :account, :amount)")
                    .param("tx", transactionId)
                    .param("account", entry.accountId())
                    .param("amount", entry.amountCents())
                    .update();
        }
    }

    public void setBalance(long accountId, long balanceCents) {
        jdbc.sql("UPDATE account_balances SET balance_cents = :balance, updated_at = now() WHERE account_id = :id")
                .param("balance", balanceCents)
                .param("id", accountId)
                .update();
    }

    /** The member-owned entries of one transaction (member and hold accounts). */
    public List<MemberEntry> memberEntries(long transactionId) {
        return jdbc.sql("""
                        SELECT a.owner_id, a.type, e.amount_cents
                        FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.account_id
                        WHERE e.transaction_id = :tx AND a.type IN ('MEMBER', 'MEMBER_HOLD')
                        ORDER BY a.owner_id""")
                .param("tx", transactionId)
                .query((rs, n) -> new MemberEntry(rs.getObject("owner_id", UUID.class),
                        AccountType.valueOf(rs.getString("type")), rs.getLong("amount_cents")))
                .list();
    }
}
