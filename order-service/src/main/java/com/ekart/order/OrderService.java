package com.ekart.order;

import com.ekart.events.OrderPlaced;
import com.ekart.platform.KafkaTopics;
import com.ekart.platform.OutboxWriter;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class OrderService {
    private final JdbcTemplate jdbcTemplate;
    private final OutboxWriter outboxWriter;

    public OrderService(JdbcTemplate jdbcTemplate, OutboxWriter outboxWriter) {
        this.jdbcTemplate = jdbcTemplate;
        this.outboxWriter = outboxWriter;
    }

    @Transactional
    public OrderController.OrderView create(
            String key,
            String customerId,
            String customerEmail,
            OrderController.CreateOrderRequest request) {
        if (key == null || key.isBlank() || key.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Idempotency-Key");
        }
        String normalizedKey = key.trim();
        if (normalizedKey.length() < 8) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key must contain at least 8 characters");
        }
        if (customerId == null || customerId.isBlank() || customerId.length() > 255
                || customerEmail == null || customerEmail.isBlank() || customerEmail.length() > 254) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid customer identity");
        }
        OrderController.OrderView existing = findByIdempotencyKey(customerId, normalizedKey);
        if (existing != null) {
            return sameRequest(existing, request) ? existing : idempotencyConflict();
        }

        Product product = jdbcTemplate.query("""
                SELECT unit_price, currency FROM product_catalog
                WHERE sku = ? AND active = true
                """, statement -> statement.setString(1, request.sku()), resultSet -> resultSet.next()
                ? new Product(resultSet.getBigDecimal("unit_price"), resultSet.getString("currency"))
                : null);
        if (product == null) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Unknown or inactive SKU");
        }
        BigDecimal amount = product.unitPrice().multiply(BigDecimal.valueOf(request.quantity()));
        UUID orderId = UUID.randomUUID();
        int inserted = jdbcTemplate.update("""
                INSERT INTO orders
                    (id, customer_id, idempotency_key, customer_email, sku, quantity, amount, currency, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING')
                ON CONFLICT (customer_id, idempotency_key) DO NOTHING
                """, orderId, customerId, normalizedKey, customerEmail, request.sku(), request.quantity(),
                amount, product.currency());
        if (inserted == 0) {
            existing = findByIdempotencyKey(customerId, normalizedKey);
            if (existing == null) {
                throw new IllegalStateException("Idempotent order disappeared after a conflicting insert");
            }
            if (!sameRequest(existing, request)) {
                return idempotencyConflict();
            }
            return existing;
        }

        outboxWriter.append(KafkaTopics.ORDER_PLACED, orderId, new OrderPlaced(
                orderId, customerEmail, request.sku(), request.quantity(), amount, product.currency()));
        return new OrderController.OrderView(orderId, "PENDING", customerEmail,
                request.sku(), request.quantity(), amount, product.currency());
    }

    @Transactional(readOnly = true)
    public OrderController.OrderView get(UUID orderId, String customerId) {
        String sql = customerId == null
                ? """
                  SELECT id, status, customer_email, sku, quantity, amount, currency
                  FROM orders WHERE id = ?
                  """
                : """
                  SELECT id, status, customer_email, sku, quantity, amount, currency
                  FROM orders WHERE id = ? AND customer_id = ?
                  """;
        OrderController.OrderView order = customerId == null
                ? jdbcTemplate.query(sql, statement -> statement.setObject(1, orderId),
                        resultSet -> resultSet.next() ? map(resultSet) : null)
                : jdbcTemplate.query(sql, statement -> {
                    statement.setObject(1, orderId);
                    statement.setString(2, customerId);
                }, resultSet -> resultSet.next() ? map(resultSet) : null);
        if (order == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
        }
        return order;
    }

    private OrderController.OrderView findByIdempotencyKey(String customerId, String key) {
        return jdbcTemplate.query("""
                SELECT id, status, customer_email, sku, quantity, amount, currency
                FROM orders WHERE customer_id = ? AND idempotency_key = ?
                """, statement -> {
                    statement.setString(1, customerId);
                    statement.setString(2, key);
                },
                resultSet -> resultSet.next() ? map(resultSet) : null);
    }

    private static boolean sameRequest(OrderController.OrderView existing, OrderController.CreateOrderRequest request) {
        return existing.sku().equals(request.sku())
                && existing.quantity() == request.quantity();
    }

    private static OrderController.OrderView idempotencyConflict() {
        throw new ResponseStatusException(
                HttpStatus.CONFLICT, "Idempotency-Key was already used with a different request");
    }

    private static OrderController.OrderView map(java.sql.ResultSet resultSet) throws java.sql.SQLException {
        return new OrderController.OrderView(
                resultSet.getObject("id", UUID.class),
                resultSet.getString("status"),
                resultSet.getString("customer_email"),
                resultSet.getString("sku"),
                resultSet.getInt("quantity"),
                resultSet.getBigDecimal("amount"),
                resultSet.getString("currency"));
    }

    private record Product(BigDecimal unitPrice, String currency) {
    }
}
