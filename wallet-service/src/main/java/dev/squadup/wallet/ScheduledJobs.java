package dev.squadup.wallet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import dev.squadup.platform.outbox.OutboxRelay;
import dev.squadup.wallet.gateway.RefundSender;
import dev.squadup.wallet.ledger.LedgerInvariantChecker;
import dev.squadup.wallet.wallet.HousekeepingJob;

/** Background work. Off in tests ({@code squadup.jobs.enabled=false}), which call the jobs directly. */
@Component
@ConditionalOnProperty(name = "squadup.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class ScheduledJobs {

    private static final Logger log = LoggerFactory.getLogger(ScheduledJobs.class);

    private final OutboxRelay outbox;
    private final RefundSender refunds;
    private final HousekeepingJob housekeeping;
    private final LedgerInvariantChecker invariants;

    public ScheduledJobs(OutboxRelay outbox, RefundSender refunds, HousekeepingJob housekeeping,
                         LedgerInvariantChecker invariants) {
        this.outbox = outbox;
        this.refunds = refunds;
        this.housekeeping = housekeeping;
        this.invariants = invariants;
    }

    @Scheduled(fixedDelayString = "200ms")
    void publishOutbox() {
        try {
            outbox.drain();
        } catch (RuntimeException e) {
            log.warn("Outbox relay: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "2s")
    void sendRefunds() {
        refunds.processDue();
    }

    @Scheduled(fixedDelayString = "5s")
    void housekeeping() {
        housekeeping.run();
    }

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(cron = "${squadup.ledger.invariant-check-cron}")
    void checkLedger() {
        invariants.logCheck();
    }
}
