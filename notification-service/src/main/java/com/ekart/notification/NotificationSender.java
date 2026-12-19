package com.ekart.notification;

import java.util.UUID;

public interface NotificationSender {
    /**
     * The event ID is the stable provider idempotency key.
     */
    DeliveryResult send(
            UUID eventId,
            UUID orderId,
            String recipient,
            String template);

    record DeliveryResult(boolean simulated) {
        public static DeliveryResult delivered() {
            return new DeliveryResult(false);
        }

        public static DeliveryResult simulate() {
            return new DeliveryResult(true);
        }
    }
}
