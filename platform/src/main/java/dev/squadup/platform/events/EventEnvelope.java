package dev.squadup.platform.events;

import java.time.OffsetDateTime;

import tools.jackson.databind.JsonNode;

/**
 * What every service puts on Kafka. The record key is always the squad ID, so one squad's events
 * stay in order on one partition. {@code eventId} is unique across services and is what consumers
 * deduplicate on.
 */
public record EventEnvelope(String eventId, String eventType, String source, String squadId, OffsetDateTime occurredAt,
                            JsonNode payload) {
}
