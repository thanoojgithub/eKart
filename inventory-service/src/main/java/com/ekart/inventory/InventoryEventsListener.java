package com.ekart.inventory;

import com.ekart.events.EventEnvelope;
import com.ekart.events.InventoryRejected;
import com.ekart.events.InventoryReleaseRequested;
import com.ekart.events.InventoryReleased;
import com.ekart.events.InventoryReserved;
import com.ekart.events.OrderPlaced;
import com.ekart.platform.Inbox;
import com.ekart.platform.KafkaTopics;
import com.ekart.platform.OutboxWriter;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class InventoryEventsListener {
    private final JdbcTemplate jdbcTemplate;
    private final Inbox inbox;
    private final OutboxWriter outboxWriter;
    private final ObjectMapper objectMapper;

    public InventoryEventsListener(
            JdbcTemplate jdbcTemplate, Inbox inbox, OutboxWriter outboxWriter, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.inbox = inbox;
        this.outboxWriter = outboxWriter;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = KafkaTopics.ORDER_PLACED, groupId = "inventory-service")
    @Transactional
    public void onOrderPlaced(String json) throws Exception {
        EventEnvelope<OrderPlaced> envelope =
                objectMapper.readValue(json, new TypeReference<EventEnvelope<OrderPlaced>>() { });
        if (!inbox.claim(envelope.eventId(), "inventory-service")) {
            return;
        }

        OrderPlaced order = envelope.payload();
        int reserved = jdbcTemplate.update("""
                UPDATE inventory_stock
                SET available = available - ?, updated_at = now()
                WHERE sku = ? AND available >= ?
                """, order.quantity(), order.sku(), order.quantity());
        if (reserved == 1) {
            jdbcTemplate.update("""
                    INSERT INTO inventory_reservations (order_id, sku, quantity, status)
                    VALUES (?, ?, ?, 'RESERVED')
                    """, order.orderId(), order.sku(), order.quantity());
            outboxWriter.append(KafkaTopics.INVENTORY_RESERVED, order.orderId(),
                    new InventoryReserved(order.orderId(), order.sku(), order.quantity()));
        } else {
            outboxWriter.append(KafkaTopics.INVENTORY_REJECTED, order.orderId(),
                    new InventoryRejected(order.orderId(), order.sku(), "Insufficient or unknown inventory"));
        }
    }

    @KafkaListener(topics = KafkaTopics.INVENTORY_RELEASE_REQUESTED, groupId = "inventory-service")
    @Transactional
    public void onInventoryReleaseRequested(String json) throws Exception {
        EventEnvelope<InventoryReleaseRequested> envelope =
                objectMapper.readValue(json, new TypeReference<EventEnvelope<InventoryReleaseRequested>>() { });
        if (!inbox.claim(envelope.eventId(), "inventory-service")) {
            return;
        }

        InventoryReleaseRequested request = envelope.payload();
        List<Reservation> reservations = jdbcTemplate.query("""
                UPDATE inventory_reservations
                SET status = 'RELEASED'
                WHERE order_id = ? AND status = 'RESERVED'
                RETURNING sku, quantity
                """, (resultSet, rowNum) -> new Reservation(
                resultSet.getString("sku"), resultSet.getInt("quantity")), request.orderId());
        if (reservations.isEmpty()) {
            String existingStatus = jdbcTemplate.query("""
                    SELECT status FROM inventory_reservations WHERE order_id = ?
                    """, resultSet -> resultSet.next() ? resultSet.getString("status") : null, request.orderId());
            if (!"RELEASED".equals(existingStatus)) {
                throw new IllegalStateException("Cannot release missing inventory reservation for " + request.orderId());
            }
            return;
        }

        Reservation reservation = reservations.get(0);
        int updated = jdbcTemplate.update("""
                    UPDATE inventory_stock
                    SET available = available + ?, updated_at = now()
                    WHERE sku = ?
                    """, reservation.quantity(), reservation.sku());
        if (updated != 1) {
            throw new IllegalStateException("Inventory SKU missing during compensation: " + reservation.sku());
        }
        outboxWriter.append(KafkaTopics.INVENTORY_RELEASED, request.orderId(),
                new InventoryReleased(request.orderId(), reservation.sku(), reservation.quantity()));
    }

    private record Reservation(String sku, int quantity) {
    }
}
