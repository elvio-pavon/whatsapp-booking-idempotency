package dev.booking.whatsapp.inbox;

import dev.booking.whatsapp.db.Jsonb;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class WebhookDeliveryRepository {

    private final JdbcClient jdbc;

    public WebhookDeliveryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(String rawBody) {
        jdbc.sql("""
                INSERT INTO webhook_deliveries (id, raw_body)
                VALUES (:id, :rawBody)
                """)
                .param("id", UUID.randomUUID())
                .param("rawBody", Jsonb.of(rawBody))
                .update();
    }
}
