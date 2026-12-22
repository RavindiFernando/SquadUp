package dev.squadup.platform.outbox;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.TransactionTemplate;

import dev.squadup.platform.events.EventEnvelope;
import dev.squadup.platform.observability.TraceParent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes unpublished {@code outbox} rows to one Kafka topic, keyed by squad ID, oldest first.
 *
 * <p>Rows are claimed with {@code FOR UPDATE SKIP LOCKED}, sent, acknowledged by the broker, and only
 * then marked published, all in one database transaction. A crash between send and commit means
 * the batch is sent again (at-least-once); consumers drop the repeats by event ID.
 *
 * <p>Each record carries the {@code traceparent} of the request that wrote the event, so the consumer's
 * work joins the same trace. As a {@link MeterBinder} bean it also reports the backlog:
 * {@code squadup.outbox.pending}, {@code squadup.outbox.oldest.age} (seconds) and
 * {@code squadup.outbox.published}.
 */
public class OutboxRelay implements MeterBinder {

    private record Row(long id, String aggregateId, String eventType, String payload, OffsetDateTime createdAt,
                       String traceParent) {
    }

    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final String source;
    private final String topic;
    private final int batchSize;
    private Counter published;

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

    @Override
    public void bindTo(MeterRegistry registry) {
        published = Counter.builder("squadup.outbox.published").description("Outbox events published to Kafka")
                .tag("source", source).register(registry);
        Gauge.builder("squadup.outbox.pending", this, OutboxRelay::pending)
                .description("Outbox events not yet published").tag("source", source).register(registry);
        Gauge.builder("squadup.outbox.oldest.age", this, OutboxRelay::oldestAgeSeconds).baseUnit("seconds")
                .description("Age of the oldest unpublished outbox event").tag("source", source).register(registry);
    }

    private double pending() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Long.class).single();
    }

    private double oldestAgeSeconds() {
        return jdbc.sql("""
                        SELECT coalesce(extract(epoch FROM now() - min(created_at)), 0)::float8 FROM outbox
                        WHERE published_at IS NULL""")
                .query(Double.class).single();
    }

    /** Publishes one batch; returns how many rows went out. */
    public int publishPending() {
        Integer sent = tx.execute(status -> {
            List<Row> rows = jdbc.sql("""
                            SELECT id, aggregate_id, event_type, payload::text AS payload, created_at, trace_parent
                            FROM outbox WHERE published_at IS NULL ORDER BY id LIMIT :limit FOR UPDATE SKIP LOCKED""")
                    .param("limit", batchSize)
                    .query((rs, n) -> new Row(rs.getLong("id"), rs.getString("aggregate_id"), rs.getString("event_type"),
                            rs.getString("payload"), rs.getObject("created_at", OffsetDateTime.class),
                            rs.getString("trace_parent")))
                    .list();
            if (rows.isEmpty()) {
                return 0;
            }
            List<CompletableFuture<SendResult<String, String>>> sends = new ArrayList<>();
            for (Row row : rows) {
                sends.add(kafka.send(record(row)));
            }
            for (CompletableFuture<SendResult<String, String>> send : sends) {
                await(send);
            }
            jdbc.sql("UPDATE outbox SET published_at = now() WHERE id IN (:ids)")
                    .param("ids", rows.stream().map(Row::id).toList())
                    .update();
            return rows.size();
        });
        int count = sent == null ? 0 : sent;
        if (published != null && count > 0) {
            published.increment(count);
        }
        return count;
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

    private ProducerRecord<String, String> record(Row row) {
        var record = new ProducerRecord<>(topic, row.aggregateId(), envelope(row));
        if (row.traceParent() != null) {
            record.headers().add(TraceParent.HEADER, row.traceParent().getBytes(StandardCharsets.US_ASCII));
        }
        return record;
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
