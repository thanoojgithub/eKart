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
    public OrderController.OrderView create(String key, OrderController.CreateOrderRequest request) {
        String normalizedKey = key.trim();
        if (normalizedKey.length() < 8) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key must contain at least 8 characters");
        }
        OrderController.OrderView existing = findByIdempotencyKey(normalizedKey);
        if (existing != null) {
            return existingRequestMatches(existing, request)
                    ? existing
                    : idempotencyConflict();
        }

        Product product = jdbcTemplate.query("""
                SELECT unit_price, currency FROM product_catalog
                WHERE sku = ? AND active = true
                """, statement -> statement.setString(1, request.sku()),
                resultSet -> resultSet.next()
                ? new Product(resultSet.getBigDecimal("unit_price"), resultSet.getString("currency"))
                : null);
        if (product == null) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Unknown or inactive SKU");
        }
        BigDecimal amount = product.unitPrice().multiply(BigDecimal.valueOf(request.quantity()));
        UUID orderId = UUID.randomUUID();
        int inserted = jdbcTemplate.update("""
                INSERT INTO orders
                    (id, idempotency_key, customer_email, sku, quantity, amount, currency, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING')
                ON CONFLICT (idempotency_key) DO NOTHING
                """, statement -> {
            statement.setObject(1, orderId);
            statement.setString(2, normalizedKey);
            statement.setString(3, request.customerEmail());
            statement.setString(4, request.sku());
            statement.setInt(5, request.quantity());
            statement.setBigDecimal(6, amount);
            statement.setString(7, product.currency());
        });
        if (inserted == 0) {
            existing = findByIdempotencyKey(normalizedKey);
            if (existing == null) {
                throw new IllegalStateException("Idempotent order disappeared after a conflicting insert");
            }
            if (!existingRequestMatches(existing, request)) {
                return idempotencyConflict();
            }
            return existing;
        }

        outboxWriter.append(KafkaTopics.ORDER_PLACED, orderId, new OrderPlaced(
                orderId, request.customerEmail(), request.sku(), request.quantity(), amount, product.currency()));
        return new OrderController.OrderView(orderId, "PENDING", request.customerEmail(),
                request.sku(), request.quantity(), amount, product.currency());
    }

    @Transactional(readOnly = true)
    public OrderController.OrderView get(UUID orderId) {
        OrderController.OrderView order = jdbcTemplate.query("""
                SELECT id, status, customer_email, sku, quantity, amount, currency
                FROM orders WHERE id = ?
                """, statement -> statement.setObject(1, orderId),
                resultSet -> resultSet.next() ? map(resultSet) : null);
        if (order == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
        }
        return order;
    }

    private OrderController.OrderView findByIdempotencyKey(String key) {
        return jdbcTemplate.query("""
                SELECT id, status, customer_email, sku, quantity, amount, currency
                FROM orders WHERE idempotency_key = ?
                """, statement -> statement.setString(1, key),
                resultSet -> resultSet.next() ? map(resultSet) : null);
    }

    private static boolean existingRequestMatches(
            OrderController.OrderView existing, OrderController.CreateOrderRequest request) {
        return existing.customerEmail().equals(request.customerEmail())
                && existing.sku().equals(request.sku())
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
