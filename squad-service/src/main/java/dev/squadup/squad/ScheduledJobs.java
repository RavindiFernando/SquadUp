package dev.squadup.squad;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import dev.squadup.platform.outbox.OutboxRelay;
import dev.squadup.squad.squad.SquadService;

/** Background work. Off in tests ({@code squadup.jobs.enabled=false}), which call the jobs directly. */
@Component
@ConditionalOnProperty(name = "squadup.jobs.enabled", havingValue = "true", matchIfMissing = true)
public class ScheduledJobs {

    private static final Logger log = LoggerFactory.getLogger(ScheduledJobs.class);

    private final OutboxRelay outbox;
    private final SquadService squads;
    private final Duration remindBefore;

    public ScheduledJobs(OutboxRelay outbox, SquadService squads,
                         @Value("${squadup.squad.reminder-before-deadline}") Duration remindBefore) {
        this.outbox = outbox;
        this.squads = squads;
        this.remindBefore = remindBefore;
    }

    @Scheduled(fixedDelayString = "200ms")
    void publishOutbox() {
        try {
            outbox.drain();
        } catch (RuntimeException e) {
            log.warn("Outbox relay: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "30s")
    void planDeadlines() {
        squads.closeDuePlans();
        squads.sendDeadlineNotices(remindBefore);
    }
}
