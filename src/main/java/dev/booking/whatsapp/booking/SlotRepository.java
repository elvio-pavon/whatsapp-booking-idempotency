package dev.booking.whatsapp.booking;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SlotRepository {

    private final JdbcClient jdbc;

    public SlotRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Slot> findByCode(String code) {
        return jdbc.sql("""
                SELECT id, code
                FROM slots
                WHERE code = :code
                """)
                .param("code", code.toUpperCase(Locale.ROOT))
                .query((rs, rowNum) -> new Slot(rs.getObject("id", UUID.class), rs.getString("code")))
                .optional();
    }

    public List<String> availableCodes() {
        return jdbc.sql("""
                SELECT s.code
                FROM slots s
                WHERE NOT EXISTS (
                    SELECT 1 FROM bookings b WHERE b.slot_id = s.id
                )
                ORDER BY s.starts_at, s.code
                """)
                .query(String.class)
                .list();
    }

    public record Slot(UUID id, String code) {
    }
}
