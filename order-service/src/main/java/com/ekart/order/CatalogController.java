package com.ekart.order;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/catalog")
public class CatalogController {
    private final JdbcTemplate jdbcTemplate;

    public CatalogController(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping
    public List<CatalogProduct> listActiveProducts() {
        return jdbcTemplate.query("""
                SELECT sku, unit_price, currency
                FROM product_catalog
                WHERE active = true
                ORDER BY sku
                """, (resultSet, rowNumber) -> new CatalogProduct(
                resultSet.getString("sku"),
                resultSet.getBigDecimal("unit_price"),
                resultSet.getString("currency")));
    }
}