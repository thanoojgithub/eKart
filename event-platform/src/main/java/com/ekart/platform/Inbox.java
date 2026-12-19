package com.ekart.platform;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class Inbox {
    private final JdbcTemplate jdbcTemplate;

    public Inbox(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean claim(UUID eventId, String consumer) {
        return jdbcTemplate.update("""
                INSERT INTO inbox_events (event_id, consumer_name)
                VALUES (?, ?)
                ON CONFLICT (event_id, consumer_name) DO NOTHING
                """, eventId, consumer) == 1;
    }
}
