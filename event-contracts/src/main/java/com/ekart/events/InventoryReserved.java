package com.ekart.events;

import java.util.UUID;

public record InventoryReserved(UUID orderId, String sku, int quantity) {
}
