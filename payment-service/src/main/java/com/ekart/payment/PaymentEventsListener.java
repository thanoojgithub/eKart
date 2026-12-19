package com.ekart.payment;

import com.ekart.events.EventEnvelope;
import com.ekart.events.PaymentAuthorizationRequested;
import com.ekart.platform.Inbox;
import com.ekart.platform.KafkaTopics;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class PaymentEventsListener {
    private final JdbcTemplate jdbcTemplate;
    private final Inbox inbox;
    private final ObjectMapper objectMapper;

    public PaymentEventsListener(
            JdbcTemplate jdbcTemplate,
            Inbox inbox,
            ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.inbox = inbox;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = KafkaTopics.PAYMENT_AUTHORIZATION_REQUESTED, groupId = "payment-service")
    @Transactional
    public void onAuthorizationRequested(String json) throws Exception {
        EventEnvelope<PaymentAuthorizationRequested> envelope =
                objectMapper.readValue(json, new TypeReference<EventEnvelope<PaymentAuthorizationRequested>>() { });
        if (!inbox.claim(envelope.eventId(), "payment-service")) {
            return;
        }

        PaymentAuthorizationRequested request = envelope.payload();
        jdbcTemplate.update("""
                INSERT INTO payment_attempts (order_id, amount, currency, status, failure_reason)
                VALUES (?, ?, ?, 'PENDING', NULL)
                ON CONFLICT (order_id) DO NOTHING
                """, request.orderId(), request.amount(), request.currency());
    }
}
