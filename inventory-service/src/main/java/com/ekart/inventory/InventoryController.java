package com.ekart.inventory;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/inventory")
public class InventoryController {
    private final JdbcTemplate jdbcTemplate;

    public InventoryController(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @GetMapping("/{sku}")
    public StockView getStock(@PathVariable String sku) {
        StockView stock = jdbcTemplate.query("""
                SELECT sku, available FROM inventory_stock WHERE sku = ?
                """, resultSet -> resultSet.next()
                ? new StockView(resultSet.getString("sku"), resultSet.getInt("available")) : null, sku);
        if (stock == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "SKU not found");
        }
        return stock;
    }

    public record StockView(String sku, int available) {
    }
}
