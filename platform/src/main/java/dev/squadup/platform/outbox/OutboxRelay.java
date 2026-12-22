package dev.squadup.platform.outbox;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.TransactionTemplate;

import dev.squadup.platform.events.EventEnvelope;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes unpublished {@code outbox} rows to one Kafka topic, keyed by squad ID, oldest first.
 *
 * <p>Rows are claimed with {@code FOR UPDATE SKIP LOCKED}, sent, acknowledged by the broker, and only
 * then marked published, all in one database transaction. A crash between send and commit means
 * the batch is sent again (at-least-once); consumers drop the repeats by event ID.
 */
public class OutboxRelay {

    private record Row(long id, String aggregateId, String eventType, String payload, OffsetDateTime createdAt) {
    }

    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final String source;
    private final String topic;
    private final int batchSize;

    public OutboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, JsonMapper json, TransactionTemplate tx,
                       String source, String topic, int batchSize) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.json = json;
        this.tx = tx;
        this.source = source;
        this.topic = topic;
        this.batchSize = batchSize;
    }

    public String topic() {
        return topic;
    }

    /** Publishes one batch; returns how many rows went out. */
    public int publishPending() {
        Integer published = tx.execute(status -> {
            List<Row> rows = jdbc.sql("""
                            SELECT id, aggregate_id, event_type, payload::text AS payload, created_at FROM outbox
                            WHERE published_at IS NULL ORDER BY id LIMIT :limit FOR UPDATE SKIP LOCKED""")
                    .param("limit", batchSize)
                    .query((rs, n) -> new Row(rs.getLong("id"), rs.getString("aggregate_id"), rs.getString("event_type"),
                            rs.getString("payload"), rs.getObject("created_at", OffsetDateTime.class)))
                    .list();
            if (rows.isEmpty()) {
                return 0;
            }
            List<CompletableFuture<SendResult<String, String>>> sends = new ArrayList<>();
            for (Row row : rows) {
                sends.add(kafka.send(topic, row.aggregateId(), envelope(row)));
            }
            for (CompletableFuture<SendResult<String, String>> send : sends) {
                await(send);
            }
            jdbc.sql("UPDATE outbox SET published_at = now() WHERE id IN (:ids)")
                    .param("ids", rows.stream().map(Row::id).toList())
                    .update();
            return rows.size();
        });
        return published == null ? 0 : published;
    }

    /** Publishes until the outbox is empty. */
    public int drain() {
        int total = 0;
        int batch;
        while ((batch = publishPending()) > 0) {
            total += batch;
        }
        return total;
    }

    private String envelope(Row row) {
        return json.writeValueAsString(new EventEnvelope(source + "-" + row.id(), row.eventType(), source, row.aggregateId(),
                row.createdAt(), json.readTree(row.payload())));
    }

    private static void await(CompletableFuture<?> send) {
        try {
            send.get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while publishing the outbox", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Kafka did not acknowledge an outbox event; the batch will be retried", e);
        }
    }
}
