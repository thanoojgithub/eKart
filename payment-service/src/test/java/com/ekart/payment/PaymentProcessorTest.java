package com.ekart.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ekart.events.PaymentAuthorized;
import com.ekart.platform.KafkaTopics;
import com.ekart.platform.OutboxWriter;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

@ExtendWith(MockitoExtension.class)
class PaymentProcessorTest {
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private TransactionTemplate transactionTemplate;
    @Mock
    private PaymentGateway paymentGateway;
    @Mock
    private OutboxWriter outboxWriter;

    @Test
    void persistsProviderResultAndOutboxUsingStableOrderId() throws Exception {
        UUID orderId = UUID.randomUUID();
        BigDecimal amount = new BigDecimal("25.00");
        when(transactionTemplate.execute(any(TransactionCallback.class))).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        });
        stubExecuteWithoutResult();
        when(jdbcTemplate.query(contains("SELECT order_id"), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    ResultSet resultSet = mock(ResultSet.class);
                    when(resultSet.getObject("order_id", UUID.class)).thenReturn(orderId);
                    when(resultSet.getBigDecimal("amount")).thenReturn(amount);
                    when(resultSet.getString("currency")).thenReturn("USD");
                    RowMapper<?> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(resultSet, 0));
                });
        doReturn(1).when(jdbcTemplate).update(anyString(), any(Object[].class));
        when(paymentGateway.authorize(orderId, amount, "USD"))
                .thenReturn(PaymentGateway.Authorization.approve());

        PaymentProcessor processor = new PaymentProcessor(
                jdbcTemplate, transactionTemplate, paymentGateway, outboxWriter, 1, 120);
        processor.processPending();

        verify(paymentGateway).authorize(orderId, amount, "USD");
        ArgumentCaptor<PaymentAuthorized> event = ArgumentCaptor.forClass(PaymentAuthorized.class);
        verify(outboxWriter).append(eq(KafkaTopics.PAYMENT_AUTHORIZED), eq(orderId), event.capture());
        assertEquals(orderId, event.getValue().orderId());
        assertEquals(amount, event.getValue().amount());
    }

    @Test
    void recordsTransientProviderFailureForIdempotentRetry() throws Exception {
        UUID orderId = UUID.randomUUID();
        when(transactionTemplate.execute(any(TransactionCallback.class))).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        });
        stubExecuteWithoutResult();
        when(jdbcTemplate.query(contains("SELECT order_id"), any(RowMapper.class), any(Object[].class)))
                .thenAnswer(invocation -> {
                    ResultSet resultSet = mock(ResultSet.class);
                    when(resultSet.getObject("order_id", UUID.class)).thenReturn(orderId);
                    when(resultSet.getBigDecimal("amount")).thenReturn(new BigDecimal("25.00"));
                    when(resultSet.getString("currency")).thenReturn("USD");
                    RowMapper<?> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(resultSet, 0));
                });
        when(paymentGateway.authorize(eq(orderId), any(BigDecimal.class), eq("USD")))
                .thenThrow(new IllegalStateException("provider response timed out"));

        PaymentProcessor processor = new PaymentProcessor(
                jdbcTemplate, transactionTemplate, paymentGateway, outboxWriter, 1, 120);
        processor.processPending();

        verify(jdbcTemplate).update(
                contains("SET status = 'PENDING'"),
                eq("IllegalStateException"),
                eq(orderId),
                any(UUID.class));
        verify(outboxWriter, org.mockito.Mockito.never()).append(anyString(), any(), any());
    }

    @SuppressWarnings("unchecked")
    private void stubExecuteWithoutResult() {
        doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(mock(TransactionStatus.class));
            return null;
        }).when(transactionTemplate).executeWithoutResult(any(Consumer.class));
    }
}
