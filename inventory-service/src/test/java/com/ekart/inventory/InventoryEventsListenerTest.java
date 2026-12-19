package com.ekart.inventory;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ekart.events.InventoryRejected;
import com.ekart.events.InventoryReserved;
import com.ekart.platform.Inbox;
import com.ekart.platform.KafkaTopics;
import com.ekart.platform.OutboxWriter;
import tools.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

@ExtendWith(MockitoExtension.class)
class InventoryEventsListenerTest {
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private Inbox inbox;
    @Mock
    private OutboxWriter outboxWriter;

    private InventoryEventsListener listener;

    @BeforeEach
    void setUp() {
        listener = new InventoryEventsListener(jdbcTemplate, inbox, outboxWriter, new ObjectMapper());
    }

    @Test
    void reservesStockAndPublishesDecisionWhenStockIsAvailable() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(inbox.claim(eventId, "inventory-service")).thenReturn(true);
        when(jdbcTemplate.update(contains("UPDATE inventory_stock"), any(Object[].class))).thenReturn(1);

        listener.onOrderPlaced(orderPlaced(eventId, orderId));

        verify(outboxWriter).append(eq(KafkaTopics.INVENTORY_RESERVED), eq(orderId),
                eq(new InventoryReserved(orderId, "SKU-001", 2)));
        verify(outboxWriter, never()).append(eq(KafkaTopics.INVENTORY_REJECTED), eq(orderId), any());
    }

    @Test
    void publishesRejectionWhenStockCannotBeReserved() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(inbox.claim(eventId, "inventory-service")).thenReturn(true);
        when(jdbcTemplate.update(contains("UPDATE inventory_stock"), any(Object[].class))).thenReturn(0);

        listener.onOrderPlaced(orderPlaced(eventId, orderId));

        verify(outboxWriter).append(eq(KafkaTopics.INVENTORY_REJECTED), eq(orderId),
                eq(new InventoryRejected(orderId, "SKU-001", "Insufficient or unknown inventory")));
        verify(jdbcTemplate, never()).update(contains("INSERT INTO inventory_reservations"), any(Object[].class));
    }

    @Test
    void ignoresRedeliveredEventAlreadyRecordedInInbox() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(inbox.claim(eventId, "inventory-service")).thenReturn(false);

        listener.onOrderPlaced(orderPlaced(eventId, orderId));

        verify(jdbcTemplate, never()).update(any(String.class), any(Object[].class));
        verify(outboxWriter, never()).append(any(), any(), any());
    }

    private static String orderPlaced(UUID eventId, UUID orderId) {
        return """
                {"eventId":"%s","eventType":"OrderPlaced","occurredAt":null,
                 "payload":{"orderId":"%s","customerEmail":"buyer@example.com","sku":"SKU-001",
                 "quantity":2,"amount":25.00,"currency":"USD"}}
                """.formatted(eventId, orderId);
    }
}
