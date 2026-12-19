package com.ekart.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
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

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private OutboxWriter outboxWriter;
    @Mock
    private ResultSet resultSet;

    @Test
    void calculatesOrderTotalFromServerSideCatalogPrice() throws Exception {
        when(resultSet.next()).thenReturn(false, true);
        when(resultSet.getBigDecimal("unit_price")).thenReturn(new BigDecimal("12.50"));
        when(resultSet.getString("currency")).thenReturn("USD");
        when(jdbcTemplate.query(
                anyString(),
                any(PreparedStatementSetter.class),
                any(ResultSetExtractor.class)))
                .thenAnswer(invocation -> {
                    ResultSetExtractor<?> extractor = invocation.getArgument(2);
                    return extractor.extractData(resultSet);
                });
        when(jdbcTemplate.update(contains("INSERT INTO orders"), any(PreparedStatementSetter.class))).thenReturn(1);

        OrderService service = new OrderService(jdbcTemplate, outboxWriter);
        OrderController.OrderView created = service.create(
                "checkout-0001",
                new OrderController.CreateOrderRequest("buyer@example.com", "SKU-001", 2));

        assertEquals(new BigDecimal("25.00"), created.amount());
        assertEquals("USD", created.currency());
        ArgumentCaptor<OrderPlaced> event = ArgumentCaptor.forClass(OrderPlaced.class);
        verify(outboxWriter).append(eq(KafkaTopics.ORDER_PLACED), eq(created.orderId()), event.capture());
        assertEquals(new BigDecimal("25.00"), event.getValue().amount());
    }

    @Test
    void rejectsUnknownSkuInsteadOfAcceptingClientSuppliedPrice() throws Exception {
        when(resultSet.next()).thenReturn(false);
        when(jdbcTemplate.query(
                anyString(),
                any(PreparedStatementSetter.class),
                any(ResultSetExtractor.class)))
                .thenAnswer(invocation -> {
                    ResultSetExtractor<?> extractor = invocation.getArgument(2);
                    return extractor.extractData(resultSet);
                });

        OrderService service = new OrderService(jdbcTemplate, outboxWriter);
        org.junit.jupiter.api.Assertions.assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.create("checkout-0002",
                        new OrderController.CreateOrderRequest("buyer@example.com", "SKU-UNKNOWN", 1)));

        verify(outboxWriter, org.mockito.Mockito.never()).append(any(), any(), any());
    }
}
