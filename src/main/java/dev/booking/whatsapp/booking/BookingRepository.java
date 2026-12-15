package dev.booking.whatsapp.booking;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class BookingRepository {

    private final JdbcClient jdbc;

    public BookingRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts a booking or does nothing when {@code slot_id} is already taken.
     * There is no prior SELECT. Under READ COMMITTED a losing insert waits on the index,
     * then returns empty once the winner has committed. The caller reads that row to
     * tell "already yours" from "taken by someone else".
     */
    @Transactional
    public Optional<UUID> tryInsert(UUID customerId, UUID slotId, String sourceWaMessageId) {
        return jdbc.sql("""
                INSERT INTO bookings (id, customer_id, slot_id, source_wa_message_id)
                VALUES (:id, :customerId, :slotId, :sourceWaMessageId)
                ON CONFLICT (slot_id) DO NOTHING
                RETURNING id
                """)
                .param("id", UUID.randomUUID())
                .param("customerId", customerId)
                .param("slotId", slotId)
                .param("sourceWaMessageId", sourceWaMessageId)
                .query(UUID.class)
                .optional();
    }

    public Optional<Booking> findBySlotId(UUID slotId) {
        return jdbc.sql("""
                SELECT id, customer_id, slot_id, source_wa_message_id
                FROM bookings
                WHERE slot_id = :slotId
                """)
                .param("slotId", slotId)
                .query((rs, rowNum) -> new Booking(
                        rs.getObject("id", UUID.class),
                        rs.getObject("customer_id", UUID.class),
                        rs.getObject("slot_id", UUID.class),
                        rs.getString("source_wa_message_id")
                ))
                .optional();
    }

    public record Booking(UUID id, UUID customerId, UUID slotId, String sourceWaMessageId) {
    }
}
