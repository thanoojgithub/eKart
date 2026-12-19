package com.ekart.payment;

import com.ekart.events.PaymentAuthorized;
import com.ekart.events.PaymentDeclined;
import com.ekart.platform.KafkaTopics;
import com.ekart.platform.OutboxWriter;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class PaymentProcessor {
    private static final Logger LOGGER = LoggerFactory.getLogger(PaymentProcessor.class);

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final PaymentGateway paymentGateway;
    private final OutboxWriter outboxWriter;
    private final int batchSize;
    private final int leaseSeconds;

    public PaymentProcessor(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate,
            PaymentGateway paymentGateway,
            OutboxWriter outboxWriter,
            @Value("${ekart.payment.batch-size:1}") int batchSize,
            @Value("${ekart.payment.lease-seconds:120}") int leaseSeconds) {
        if (batchSize < 1 || leaseSeconds < 30) {
            throw new IllegalArgumentException("Payment batch size must be positive and lease at least 30 seconds");
        }
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.paymentGateway = paymentGateway;
        this.outboxWriter = outboxWriter;
        this.batchSize = batchSize;
        this.leaseSeconds = leaseSeconds;
    }

    @Scheduled(fixedDelayString = "${ekart.payment.poll-interval:1000}")
    public void processPending() {
        List<PaymentWork> workItems = transactionTemplate.execute(status -> {
            List<PaymentWork> selected = jdbcTemplate.query("""
                    SELECT order_id, amount, currency
                    FROM payment_attempts
                    WHERE (status = 'PENDING' AND next_attempt_at <= now())
                       OR (status = 'PROCESSING' AND lease_until < now())
                    ORDER BY created_at
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                    """, (resultSet, rowNum) -> new PaymentWork(
                    resultSet.getObject("order_id", UUID.class),
                    resultSet.getBigDecimal("amount"),
                    resultSet.getString("currency"),
                    UUID.randomUUID()), batchSize);
            for (PaymentWork item : selected) {
                jdbcTemplate.update("""
                        UPDATE payment_attempts
                        SET status = 'PROCESSING',
                            attempts = attempts + 1,
                            lease_token = ?,
                            lease_until = now() + make_interval(secs => ?)
                        WHERE order_id = ?
                        """, item.leaseToken(), leaseSeconds, item.orderId());
            }
            return selected;
        });

        if (workItems != null) {
            workItems.forEach(this::authorize);
        }
    }

    private void authorize(PaymentWork work) {
        PaymentGateway.Authorization result;
        try {
            result = Objects.requireNonNull(
                    paymentGateway.authorize(work.orderId(), work.amount(), work.currency()),
                    "Payment gateway returned no authorization result");
        } catch (RuntimeException exception) {
            LOGGER.error("Payment authorization outcome is unknown for order {} ({})",
                    work.orderId(), exception.getClass().getSimpleName());
            transactionTemplate.executeWithoutResult(status -> jdbcTemplate.update("""
                    UPDATE payment_attempts
                    SET status = 'PENDING',
                        next_attempt_at = now() + make_interval(secs =>
                            LEAST(300, power(2, LEAST(attempts, 8))::integer)),
                        last_error = left(?, 2000),
                        lease_token = NULL,
                        lease_until = NULL
                    WHERE order_id = ? AND status = 'PROCESSING' AND lease_token = ?
                    """, exception.getClass().getSimpleName(), work.orderId(), work.leaseToken()));
            return;
        }

        transactionTemplate.executeWithoutResult(status -> {
            String paymentStatus = result.approved() ? "AUTHORIZED" : "DECLINED";
            int updated = jdbcTemplate.update("""
                    UPDATE payment_attempts
                    SET status = ?, failure_reason = ?, last_error = NULL,
                        lease_token = NULL, lease_until = NULL
                    WHERE order_id = ? AND status = 'PROCESSING' AND lease_token = ?
                    """, paymentStatus, result.reason(), work.orderId(), work.leaseToken());
            if (updated != 1) {
                return;
            }
            if (result.approved()) {
                outboxWriter.append(KafkaTopics.PAYMENT_AUTHORIZED, work.orderId(),
                        new PaymentAuthorized(work.orderId(), work.amount(), work.currency()));
            } else {
                outboxWriter.append(KafkaTopics.PAYMENT_DECLINED, work.orderId(),
                        new PaymentDeclined(work.orderId(), result.reason()));
            }
        });
    }

    private record PaymentWork(UUID orderId, BigDecimal amount, String currency, UUID leaseToken) {
    }
}