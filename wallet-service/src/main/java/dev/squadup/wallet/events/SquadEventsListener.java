package dev.squadup.wallet.events;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import dev.squadup.platform.events.EventEnvelope;
import dev.squadup.platform.events.ProcessedEvents;
import dev.squadup.wallet.wallet.WalletService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Keeps member accounts in step with the Squad service. Each event is handled once: the dedupe
 * record and the wallet change commit together, or neither does and Kafka redelivers.
 */
@Component
public class SquadEventsListener {

    record SquadCreated(UUID leadId) {
    }

    record MemberChange(UUID memberId) {
    }

    private static final Logger log = LoggerFactory.getLogger(SquadEventsListener.class);

    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final ProcessedEvents processed;
    private final WalletService wallet;

    public SquadEventsListener(JsonMapper json, TransactionTemplate tx, ProcessedEvents processed, WalletService wallet) {
        this.json = json;
        this.tx = tx;
        this.processed = processed;
        this.wallet = wallet;
    }

    @KafkaListener(topics = KafkaConfig.SQUAD_TOPIC, groupId = "wallet-service")
    public void onSquadEvent(String value) {
        EventEnvelope event = json.readValue(value, EventEnvelope.class);
        tx.executeWithoutResult(status -> {
            if (!processed.firstTime(event.eventId())) {
                log.info("Skipped {} {}: already handled", event.eventType(), event.eventId());
                return;
            }
            UUID squadId = UUID.fromString(event.squadId());
            switch (event.eventType()) {
                case "SquadCreated" -> {
                    UUID lead = json.treeToValue(event.payload(), SquadCreated.class).leadId();
                    wallet.openWallet(squadId, List.of(lead), lead);
                }
                case "MemberJoined" -> wallet.addMember(squadId, member(event));
                case "MemberLeft", "MemberRemoved" -> wallet.leave(squadId, member(event));
                case "SquadClosing" -> wallet.close(squadId);
                default -> {
                    // Other squad events (reminders, renames) are not the wallet's business.
                    return;
                }
            }
            log.info("Handled {} {} for squad {}", event.eventType(), event.eventId(), squadId);
        });
    }

    private UUID member(EventEnvelope event) {
        return json.treeToValue(event.payload(), MemberChange.class).memberId();
    }
}
