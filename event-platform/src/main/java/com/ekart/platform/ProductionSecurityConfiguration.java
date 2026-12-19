package com.ekart.platform;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@Profile("!local")
public class ProductionSecurityConfiguration {
    private final String issuerUri;
    private final String audience;

    public ProductionSecurityConfiguration(
            @Value("${EKART_SECURITY_ISSUER_URI:}") String issuerUri,
            @Value("${EKART_SECURITY_AUDIENCE:}") String audience,
            @Value("${EKART_DB_URL:}") String databaseUrl,
            @Value("${KAFKA_SECURITY_PROTOCOL:PLAINTEXT}") String kafkaSecurityProtocol) {
        if (issuerUri.isBlank() || audience.isBlank()) {
            throw new IllegalStateException(
                    "EKART_SECURITY_ISSUER_URI and EKART_SECURITY_AUDIENCE are required outside the local profile");
        }
        if (!databaseUrl.contains("sslmode=verify-full")) {
            throw new IllegalStateException("Production EKART_DB_URL must use sslmode=verify-full");
        }
        if ("PLAINTEXT".equalsIgnoreCase(kafkaSecurityProtocol)
                || "SASL_PLAINTEXT".equalsIgnoreCase(kafkaSecurityProtocol)) {
            throw new IllegalStateException("Production Kafka connections must use TLS");
        }
        this.issuerUri = issuerUri;
        this.audience = audience;
    }

    @Bean
    JwtDecoder jwtDecoder() {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withIssuerLocation(issuerUri).build();
        OAuth2TokenValidator<Jwt> audienceValidator = token -> token.getAudience().contains(audience)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(
                        new OAuth2Error("invalid_token", "Required audience is missing", null));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuerUri), audienceValidator));
        return decoder;
    }

    @Bean
    SecurityFilterChain productionSecurityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers("/actuator/health/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/catalog").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/orders").hasAuthority("SCOPE_orders:write")
                        .requestMatchers(HttpMethod.GET, "/api/v1/orders/**").hasAuthority("SCOPE_orders:read")
                        .requestMatchers(HttpMethod.GET, "/api/v1/inventory/**").hasAuthority("SCOPE_inventory:read")
                        .requestMatchers("/actuator/**").hasAuthority("SCOPE_metrics:read")
                        .anyRequest().authenticated())
                .oauth2ResourceServer(resourceServer -> resourceServer.jwt(Customizer.withDefaults()))
                .build();
    }
}