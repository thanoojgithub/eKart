package com.ekart.notification;

import com.ekart.events.EventEnvelope;
import com.ekart.events.OrderCompleted;
import com.ekart.events.OrderFailed;
import com.ekart.platform.Inbox;
import com.ekart.platform.KafkaTopics;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class OrderNotificationListener {
    private final JdbcTemplate jdbcTemplate;
    private final Inbox inbox;
    private final ObjectMapper objectMapper;

    public OrderNotificationListener(JdbcTemplate jdbcTemplate, Inbox inbox, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.inbox = inbox;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = {KafkaTopics.ORDER_COMPLETED, KafkaTopics.ORDER_FAILED},
            groupId = "notification-service")
    @Transactional
    public void onOrderOutcome(String json) throws Exception {
        EventEnvelope<Object> envelope =
                objectMapper.readValue(json, new TypeReference<EventEnvelope<Object>>() { });
        if (!inbox.claim(envelope.eventId(), "notification-service")) {
            return;
        }

        String orderId;
        String email;
        String template;
        if ("OrderCompleted".equals(envelope.eventType())) {
            OrderCompleted event = objectMapper.convertValue(envelope.payload(), OrderCompleted.class);
            orderId = event.orderId().toString();
            email = event.customerEmail();
            template = "ORDER_CONFIRMED";
        } else if ("OrderFailed".equals(envelope.eventType())) {
            OrderFailed event = objectMapper.convertValue(envelope.payload(), OrderFailed.class);
            orderId = event.orderId().toString();
            email = event.customerEmail();
            template = "ORDER_FAILED";
        } else {
            throw new IllegalArgumentException("Unsupported notification event: " + envelope.eventType());
        }
        jdbcTemplate.update("""
                INSERT INTO notification_log (event_id, order_id, recipient, template, delivery_status)
                VALUES (?, ?, ?, ?, 'QUEUED')
                """, envelope.eventId(), orderId, email, template);
    }
}
