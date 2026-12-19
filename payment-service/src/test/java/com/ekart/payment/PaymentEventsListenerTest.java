package com.ekart.payment;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ekart.platform.Inbox;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

@ExtendWith(MockitoExtension.class)
class PaymentEventsListenerTest {
    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private Inbox inbox;

    private PaymentEventsListener listener;

    @BeforeEach
    void setUp() {
        listener = new PaymentEventsListener(jdbcTemplate, inbox, new ObjectMapper());
    }

    @Test
    void durablyQueuesAuthorizationWithoutCallingGatewayInConsumerTransaction() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(inbox.claim(eventId, "payment-service")).thenReturn(true);

        listener.onAuthorizationRequested(authorizationRequested(eventId, orderId));

        verify(jdbcTemplate).update(
                contains("INSERT INTO payment_attempts"),
                eq(orderId),
                eq(new BigDecimal("25.00")),
                eq("USD"));
    }

    @Test
    void ignoresEventsAlreadyClaimedByInbox() throws Exception {
        UUID eventId = UUID.randomUUID();
        when(inbox.claim(eventId, "payment-service")).thenReturn(false);

        listener.onAuthorizationRequested(authorizationRequested(eventId, UUID.randomUUID()));

        verify(jdbcTemplate, never()).update(any(String.class), any(Object[].class));
    }

    private static String authorizationRequested(UUID eventId, UUID orderId) {
        return """
                {"eventId":"%s","eventType":"PaymentAuthorizationRequested","occurredAt":null,
                 "payload":{"orderId":"%s","amount":25.00,"currency":"USD"}}
                """.formatted(eventId, orderId);
    }
}
