package com.ekart.events;

import java.math.BigDecimal;
import java.util.UUID;

public record PaymentAuthorizationRequested(UUID orderId, BigDecimal amount, String currency) {
}
