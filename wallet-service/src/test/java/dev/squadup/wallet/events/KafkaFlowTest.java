package dev.squadup.wallet.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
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
import dev.squadup.wallet.IntegrationTest;
import dev.squadup.wallet.TestcontainersConfiguration;
import dev.squadup.wallet.wallet.WalletModels.MemberBalance;
import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.json.JsonMapper;

class KafkaFlowTest extends IntegrationTest {

    @Autowired
    OutboxRelay relay;
    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    JsonMapper json;
    @Autowired
    MeterRegistry meters;

    @Test
    void ledgerEventsArePublishedKeyedBySquad() {
        List<UUID> squad = people(1);
        UUID id = newSquad(squad);
        topUp(id, squad.getFirst(), 2_500);

        relay.drain();

        List<ConsumerRecord<String, String>> records = readAll(KafkaConfig.LEDGER_TOPIC);
        List<EventEnvelope> mine = records.stream().filter(r -> id.toString().equals(r.key()))
                .map(r -> json.readValue(r.value(), EventEnvelope.class)).toList();
        assertThat(mine).extracting(EventEnvelope::eventType).contains("TopupCredited");
        assertThat(mine).allSatisfy(e -> {
            assertThat(e.source()).isEqualTo("wallet");
            assertThat(e.squadId()).isEqualTo(id.toString());
        });
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE aggregate_id = :id AND published_at IS NULL")
                .param("id", id.toString()).query(Long.class).single()).isZero();
    }

    @Test
    void anEventCarriesTheTraceOfTheRequestThatWroteIt() {
        UUID squadId = UUID.randomUUID();
        String traceParent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        jdbc.sql("""
                        INSERT INTO outbox (aggregate, aggregate_id, event_type, payload, trace_parent)
                        VALUES ('squad', :id, 'TraceProbe', '{}'::jsonb, :traceParent)""")
                .param("id", squadId.toString()).param("traceParent", traceParent).update();

        relay.drain();

        ConsumerRecord<String, String> record = readAll(KafkaConfig.LEDGER_TOPIC).stream()
                .filter(r -> squadId.toString().equals(r.key())).findFirst().orElseThrow();
        assertThat(new String(record.headers().lastHeader("traceparent").value(), StandardCharsets.US_ASCII))
                .isEqualTo(traceParent);
    }

    @Test
    void squadEventsDriveMemberAccountsAndRedeliveriesAreIgnored() {
        UUID squadId = UUID.randomUUID();
        UUID lead = UUID.randomUUID();
        UUID friend = UUID.randomUUID();
        String joined = "squad-" + UUID.randomUUID();

        publish(squadId, "squad-" + UUID.randomUUID(), "SquadCreated", Map.of("leadId", lead));
        publish(squadId, joined, "MemberJoined", Map.of("memberId", friend));
        publish(squadId, "squad-" + UUID.randomUUID(), "MemberLeft", Map.of("memberId", friend));
        publish(squadId, joined, "MemberJoined", Map.of("memberId", friend)); // a redelivery: must be ignored

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(wallet.view(squadId).members())
                .extracting(MemberBalance::memberId, MemberBalance::active)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple(lead, true),
                        org.assertj.core.groups.Tuple.tuple(friend, false)));

        publish(squadId, "squad-" + UUID.randomUUID(), "SquadClosing", Map.of());
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(wallet.view(squadId).status()).isEqualTo("CLOSED"));
    }

    @Test
    void anEventThatKeepsFailingIsParkedOnTheDeadLetterTopic() {
        UUID unknownSquad = UUID.randomUUID();
        String eventId = "squad-" + UUID.randomUUID();

        double parkedBefore = deadLettered();
        publish(unknownSquad, eventId, "MemberJoined", Map.of("memberId", UUID.randomUUID()));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(readAll("squad.events.dlq")).anyMatch(r -> r.value().contains(eventId)));
        assertThat(deadLettered()).isGreaterThan(parkedBefore);
    }

    private double deadLettered() {
        var counter = meters.find("squadup.events.dead.lettered").tag("topic", KafkaConfig.SQUAD_TOPIC).counter();
        return counter == null ? 0 : counter.count();
    }

    private void publish(UUID squadId, String eventId, String type, Map<String, ?> payload) {
        EventEnvelope envelope = new EventEnvelope(eventId, type, "squad", squadId.toString(), OffsetDateTime.now(),
                json.valueToTree(payload));
        kafka.send(KafkaConfig.SQUAD_TOPIC, squadId.toString(), json.writeValueAsString(envelope)).join();
    }

    /** Reads a topic from the beginning to its current end, assigning partitions directly (no consumer group). */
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
