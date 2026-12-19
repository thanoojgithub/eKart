package com.ekart.order;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ekart.events.OrderFailed;
import com.ekart.events.PaymentAuthorizationRequested;
import com.ekart.platform.Inbox;
import com.ekart.platform.KafkaTopics;
import com.ekart.platform.OutboxWriter;
import java.sql.ResultSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class OrderEventsListenerTest {
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private Inbox inbox;
    @Mock
    private OutboxWriter outboxWriter;
    @Mock
    private ResultSet resultSet;

    @Test
    void failsOutOfStockOrderWithoutRequestingPaymentAuthorization() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(inbox.claim(eventId, "order-service")).thenReturn(true);
        when(jdbcTemplate.update(contains("inventory_status"), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.update(contains("SET status = ?"), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.query(contains("FOR UPDATE"),
                any(ResultSetExtractor.class), any(Object[].class)))
                .thenAnswer(invocation -> ((ResultSetExtractor<?>) invocation.getArgument(1))
                        .extractData(resultSet));
        when(resultSet.next()).thenReturn(true);
        when(resultSet.getString(anyString())).thenAnswer(invocation -> switch ((String) invocation.getArgument(0)) {
            case "customer_email" -> "buyer@example.com";
            case "inventory_status" -> "REJECTED";
            case "failure_reason" -> "Insufficient stock";
            case "sku" -> "SKU-001";
            case "status" -> "PENDING";
            default -> null;
        });
        when(resultSet.getInt("quantity")).thenReturn(2);

        OrderEventsListener listener = new OrderEventsListener(
                jdbcTemplate, inbox, outboxWriter, new ObjectMapper());
        listener.onMessage(inventoryRejected(eventId, orderId));

        verify(outboxWriter).append(eq(KafkaTopics.ORDER_FAILED), eq(orderId),
                eq(new OrderFailed(orderId, "buyer@example.com", "Insufficient stock")));
        verify(outboxWriter, never()).append(
                eq(KafkaTopics.PAYMENT_AUTHORIZATION_REQUESTED),
                eq(orderId),
                any(PaymentAuthorizationRequested.class));
    }

    private static String inventoryRejected(UUID eventId, UUID orderId) {
        return """
                {"eventId":"%s","eventType":"InventoryRejected","occurredAt":null,
                 "payload":{"orderId":"%s","sku":"SKU-001","reason":"Insufficient stock"}}
                """.formatted(eventId, orderId);
    }
}
