package com.ekart.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

@ExtendWith(MockitoExtension.class)
class CatalogControllerTest {
    @Mock
    private JdbcTemplate jdbcTemplate;

    @Test
    void listsOnlyActiveProductsInSkuOrder() {
        List<CatalogProduct> products = List.of(
                new CatalogProduct("SKU-001", new BigDecimal("12.50"), "USD"),
                new CatalogProduct("SKU-002", new BigDecimal("9.99"), "USD"));
        when(jdbcTemplate.query(
                contains("WHERE active = true"),
                ArgumentMatchers.<RowMapper<CatalogProduct>>any()))
                .thenReturn(products);

        List<CatalogProduct> result = new CatalogController(jdbcTemplate).listActiveProducts();

        assertEquals(products, result);
        verify(jdbcTemplate).query(
                contains("ORDER BY sku"),
                ArgumentMatchers.<RowMapper<CatalogProduct>>any());
    }
}
