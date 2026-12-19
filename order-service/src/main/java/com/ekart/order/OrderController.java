package com.ekart.order;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/orders")
@Validated
public class OrderController {
    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    public ResponseEntity<OrderView> create(
            @RequestHeader("Idempotency-Key") @NotBlank @Size(min = 8, max = 128) String idempotencyKey,
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CreateOrderRequest request) {
        String customerId;
        String customerEmail;
        if (jwt == null) {
            customerEmail = request.customerEmail();
            if (customerEmail == null || customerEmail.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "customerEmail is required in the local profile");
            }
            customerEmail = customerEmail.trim();
            customerId = "local:" + customerEmail.toLowerCase(Locale.ROOT);
        } else {
            customerId = jwt.getSubject();
            customerEmail = jwt.getClaimAsString("email");
            if (customerId == null || customerId.isBlank()
                    || customerEmail == null || customerEmail.trim().isBlank()
                    || customerEmail.length() > 254
                    || !Boolean.TRUE.equals(jwt.getClaim("email_verified"))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A verified email claim is required");
            }
            customerEmail = customerEmail.trim();
        }
        OrderView order = orderService.create(idempotencyKey, customerId, customerEmail, request);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(order);
    }

    @GetMapping("/{orderId}")
    public OrderView get(@PathVariable UUID orderId, @AuthenticationPrincipal Jwt jwt) {
        String customerId = jwt == null ? null : jwt.getSubject();
        return orderService.get(orderId, customerId);
    }

    public record CreateOrderRequest(
            @Email @Size(max = 254) String customerEmail,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{1,64}") String sku,
            @Min(1) @jakarta.validation.constraints.Max(10000) int quantity) {
    }

    public record OrderView(
            UUID orderId,
            String status,
            String customerEmail,
            String sku,
            int quantity,
            BigDecimal amount,
            String currency) {
    }
}
