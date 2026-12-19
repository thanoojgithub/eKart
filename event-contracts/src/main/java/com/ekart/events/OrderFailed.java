package com.ekart.events;

import java.util.UUID;

public record OrderFailed(UUID orderId, String customerEmail, String reason) {
}
