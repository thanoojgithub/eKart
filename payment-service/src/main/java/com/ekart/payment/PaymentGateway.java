package com.ekart.payment;

import java.math.BigDecimal;
import java.util.UUID;

public interface PaymentGateway {
    /**
     * The order ID is the stable provider idempotency key. Implementations must
     * pass it to the provider so retried requests cannot create duplicate charges.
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
