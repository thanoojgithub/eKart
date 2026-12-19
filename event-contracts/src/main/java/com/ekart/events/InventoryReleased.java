package com.ekart.events;

import java.util.UUID;

public record InventoryReleased(UUID orderId, String sku, int quantity) {
}
