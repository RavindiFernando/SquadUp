package dev.squadup.wallet.wallet;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Cleans up after flows that died midway: releases ticket reservations whose time ran out, and
 * expires top-up intents nobody completed, so they stop counting towards the cap.
 */
@Component
public class HousekeepingJob {

    public record Result(int sagasReleased, int intentsExpired) {
    }

    private static final Logger log = LoggerFactory.getLogger(HousekeepingJob.class);

    private final JdbcClient jdbc;
    private final WalletService wallet;

    public HousekeepingJob(JdbcClient jdbc, WalletService wallet) {
        this.jdbc = jdbc;
        this.wallet = wallet;
    }

    public Result run() {
        List<String> expiredSagas = jdbc.sql("""
                        SELECT DISTINCT saga_id FROM reservations
                        WHERE status = 'ACTIVE' AND expires_at < now() LIMIT 50""")
                .query(String.class).list();
        int released = 0;
        for (String saga : expiredSagas) {
            try {
                wallet.release(saga, null);
                released++;
            } catch (RuntimeException e) {
                log.error("Could not release expired reservations of saga {}", saga, e);
            }
        }
        int expired = jdbc.sql("UPDATE topup_intents SET status = 'EXPIRED' WHERE status = 'PENDING' AND expires_at < now()")
                .update();
        if (released > 0 || expired > 0) {
            log.info("Housekeeping released {} expired reservation sets and expired {} top-up intents", released, expired);
        }
        return new Result(released, expired);
    }
}
