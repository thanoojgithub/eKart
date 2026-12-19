package com.ekart.payment;

import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Primary
@Profile("local")
public class DevelopmentPaymentGateway implements PaymentGateway {
    @Override
    public Authorization authorize(UUID orderId, BigDecimal amount, String currency) {
        return Authorization.approve();
    }
}
