package com.ekart.events;

import java.math.BigDecimal;
import java.util.UUID;

public record OrderPlaced(
        UUID orderId,
        String customerEmail,
        String sku,
        int quantity,
        BigDecimal amount,
        String currency) {
}
