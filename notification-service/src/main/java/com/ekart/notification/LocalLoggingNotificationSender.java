package com.ekart.notification;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("local")
public class LocalLoggingNotificationSender implements NotificationSender {
    private static final Logger LOGGER = LoggerFactory.getLogger(LocalLoggingNotificationSender.class);

    @Override
    public DeliveryResult send(UUID eventId, UUID orderId, String recipient, String template) {
        LOGGER.info("Simulated notification {} for order {} using template {}",
                eventId, orderId, template);
        return DeliveryResult.simulate();
    }
}
