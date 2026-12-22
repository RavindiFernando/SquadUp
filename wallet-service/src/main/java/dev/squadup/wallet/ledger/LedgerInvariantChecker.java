package dev.squadup.wallet.ledger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Checks the ledger rules against this service's own schema: every transaction balances, the whole
 * ledger sums to zero, no tracked balance is negative, and every stored balance equals the sum of
 * its account's entries. Runs nightly and in every test run.
 */
@Component
public class LedgerInvariantChecker {

    public record Report(long unbalancedTransactions, long ledgerSumCents, long negativeBalances,
                         long mismatchedBalances) {

        public boolean healthy() {
            return unbalancedTransactions == 0 && ledgerSumCents == 0 && negativeBalances == 0 && mismatchedBalances == 0;
        }
    }

    private static final Logger log = LoggerFactory.getLogger(LedgerInvariantChecker.class);

    private final JdbcClient jdbc;

    public LedgerInvariantChecker(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Report check() {
        long unbalanced = count("""
                SELECT count(*) FROM (
                    SELECT transaction_id FROM ledger_entries GROUP BY transaction_id HAVING sum(amount_cents) <> 0
                ) t""");
        long ledgerSum = count("SELECT coalesce(sum(amount_cents), 0) FROM ledger_entries");
        long negative = count("SELECT count(*) FROM account_balances WHERE balance_cents < 0");
        // Tracked accounts are all liabilities, so their balance is minus the signed sum.
        long mismatched = count("""
                SELECT count(*) FROM account_balances b
                LEFT JOIN (SELECT account_id, -sum(amount_cents) AS expected FROM ledger_entries GROUP BY account_id) e
                       ON e.account_id = b.account_id
                WHERE b.balance_cents <> coalesce(e.expected, 0)""");
        return new Report(unbalanced, ledgerSum, negative, mismatched);
    }

    /** Runs the check and logs the result; any break is logged as an error for alerting. */
    public void logCheck() {
        Report report = check();
        if (report.healthy()) {
            log.info("Ledger invariant check passed");
        } else {
            log.error("LEDGER INVARIANT BROKEN: {}", report);
        }
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }
}
