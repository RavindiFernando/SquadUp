package dev.squadup.platform.outbox;

import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import dev.squadup.platform.observability.AfterCommit;
import dev.squadup.platform.observability.TraceParent;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Tracer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes domain events to the outbox table in the caller's database transaction, so the database
 * and Kafka can never disagree. {@link OutboxRelay} then publishes them, keyed by squad ID.
 * Register one as a bean in each service; {@code @Transactional(MANDATORY)} needs the proxy.
 *
 * <p>Each row keeps the current trace's {@code traceparent}, so the trace continues in the consumer.
 * Every committed event is counted in {@code squadup.events.written}, tagged by type: the business
 * activity of each service (squads created, top-ups credited, spends posted, refunds confirmed…).
 */
public class OutboxWriter {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final MeterRegistry meters;
    private final Tracer tracer;
    private final String source;

    public OutboxWriter(JdbcClient jdbc, JsonMapper json, MeterRegistry meters, Tracer tracer, String source) {
        this.jdbc = jdbc;
        this.json = json;
        this.meters = meters;
        this.tracer = tracer;
        this.source = source;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void write(UUID squadId, String eventType, Map<String, ?> payload) {
        jdbc.sql("""
                        INSERT INTO outbox (aggregate, aggregate_id, event_type, payload, trace_parent)
                        VALUES ('squad', :squadId, :type, CAST(:payload AS jsonb), :traceParent)""")
                .param("squadId", squadId.toString())
                .param("type", eventType)
                .param("payload", json.writeValueAsString(payload))
                .param("traceParent", TraceParent.current(tracer))
                .update();
        AfterCommit.run(() -> Counter.builder("squadup.events.written")
                .description("Domain events committed to the outbox")
                .tag("source", source)
                .tag("type", eventType)
                .register(meters)
                .increment());
    }
}
