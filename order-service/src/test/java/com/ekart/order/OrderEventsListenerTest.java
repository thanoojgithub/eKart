package com.ekart.order;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ekart.events.OrderFailed;
import com.ekart.events.PaymentAuthorizationRequested;
import com.ekart.platform.Inbox;
import com.ekart.platform.KafkaTopics;
import com.ekart.platform.OutboxWriter;
import java.math.BigDecimal;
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

    @Test
    void failsOutOfStockOrderWithoutRequestingPaymentAuthorization() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(inbox.claim(eventId, "order-service")).thenReturn(true);
        when(jdbcTemplate.query(contains("SELECT amount"), any(ResultSetExtractor.class), any(Object[].class)))
                .thenAnswer(invocation -> ((ResultSetExtractor<?>) invocation.getArgument(1))
                        .extractData(paymentDetailsResultSet(null)));
        when(jdbcTemplate.update(contains("inventory_status"), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.update(contains("SET status = ?"), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.query(contains("SELECT customer_email"),
                any(ResultSetExtractor.class), any(Object[].class)))
                .thenAnswer(invocation -> ((ResultSetExtractor<?>) invocation.getArgument(1))
                        .extractData(orderStateResultSet("REJECTED", "PENDING")));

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

    @Test
    void requestsPaymentOnlyAfterInventoryReservation() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(inbox.claim(eventId, "order-service")).thenReturn(true);
        when(jdbcTemplate.query(contains("SELECT amount"), any(ResultSetExtractor.class), any(Object[].class)))
                .thenAnswer(invocation -> ((ResultSetExtractor<?>) invocation.getArgument(1))
                        .extractData(paymentDetailsResultSet(null)));
        when(jdbcTemplate.update(contains("SET inventory_status"), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.query(contains("SELECT customer_email"),
                any(ResultSetExtractor.class), any(Object[].class)))
                .thenAnswer(invocation -> ((ResultSetExtractor<?>) invocation.getArgument(1))
                        .extractData(orderStateResultSet("RESERVED", "PENDING")));

        OrderEventsListener listener = new OrderEventsListener(
                jdbcTemplate, inbox, outboxWriter, new ObjectMapper());
        listener.onMessage(inventoryReserved(eventId, orderId));

        verify(outboxWriter).append(eq(KafkaTopics.PAYMENT_AUTHORIZATION_REQUESTED), eq(orderId),
                eq(new PaymentAuthorizationRequested(orderId, new BigDecimal("25.00"), "USD")));
    }

    private static ResultSet paymentDetailsResultSet(String inventoryStatus) throws Exception {
        ResultSet resultSet = org.mockito.Mockito.mock(ResultSet.class);
        when(resultSet.next()).thenReturn(true);
        when(resultSet.getBigDecimal("amount")).thenReturn(new BigDecimal("25.00"));
        when(resultSet.getString("currency")).thenReturn("USD");
        when(resultSet.getString("sku")).thenReturn("SKU-001");
        when(resultSet.getInt("quantity")).thenReturn(2);
        when(resultSet.getString("inventory_status")).thenReturn(inventoryStatus);
        return resultSet;
    }

    private static ResultSet orderStateResultSet(String inventoryStatus, String status) throws Exception {
        ResultSet resultSet = org.mockito.Mockito.mock(ResultSet.class);
        when(resultSet.next()).thenReturn(true);
        when(resultSet.getString(anyString())).thenAnswer(invocation -> switch ((String) invocation.getArgument(0)) {
            case "customer_email" -> "buyer@example.com";
            case "inventory_status" -> inventoryStatus;
            case "failure_reason" -> "REJECTED".equals(inventoryStatus) ? "Insufficient stock" : null;
            case "sku" -> "SKU-001";
            case "status" -> status;
            default -> null;
        });
        when(resultSet.getInt("quantity")).thenReturn(2);
        when(resultSet.getBoolean("inventory_release_requested")).thenReturn(false);
        return resultSet;
    }

    private static String inventoryRejected(UUID eventId, UUID orderId) {
        return """
                {"eventId":"%s","eventType":"InventoryRejected","occurredAt":null,
                 "payload":{"orderId":"%s","sku":"SKU-001","reason":"Insufficient stock"}}
                """.formatted(eventId, orderId);
    }

    private static String inventoryReserved(UUID eventId, UUID orderId) {
        return """
                {"eventId":"%s","eventType":"InventoryReserved","occurredAt":null,
                 "payload":{"orderId":"%s","sku":"SKU-001","quantity":2}}
                """.formatted(eventId, orderId);
    }
}