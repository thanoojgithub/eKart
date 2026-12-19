package com.ekart.events;

import java.util.UUID;

public record InventoryRejected(UUID orderId, String sku, String reason) {
}
