package com.ekart.platform;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class OutboxRelay {
    private static final Logger LOGGER = LoggerFactory.getLogger(OutboxRelay.class);
    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final int batchSize;
    private final int leaseSeconds;

    public OutboxRelay(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate,
            KafkaTemplate<String, String> kafkaTemplate,
            @Value("${ekart.outbox.batch-size:10}") int batchSize,
            @Value("${ekart.outbox.lease-seconds:300}") int leaseSeconds) {
        if (batchSize < 1 || leaseSeconds < 30) {
            throw new IllegalArgumentException("Outbox batch size must be positive and lease at least 30 seconds");
        }
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.kafkaTemplate = kafkaTemplate;
        this.batchSize = batchSize;
        this.leaseSeconds = Math.max(leaseSeconds, batchSize * 15 + 30);
    }

    @Scheduled(fixedDelayString = "${ekart.outbox.poll-interval:1000}")
    public void publishPending() {
        List<OutboxRow> rows = transactionTemplate.execute(status -> {
            List<OutboxRow> selected = jdbcTemplate.query("""
                    SELECT event_id, topic, aggregate_key, payload
                    FROM outbox_events
                    WHERE published_at IS NULL
                      AND next_attempt_at <= now()
                      AND (lease_until IS NULL OR lease_until < now())
                    ORDER BY created_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                    """, (rs, rowNum) -> new OutboxRow(
                    rs.getObject("event_id", java.util.UUID.class),
                    rs.getString("topic"),
                    rs.getString("aggregate_key"),
                    rs.getString("payload")), batchSize);
            for (OutboxRow row : selected) {
                jdbcTemplate.update("""
                        UPDATE outbox_events
                        SET lease_until = now() + make_interval(secs => ?)
                        WHERE event_id = ?
                        """, leaseSeconds, row.eventId());
            }
            return selected;
        });

        if (rows == null) {
            return;
        }
        for (OutboxRow row : rows) {
            publish(row);
        }
    }

    private void publish(OutboxRow row) {
        try {
            kafkaTemplate.send(row.topic(), row.aggregateKey(), row.payload())
                    .get(Duration.ofSeconds(15).toMillis(), TimeUnit.MILLISECONDS);
            jdbcTemplate.update("""
                    UPDATE outbox_events
                    SET published_at = now(), lease_until = NULL, last_error = NULL
                    WHERE event_id = ?
                    """, row.eventId());
        } catch (Exception exception) {
            LOGGER.error("Outbox publish failed for event {} on {} ({})",
                    row.eventId(), row.topic(), exception.getClass().getSimpleName());
            jdbcTemplate.update("""
                    UPDATE outbox_events
                    SET attempts = attempts + 1,
                        next_attempt_at = now() + make_interval(secs =>
                            LEAST(300, power(2, LEAST(attempts, 8))::integer)),
                        lease_until = NULL,
                        last_error = ?
                    WHERE event_id = ?
                    """, exception.getClass().getSimpleName(), row.eventId());
        }
    }

    private record OutboxRow(
            java.util.UUID eventId,
            String topic,
            String aggregateKey,
            String payload) {
    }
}
