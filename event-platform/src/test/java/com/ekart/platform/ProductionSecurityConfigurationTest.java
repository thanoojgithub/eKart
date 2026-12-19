package com.ekart.platform;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ProductionSecurityConfigurationTest {
    @Test
    void rejectsProductionConfigurationWithoutIssuer() {
        assertThrows(IllegalStateException.class, () -> new ProductionSecurityConfiguration(
                "", "ekart-api", "jdbc:postgresql://db/ekart?sslmode=verify-full", "SASL_SSL"));
    }

    @Test
    void rejectsUnverifiedDatabaseTls() {
        assertThrows(IllegalStateException.class, () -> new ProductionSecurityConfiguration(
                "https://identity.example.com/issuer", "ekart-api",
                "jdbc:postgresql://db/ekart?sslmode=require", "SASL_SSL"));
    }

    @Test
    void rejectsPlaintextKafkaOutsideLocalProfile() {
        assertThrows(IllegalStateException.class, () -> new ProductionSecurityConfiguration(
                "https://identity.example.com/issuer", "ekart-api",
                "jdbc:postgresql://db/ekart?sslmode=verify-full", "PLAINTEXT"));
    }
}
