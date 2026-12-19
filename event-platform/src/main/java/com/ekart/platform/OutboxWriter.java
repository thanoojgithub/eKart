package com.ekart.platform;

import com.ekart.events.EventEnvelope;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class OutboxWriter {
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public OutboxWriter(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public UUID append(String topic, UUID aggregateId, Object payload) {
        if (topic == null || topic.isBlank() || aggregateId == null || payload == null) {
            throw new IllegalArgumentException("Outbox topic, aggregate ID, and payload are required");
        }
        UUID eventId = UUID.randomUUID();
        EventEnvelope<Object> envelope = new EventEnvelope<>(
                eventId, payload.getClass().getSimpleName(), Instant.now(), payload);
        try {
            String json = objectMapper.writeValueAsString(envelope);
            jdbcTemplate.update("""
                    INSERT INTO outbox_events (event_id, topic, aggregate_key, payload)
                    VALUES (?, ?, ?, ?)
                    """, eventId, topic, aggregateId.toString(), json);
            return eventId;
        } catch (JacksonException exception) {
            throw new IllegalStateException("Could not serialize event " + eventId, exception);
        }
    }
}
