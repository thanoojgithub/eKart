package com.ekart.notification;

import java.util.UUID;

public interface NotificationSender {
    /**
     * Implementations must use {@code eventId} as the stable provider idempotency key.
     */
    DeliveryResult send(UUID eventId, UUID orderId, String recipient, String template);

    record DeliveryResult(boolean simulated) {
        public static DeliveryResult sent() {
            return new DeliveryResult(false);
        }

        public static DeliveryResult simulatedDelivery() {
            return new DeliveryResult(true);
        }
    }
}