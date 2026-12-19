package com.ekart.events;

import java.util.UUID;

public record OrderCompleted(UUID orderId, String customerEmail) {
}
