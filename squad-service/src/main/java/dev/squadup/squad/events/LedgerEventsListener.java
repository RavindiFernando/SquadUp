package dev.squadup.squad.events;

import java.util.UUID;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import dev.squadup.platform.events.EventEnvelope;
import dev.squadup.platform.events.ProcessedEvents;
import dev.squadup.squad.squad.SquadService;
import tools.jackson.databind.json.JsonMapper;

/** Follows the Wallet: who has topped up (for the deadline), and when the plan is fully settled. */
@Component
public class LedgerEventsListener {

    record TopupCredited(UUID memberId, long amountCents) {
    }

    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final ProcessedEvents processed;
    private final SquadService squads;

    public LedgerEventsListener(JsonMapper json, TransactionTemplate tx, ProcessedEvents processed, SquadService squads) {
        this.json = json;
        this.tx = tx;
        this.processed = processed;
        this.squads = squads;
    }

    @KafkaListener(topics = KafkaConfig.LEDGER_TOPIC, groupId = "squad-service")
    public void onLedgerEvent(String value) {
        EventEnvelope event = json.readValue(value, EventEnvelope.class);
        tx.executeWithoutResult(status -> {
            if (!processed.firstTime(event.eventId())) {
                return;
            }
            UUID squadId = UUID.fromString(event.squadId());
            switch (event.eventType()) {
                case "TopupCredited" -> {
                    TopupCredited topup = json.treeToValue(event.payload(), TopupCredited.class);
                    squads.recordTopup(squadId, topup.memberId(), topup.amountCents());
                }
                case "WalletClosed" -> squads.markClosed(squadId);
                default -> {
                    // Spends, refunds and reservations are the Wallet's business.
                }
            }
        });
    }
}
