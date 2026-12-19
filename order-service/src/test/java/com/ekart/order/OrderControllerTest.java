package com.ekart.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

class OrderControllerTest {
    @Test
    void usesVerifiedTokenIdentityInsteadOfClientEmail() {
        OrderService service = mock(OrderService.class);
        OrderController controller = new OrderController(service);
        UUID orderId = UUID.randomUUID();
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .subject("customer-123")
                .claim("email", "verified@example.com")
                .claim("email_verified", true)
                .build();
        OrderController.OrderView view = new OrderController.OrderView(
                orderId, "PENDING", "verified@example.com", "SKU-001", 1,
                new java.math.BigDecimal("12.50"), "USD");
        when(service.create(
                eq("request-key-0001"),
                eq("customer-123"),
                eq("verified@example.com"),
                org.mockito.ArgumentMatchers.any(OrderController.CreateOrderRequest.class)))
                .thenReturn(view);

        controller.create("request-key-0001", jwt,
                new OrderController.CreateOrderRequest("attacker@example.com", "SKU-001", 1));

        verify(service).create(
                eq("request-key-0001"),
                eq("customer-123"),
                eq("verified@example.com"),
                org.mockito.ArgumentMatchers.any(OrderController.CreateOrderRequest.class));
    }

    @Test
    void refusesTokenWithoutVerifiedEmail() {
        OrderController controller = new OrderController(mock(OrderService.class));
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "RS256")
                .subject("customer-123")
                .claim("email", "unverified@example.com")
                .claim("email_verified", false)
                .build();

        ResponseStatusException exception = assertThrows(ResponseStatusException.class,
                () -> controller.create("request-key-0001", jwt,
                        new OrderController.CreateOrderRequest(null, "SKU-001", 1)));

        assertEquals(HttpStatus.FORBIDDEN, exception.getStatusCode());
    }
}
