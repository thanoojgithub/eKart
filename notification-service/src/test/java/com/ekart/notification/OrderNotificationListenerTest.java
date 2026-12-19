package com.ekart.notification;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ekart.platform.Inbox;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class OrderNotificationListenerTest {
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private Inbox inbox;

    private OrderNotificationListener listener;

    @BeforeEach
    void setUp() {
        listener = new OrderNotificationListener(jdbcTemplate, inbox, new ObjectMapper());
    }

    @Test
    void storesNotificationForDurableAsynchronousDelivery() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(inbox.claim(eventId, "notification-service")).thenReturn(true);

        listener.onOrderOutcome(orderCompleted(eventId, orderId));

        verify(jdbcTemplate).update(
                contains("INSERT INTO notification_log"),
                eq(eventId),
                eq(orderId.toString()),
                eq("buyer@example.com"),
                eq("ORDER_CONFIRMED"));
    }

    @Test
    void doesNotQueueDuplicateEvent() throws Exception {
        UUID eventId = UUID.randomUUID();
        when(inbox.claim(eventId, "notification-service")).thenReturn(false);

        listener.onOrderOutcome(orderCompleted(eventId, UUID.randomUUID()));

        verify(jdbcTemplate, never()).update(any(String.class), any(Object[].class));
    }

    private static String orderCompleted(UUID eventId, UUID orderId) {
        return """
                {"eventId":"%s","eventType":"OrderCompleted","occurredAt":null,
                 "payload":{"orderId":"%s","customerEmail":"buyer@example.com"}}
                """.formatted(eventId, orderId);
    }
}
