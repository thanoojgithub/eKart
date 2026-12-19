package com.ekart.payment;

import java.math.BigDecimal;
import java.util.UUID;

public interface PaymentGateway {
    /**
     * Implementations must use {@code orderId} as the provider idempotency key.
     * Calls may be retried after a timeout because the provider outcome may be unknown.
     */
    Authorization authorize(UUID orderId, BigDecimal amount, String currency);

    record Authorization(boolean approved, String reason) {
        public static Authorization approve() {
            return new Authorization(true, null);
        }

        public static Authorization declined(String reason) {
            return new Authorization(false, reason);
        }
    }
}
