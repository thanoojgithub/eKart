package com.ekart.notification;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class NotificationDispatcher {
    private static final Logger LOGGER = LoggerFactory.getLogger(NotificationDispatcher.class);
    private static final int BATCH_SIZE = 1;
    private static final Duration LEASE_DURATION = Duration.ofMinutes(2);

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final NotificationSender notificationSender;

    public NotificationDispatcher(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate,
            NotificationSender notificationSender) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.notificationSender = notificationSender;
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
                    UUID.randomUUID()), BATCH_SIZE);
            for (Delivery delivery : selected) {
                jdbcTemplate.update("""
                        UPDATE notification_log
                        SET delivery_status = 'PROCESSING',
                            attempts = attempts + 1,
                            lease_token = ?,
                            lease_until = now() + make_interval(secs => ?)
                        WHERE event_id = ?
                        """, delivery.leaseToken(), (int) LEASE_DURATION.toSeconds(), delivery.eventId());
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
            transactionTemplate.executeWithoutResult(status -> jdbcTemplate.update("""
                    UPDATE notification_log
                    SET delivery_status = ?, last_error = NULL,
                        lease_token = NULL, lease_until = NULL
                    WHERE event_id = ? AND delivery_status = 'PROCESSING' AND lease_token = ?
                    """, result.simulated() ? "SIMULATED" : "SENT",
                    delivery.eventId(), delivery.leaseToken()));
        } catch (RuntimeException exception) {
            LOGGER.error("Notification delivery failed for event {}", delivery.eventId(), exception);
            transactionTemplate.executeWithoutResult(status -> jdbcTemplate.update("""
                    UPDATE notification_log
                    SET delivery_status = 'QUEUED',
                        next_attempt_at = now() + make_interval(secs =>
                            LEAST(300, power(2, LEAST(attempts, 8))::integer)),
                        last_error = left(?, 2000),
                        lease_token = NULL,
                        lease_until = NULL
                    WHERE event_id = ? AND delivery_status = 'PROCESSING' AND lease_token = ?
                    """, exception.toString(), delivery.eventId(), delivery.leaseToken()));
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
