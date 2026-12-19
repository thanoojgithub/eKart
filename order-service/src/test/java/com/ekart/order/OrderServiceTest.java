package com.ekart.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ekart.events.OrderPlaced;
import com.ekart.platform.KafkaTopics;
import com.ekart.platform.OutboxWriter;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private OutboxWriter outboxWriter;

    @Test
    void calculatesOrderTotalFromServerSideCatalogPrice() throws Exception {
        when(jdbcTemplate.query(anyString(), any(PreparedStatementSetter.class), any(ResultSetExtractor.class)))
                .thenAnswer(invocation -> {
                    String sql = invocation.getArgument(0);
                    ResultSet resultSet = org.mockito.Mockito.mock(ResultSet.class);
                    if (sql.contains("product_catalog")) {
                        when(resultSet.next()).thenReturn(true);
                        when(resultSet.getBigDecimal("unit_price")).thenReturn(new BigDecimal("12.50"));
                        when(resultSet.getString("currency")).thenReturn("USD");
                    } else {
                        when(resultSet.next()).thenReturn(false);
                    }
                    return ((ResultSetExtractor<?>) invocation.getArgument(2)).extractData(resultSet);
                });
        when(jdbcTemplate.update(contains("INSERT INTO orders"), any(Object[].class))).thenReturn(1);

        OrderService service = new OrderService(jdbcTemplate, outboxWriter);
        OrderController.OrderView created = service.create(
                "checkout-0001",
                "customer-1",
                "buyer@example.com",
                new OrderController.CreateOrderRequest("buyer@example.com", "SKU-001", 2));

        assertEquals(new BigDecimal("25.00"), created.amount());
        assertEquals("USD", created.currency());
        ArgumentCaptor<OrderPlaced> event = ArgumentCaptor.forClass(OrderPlaced.class);
        verify(outboxWriter).append(eq(KafkaTopics.ORDER_PLACED), eq(created.orderId()), event.capture());
        assertEquals(new BigDecimal("25.00"), event.getValue().amount());
    }

    @Test
    void rejectsUnknownSku() throws Exception {
        when(jdbcTemplate.query(anyString(), any(PreparedStatementSetter.class), any(ResultSetExtractor.class)))
                .thenAnswer(invocation -> {
                    ResultSet resultSet = org.mockito.Mockito.mock(ResultSet.class);
                    when(resultSet.next()).thenReturn(false);
                    return ((ResultSetExtractor<?>) invocation.getArgument(2)).extractData(resultSet);
                });

        OrderService service = new OrderService(jdbcTemplate, outboxWriter);
        assertThrows(ResponseStatusException.class, () -> service.create(
                "checkout-0002",
                "customer-1",
                "buyer@example.com",
                new OrderController.CreateOrderRequest("buyer@example.com", "SKU-UNKNOWN", 1)));

        verify(jdbcTemplate, never()).update(contains("INSERT INTO orders"), any(Object[].class));
        verify(outboxWriter, never()).append(any(), any(), any());
    }

    @Test
    void rejectsSameIdempotencyKeyForDifferentRequest() throws Exception {
        UUID orderId = UUID.randomUUID();
        when(jdbcTemplate.query(anyString(), any(PreparedStatementSetter.class), any(ResultSetExtractor.class)))
                .thenAnswer(invocation -> {
                    ResultSet resultSet = org.mockito.Mockito.mock(ResultSet.class);
                    when(resultSet.next()).thenReturn(true);
                    when(resultSet.getObject("id", UUID.class)).thenReturn(orderId);
                    when(resultSet.getString("status")).thenReturn("PENDING");
                    when(resultSet.getString("customer_email")).thenReturn("buyer@example.com");
                    when(resultSet.getString("sku")).thenReturn("SKU-001");
                    when(resultSet.getInt("quantity")).thenReturn(2);
                    when(resultSet.getBigDecimal("amount")).thenReturn(new BigDecimal("25.00"));
                    when(resultSet.getString("currency")).thenReturn("USD");
                    return ((ResultSetExtractor<?>) invocation.getArgument(2)).extractData(resultSet);
                });

        OrderService service = new OrderService(jdbcTemplate, outboxWriter);
        assertThrows(ResponseStatusException.class, () -> service.create(
                "checkout-0003",
                "customer-1",
                "buyer@example.com",
                new OrderController.CreateOrderRequest("buyer@example.com", "SKU-001", 3)));

        verify(jdbcTemplate, never()).update(contains("INSERT INTO orders"), any(Object[].class));
    }

    @Test
    void hidesOrdersOwnedByAnotherCustomer() throws Exception {
        UUID orderId = UUID.randomUUID();
        when(jdbcTemplate.query(contains("AND customer_id = ?"),
                any(PreparedStatementSetter.class), any(ResultSetExtractor.class)))
                .thenAnswer(invocation -> {
                    ResultSet resultSet = org.mockito.Mockito.mock(ResultSet.class);
                    when(resultSet.next()).thenReturn(false);
                    return ((ResultSetExtractor<?>) invocation.getArgument(2)).extractData(resultSet);
                });

        OrderService service = new OrderService(jdbcTemplate, outboxWriter);
        assertThrows(ResponseStatusException.class, () -> service.get(orderId, "another-customer"));

        verify(jdbcTemplate).query(contains("AND customer_id = ?"),
                any(PreparedStatementSetter.class), any(ResultSetExtractor.class));
    }
}