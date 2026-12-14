package dev.booking.whatsapp.booking;

import java.sql.Types;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class CustomerRepository {

    private final JdbcClient jdbc;

    public CustomerRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public UUID upsert(String waId, String profileName) {
        return jdbc.sql("""
                INSERT INTO customers (id, wa_id, profile_name)
                VALUES (:id, :waId, :profileName)
                ON CONFLICT (wa_id) DO UPDATE
                SET profile_name = COALESCE(EXCLUDED.profile_name, customers.profile_name)
                RETURNING id
                """)
                .param("id", UUID.randomUUID())
                .param("waId", waId)
                .param("profileName", profileName, Types.VARCHAR)
                .query(UUID.class)
                .single();
    }
}
