package com.ekart.events;

import java.util.UUID;

public record InventoryReleaseRequested(UUID orderId, String sku, int quantity) {
}
