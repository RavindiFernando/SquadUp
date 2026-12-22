package dev.squadup.platform.events;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Consumer-side dedupe: records an event ID in {@code processed_events} inside the handler's own
 * database transaction. If the handler fails, the record rolls back with it, so the event is retried.
 */
public class ProcessedEvents {

    private final JdbcClient jdbc;
    private final String consumer;

    public ProcessedEvents(JdbcClient jdbc, String consumer) {
        this.jdbc = jdbc;
        this.consumer = consumer;
    }

    /** True the first time this consumer sees the event; false for a redelivery. Call inside a transaction. */
    public boolean firstTime(String eventId) {
        return jdbc.sql("INSERT INTO processed_events (consumer, event_id) VALUES (:consumer, :eventId) ON CONFLICT DO NOTHING")
                .param("consumer", consumer)
                .param("eventId", eventId)
                .update() == 1;
    }
}
