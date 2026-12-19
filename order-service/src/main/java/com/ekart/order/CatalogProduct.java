package com.ekart.order;

import java.math.BigDecimal;

public record CatalogProduct(String sku, BigDecimal unitPrice, String currency) {
}