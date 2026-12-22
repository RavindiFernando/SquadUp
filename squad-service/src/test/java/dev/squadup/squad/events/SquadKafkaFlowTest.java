package dev.squadup.squad.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;

import dev.squadup.platform.events.EventEnvelope;
import dev.squadup.platform.outbox.OutboxRelay;
import dev.squadup.squad.IntegrationTest;
import dev.squadup.squad.TestcontainersConfiguration;
import dev.squadup.squad.auth.AuthService.Session;
import dev.squadup.squad.squad.SquadModels.Member;
import dev.squadup.squad.squad.SquadModels.SquadView;
import tools.jackson.databind.json.JsonMapper;

class SquadKafkaFlowTest extends IntegrationTest {

    @Autowired
    OutboxRelay relay;
    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    JsonMapper json;

    @Test
    void squadEventsArePublishedInOrderKeyedBySquad() {
        Session lead = newUser("Lead");
        Session friend = newUser("Friend");
        SquadView squad = newSquad(lead);
        squads.join(inviteToken(squad), friend.userId());

        relay.drain();

        List<EventEnvelope> mine = readAll(KafkaConfig.SQUAD_TOPIC).stream()
                .filter(r -> squad.id().toString().equals(r.key()))
                .map(r -> json.readValue(r.value(), EventEnvelope.class)).toList();
        assertThat(mine).extracting(EventEnvelope::eventType).containsExactly("SquadCreated", "MemberJoined");
        assertThat(mine.getFirst().payload().get("leadId").stringValue()).isEqualTo(lead.userId().toString());
    }

    @Test
    void walletEventsMarkMembersFundedAndThePlanClosed() {
        Session lead = newUser("Lead");
        SquadView squad = newSquad(lead);
        squads.close(squad.id(), lead.userId());
        String topupEventId = "wallet-" + UUID.randomUUID();

        publish(squad.id(), topupEventId, "TopupCredited", Map.of("memberId", lead.userId(), "amountCents", 500_000));
        publish(squad.id(), topupEventId, "TopupCredited", Map.of("memberId", lead.userId(), "amountCents", 500_000));
        publish(squad.id(), "wallet-" + UUID.randomUUID(), "WalletClosed", Map.of("squadId", squad.id()));

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            SquadView view = squads.view(squad.id(), lead.userId());
            assertThat(view.status()).isEqualTo("CLOSED");
            assertThat(view.members()).extracting(Member::toppedUpCents).containsExactly(500_000L);
        });
    }

    private void publish(UUID squadId, String eventId, String type, Map<String, ?> payload) {
        EventEnvelope envelope = new EventEnvelope(eventId, type, "wallet", squadId.toString(), OffsetDateTime.now(),
                json.valueToTree(payload));
        kafka.send(KafkaConfig.LEDGER_TOPIC, squadId.toString(), json.writeValueAsString(envelope)).join();
    }

    private List<ConsumerRecord<String, String>> readAll(String topic) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, TestcontainersConfiguration.KAFKA.getBootstrapServers());
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        List<ConsumerRecord<String, String>> records = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            List<TopicPartition> partitions = consumer.partitionsFor(topic, Duration.ofSeconds(10)).stream()
                    .map(p -> new TopicPartition(p.topic(), p.partition())).toList();
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> end = consumer.endOffsets(partitions);
            long deadline = System.currentTimeMillis() + 15_000;
            while (System.currentTimeMillis() < deadline
                    && partitions.stream().anyMatch(tp -> consumer.position(tp) < end.get(tp))) {
                consumer.poll(Duration.ofMillis(200)).forEach(records::add);
            }
        }
        return records;
    }
}
