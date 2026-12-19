package com.ekart.notification;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class NotificationDispatcher {
    private static final Logger LOGGER = LoggerFactory.getLogger(NotificationDispatcher.class);

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final NotificationSender notificationSender;
    private final int batchSize;
    private final int leaseSeconds;
    private final int maxAttempts;

    public NotificationDispatcher(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate,
            NotificationSender notificationSender,
            @Value("${ekart.notification.batch-size:1}") int batchSize,
            @Value("${ekart.notification.lease-seconds:120}") int leaseSeconds,
            @Value("${ekart.notification.max-attempts:12}") int maxAttempts) {
        if (batchSize < 1 || leaseSeconds < 30 || maxAttempts < 1) {
            throw new IllegalArgumentException("Invalid notification batch, lease, or retry limit");
        }
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.notificationSender = notificationSender;
        this.batchSize = batchSize;
        this.leaseSeconds = leaseSeconds;
        this.maxAttempts = maxAttempts;
    }

    @Scheduled(fixedDelayString = "${ekart.notification.poll-interval:1000}")
    public void dispatchPending() {
        List<Delivery> deliveries = transactionTemplate.execute(status -> {
            List<Delivery> selected = jdbcTemplate.query("""
                    SELECT event_id, order_id, recipient, template
                    FROM notification_log
                    WHERE (delivery_status = 'QUEUED' AND next_attempt_at <= now())
                       OR (delivery_status = 'PROCESSING' AND lease_until < now())
                    ORDER BY created_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                    """, (resultSet, rowNum) -> new Delivery(
                    resultSet.getObject("event_id", UUID.class),
                    resultSet.getObject("order_id", UUID.class),
                    resultSet.getString("recipient"),
                    resultSet.getString("template"),
                    UUID.randomUUID()), batchSize);
            for (Delivery delivery : selected) {
                jdbcTemplate.update("""
                        UPDATE notification_log
                        SET delivery_status = 'PROCESSING',
                            attempts = attempts + 1,
                            lease_token = ?,
                            lease_until = now() + make_interval(secs => ?)
                        WHERE event_id = ?
                        """, delivery.leaseToken(), leaseSeconds, delivery.eventId());
            }
            return selected;
        });

        if (deliveries != null) {
            deliveries.forEach(this::deliver);
        }
    }

    private void deliver(Delivery delivery) {
        try {
            NotificationSender.DeliveryResult result = notificationSender.send(
                    delivery.eventId(), delivery.orderId(), delivery.recipient(), delivery.template());
            if (result == null) {
                throw new IllegalStateException("Notification sender returned no delivery result");
            }
            transactionTemplate.executeWithoutResult(status -> jdbcTemplate.update("""
                    UPDATE notification_log
                    SET delivery_status = ?, last_error = NULL,
                        lease_token = NULL, lease_until = NULL
                    WHERE event_id = ? AND delivery_status = 'PROCESSING' AND lease_token = ?
                    """, result.simulated() ? "SIMULATED" : "SENT",
                    delivery.eventId(), delivery.leaseToken()));
        } catch (RuntimeException exception) {
            String errorCode = exception.getClass().getSimpleName();
            LOGGER.error("Notification delivery failed for event {} ({})", delivery.eventId(), errorCode);
            transactionTemplate.executeWithoutResult(status -> jdbcTemplate.update("""
                    UPDATE notification_log
                    SET delivery_status = CASE WHEN attempts >= ? THEN 'FAILED' ELSE 'QUEUED' END,
                        next_attempt_at = now() + make_interval(secs =>
                            LEAST(300, power(2, LEAST(attempts, 8))::integer)),
                        last_error = ?,
                        lease_token = NULL,
                        lease_until = NULL
                    WHERE event_id = ? AND delivery_status = 'PROCESSING' AND lease_token = ?
                    """, maxAttempts, errorCode, delivery.eventId(), delivery.leaseToken()));
        }
    }

    private record Delivery(
            UUID eventId,
            UUID orderId,
            String recipient,
            String template,
            UUID leaseToken) {
    }
}