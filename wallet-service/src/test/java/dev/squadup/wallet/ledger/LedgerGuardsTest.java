package dev.squadup.wallet.ledger;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.support.TransactionTemplate;

import dev.squadup.wallet.IntegrationTest;

/** The database itself refuses broken ledger writes, even if the Java code had a bug. */
class LedgerGuardsTest extends IntegrationTest {

    @Autowired
    TransactionTemplate tx;

    @Test
    void entriesCannotBeEditedOrDeleted() {
        List<UUID> squad = people(1);
        UUID id = newSquad(squad);
        topUp(id, squad.getFirst(), 1_000);

        assertThatThrownBy(() -> jdbc.sql("UPDATE ledger_entries SET amount_cents = amount_cents * 2").update())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM ledger_entries").update())
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
    }

    @Test
    void anUnbalancedTransactionIsRejectedAtCommit() {
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            long txId = jdbc.sql("""
                            INSERT INTO ledger_transactions (type, caller_id, idempotency_key, request_hash)
                            VALUES ('SPEND', 'test', :key, '-') RETURNING id""")
                    .param("key", UUID.randomUUID().toString()).query(Long.class).single();
            long clearing = jdbc.sql("SELECT id FROM ledger_accounts WHERE code = 'gateway_clearing'").query(Long.class).single();
            jdbc.sql("INSERT INTO ledger_entries (transaction_id, account_id, amount_cents) VALUES (:tx, :acc, 100)")
                    .param("tx", txId).param("acc", clearing).update();
        })).isInstanceOf(DataAccessException.class).hasMessageContaining("does not balance");
    }

    @Test
    void aStoredBalanceCannotGoNegative() {
        List<UUID> squad = people(1);
        UUID id = newSquad(squad);

        assertThatThrownBy(() -> jdbc.sql("""
                        UPDATE account_balances SET balance_cents = -1
                        WHERE account_id = (SELECT id FROM ledger_accounts WHERE code = :code)""")
                .param("code", "member:" + id + ":" + squad.getFirst()).update())
                .isInstanceOf(DataAccessException.class);
    }
}
