package com.ekart.events;

import java.util.UUID;

public record PaymentDeclined(UUID orderId, String reason) {
}
