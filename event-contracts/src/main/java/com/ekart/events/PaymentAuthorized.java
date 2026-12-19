package com.ekart.events;

import java.math.BigDecimal;
import java.util.UUID;

public record PaymentAuthorized(UUID orderId, BigDecimal amount, String currency) {
}
