package com.ekart.order;

import com.ekart.events.EventEnvelope;
import com.ekart.events.InventoryRejected;
import com.ekart.events.InventoryReleaseRequested;
import com.ekart.events.InventoryReserved;
import com.ekart.events.OrderCompleted;
import com.ekart.events.OrderFailed;
import com.ekart.events.PaymentAuthorizationRequested;
import com.ekart.events.PaymentAuthorized;
import com.ekart.events.PaymentDeclined;
import com.ekart.platform.Inbox;
import com.ekart.platform.KafkaTopics;
import com.ekart.platform.OutboxWriter;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class OrderEventsListener {
    private final JdbcTemplate jdbcTemplate;
    private final Inbox inbox;
    private final OutboxWriter outboxWriter;
    private final ObjectMapper objectMapper;

    public OrderEventsListener(
            JdbcTemplate jdbcTemplate, Inbox inbox, OutboxWriter outboxWriter, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.inbox = inbox;
        this.outboxWriter = outboxWriter;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = {
            KafkaTopics.INVENTORY_RESERVED, KafkaTopics.INVENTORY_REJECTED,
            KafkaTopics.PAYMENT_AUTHORIZED, KafkaTopics.PAYMENT_DECLINED
    }, groupId = "order-service")
    @Transactional
    public void onMessage(String json) throws Exception {
        EventEnvelope<?> event = objectMapper.readValue(json, new TypeReference<EventEnvelope<Object>>() { });
        if (!inbox.claim(event.eventId(), "order-service")) {
            return;
        }
        switch (event.eventType()) {
            case "InventoryReserved" -> handleInventoryReserved(
                    objectMapper.convertValue(event.payload(), InventoryReserved.class));
            case "InventoryRejected" -> handleInventoryRejected(
                    objectMapper.convertValue(event.payload(), InventoryRejected.class));
            case "PaymentAuthorized" -> handlePaymentAuthorized(
                    objectMapper.convertValue(event.payload(), PaymentAuthorized.class));
            case "PaymentDeclined" -> handlePaymentDeclined(
                    objectMapper.convertValue(event.payload(), PaymentDeclined.class));
            default -> throw new IllegalArgumentException("Unsupported order event: " + event.eventType());
        }
    }

    private void handleInventoryReserved(InventoryReserved event) {
        OrderPaymentDetails details = loadOrderDetails(event.orderId());
        if (details == null) {
            throw new IllegalStateException("Inventory decision received for unknown order " + event.orderId());
        }
        if (!details.sku().equals(event.sku()) || details.quantity() != event.quantity()) {
            throw new IllegalStateException("Inventory reservation does not match order " + event.orderId());
        }
        int updated = jdbcTemplate.update("""
                UPDATE orders SET inventory_status = 'RESERVED'
                WHERE id = ? AND inventory_status IS NULL AND status = 'PENDING'
                """, event.orderId());
        if (updated == 1) {
            outboxWriter.append(KafkaTopics.PAYMENT_AUTHORIZATION_REQUESTED, event.orderId(),
                    new PaymentAuthorizationRequested(event.orderId(), details.amount(), details.currency()));
        }
        maybeFinish(event.orderId());
    }

    private void handleInventoryRejected(InventoryRejected event) {
        OrderPaymentDetails details = loadOrderDetails(event.orderId());
        if (details == null || !details.sku().equals(event.sku())) {
            throw new IllegalStateException("Inventory rejection does not match order " + event.orderId());
        }
        recordDecision(event.orderId(), "inventory_status", "REJECTED", event.reason());
    }

    private void handlePaymentAuthorized(PaymentAuthorized event) {
        OrderPaymentDetails details = loadOrderDetails(event.orderId());
        if (details == null
                || !"RESERVED".equals(details.inventoryStatus())
                || details.amount().compareTo(event.amount()) != 0
                || !details.currency().equals(event.currency())) {
            throw new IllegalStateException("Payment authorization does not match reserved order " + event.orderId());
        }
        recordDecision(event.orderId(), "payment_status", "AUTHORIZED", null);
    }

    private void handlePaymentDeclined(PaymentDeclined event) {
        OrderPaymentDetails details = loadOrderDetails(event.orderId());
        if (details == null || !"RESERVED".equals(details.inventoryStatus())) {
            throw new IllegalStateException("Payment decline received before reservation for order " + event.orderId());
        }
        recordDecision(event.orderId(), "payment_status", "DECLINED", event.reason());
    }

    private OrderPaymentDetails loadOrderDetails(UUID orderId) {
        return jdbcTemplate.query("""
                SELECT amount, currency, sku, quantity, inventory_status
                FROM orders WHERE id = ? FOR UPDATE
                """, resultSet -> resultSet.next()
                ? new OrderPaymentDetails(
                        resultSet.getBigDecimal("amount"),
                        resultSet.getString("currency"),
                        resultSet.getString("sku"),
                        resultSet.getInt("quantity"),
                        resultSet.getString("inventory_status"))
                : null, orderId);
    }

    private void recordDecision(UUID orderId, String column, String decision, String reason) {
        jdbcTemplate.update("""
                UPDATE orders SET %s = ?, failure_reason = COALESCE(?, failure_reason)
                WHERE id = ? AND status = 'PENDING' AND %s IS NULL
                """.formatted(column, column), decision, reason, orderId);
        maybeFinish(orderId);
    }

    private void maybeFinish(UUID orderId) {
        OrderState state = jdbcTemplate.query("""
                SELECT customer_email, inventory_status, payment_status, failure_reason,
                       sku, quantity, inventory_release_requested, status
                FROM orders WHERE id = ? FOR UPDATE
                """, resultSet -> resultSet.next() ? new OrderState(
                resultSet.getString("customer_email"),
                resultSet.getString("inventory_status"),
                resultSet.getString("payment_status"),
                resultSet.getString("failure_reason"),
                resultSet.getString("sku"),
                resultSet.getInt("quantity"),
                resultSet.getBoolean("inventory_release_requested"),
                resultSet.getString("status")) : null, orderId);
        if (state == null) {
            throw new IllegalStateException("Decision received for unknown order " + orderId);
        }
        if ("REJECTED".equals(state.inventoryStatus()) || "DECLINED".equals(state.paymentStatus())) {
            boolean newlyFailed = transition(orderId, "FAILED");
            if (newlyFailed) {
                outboxWriter.append(KafkaTopics.ORDER_FAILED, orderId,
                        new OrderFailed(orderId, state.customerEmail(),
                                state.failureReason() == null ? "Order processing failed" : state.failureReason()));
            }
            if ("DECLINED".equals(state.paymentStatus())
                    && "RESERVED".equals(state.inventoryStatus())
                    && !state.inventoryReleaseRequested()
                    && (newlyFailed || "FAILED".equals(state.status()))) {
                jdbcTemplate.update("""
                        UPDATE orders SET inventory_release_requested = true
                        WHERE id = ? AND inventory_release_requested = false
                        """, orderId);
                outboxWriter.append(KafkaTopics.INVENTORY_RELEASE_REQUESTED, orderId,
                        new InventoryReleaseRequested(orderId, state.sku(), state.quantity()));
            }
        } else if ("RESERVED".equals(state.inventoryStatus()) && "AUTHORIZED".equals(state.paymentStatus())) {
            if (transition(orderId, "COMPLETED")) {
                outboxWriter.append(KafkaTopics.ORDER_COMPLETED, orderId,
                        new OrderCompleted(orderId, state.customerEmail()));
            }
        }
    }

    private boolean transition(UUID orderId, String status) {
        return jdbcTemplate.update("""
                UPDATE orders SET status = ?, updated_at = now()
                WHERE id = ? AND status = 'PENDING'
                """, status, orderId) == 1;
    }

    private record OrderState(
            String customerEmail,
            String inventoryStatus,
            String paymentStatus,
            String failureReason,
            String sku,
            int quantity,
            boolean inventoryReleaseRequested,
            String status) {
    }

    private record OrderPaymentDetails(
            java.math.BigDecimal amount,
            String currency,
            String sku,
            int quantity,
            String inventoryStatus) {
    }
}
