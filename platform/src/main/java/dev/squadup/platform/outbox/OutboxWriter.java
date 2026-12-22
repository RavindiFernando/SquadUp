package dev.squadup.platform.outbox;

import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

/**
 * Writes domain events to the outbox table in the caller's database transaction, so the database
 * and Kafka can never disagree. {@link OutboxRelay} then publishes them, keyed by squad ID.
 * Register one as a bean in each service; {@code @Transactional(MANDATORY)} needs the proxy.
 */
public class OutboxWriter {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public OutboxWriter(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void write(UUID squadId, String eventType, Map<String, ?> payload) {
        jdbc.sql("""
                        INSERT INTO outbox (aggregate, aggregate_id, event_type, payload)
                        VALUES ('squad', :squadId, :type, CAST(:payload AS jsonb))""")
                .param("squadId", squadId.toString())
                .param("type", eventType)
                .param("payload", json.writeValueAsString(payload))
                .update();
    }
}
