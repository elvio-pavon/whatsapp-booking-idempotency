package dev.booking.whatsapp.messaging;

import dev.booking.whatsapp.booking.DeliveryStatus;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OutboundMessageRepository {

    private final JdbcClient jdbc;

    public OutboundMessageRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insertSent(String waMessageId, String toWaId, String body) {
        DeliveryStatus sent = DeliveryStatus.SENT;
        jdbc.sql("""
                INSERT INTO outbound_messages (
                    id, wa_message_id, to_wa_id, body, status, status_rank, provider_timestamp
                ) VALUES (
                    :id, :waMessageId, :toWaId, :body, :status, :statusRank, :providerTimestamp
                )
                """)
                .param("id", UUID.randomUUID())
                .param("waMessageId", waMessageId)
                .param("toWaId", toWaId)
                .param("body", body)
                .param("status", sent.token())
                .param("statusRank", sent.rank())
                .param("providerTimestamp", Instant.now().getEpochSecond())
                .update();
    }

    /**
     * Creates the outbound row on the first status we see, then advances it only when the
     * incoming rank is strictly greater. An equal or older rank matches the WHERE clause
     * and leaves the stored status, rank, timestamp, and body alone.
     */
    public void applyIfNewer(String waMessageId, String toWaId, String status, int statusRank, long providerTimestamp) {
        jdbc.sql("""
                INSERT INTO outbound_messages (
                    id, wa_message_id, to_wa_id, body, status, status_rank, provider_timestamp, updated_at
                ) VALUES (
                    :id, :waMessageId, :toWaId, '', :status, :statusRank, :providerTimestamp, now()
                )
                ON CONFLICT (wa_message_id) DO UPDATE
                SET status = EXCLUDED.status,
                    status_rank = EXCLUDED.status_rank,
                    provider_timestamp = EXCLUDED.provider_timestamp,
                    updated_at = now()
                WHERE outbound_messages.status_rank < EXCLUDED.status_rank
                """)
                .param("id", UUID.randomUUID())
                .param("waMessageId", waMessageId)
                .param("toWaId", toWaId == null ? "" : toWaId)
                .param("status", status)
                .param("statusRank", statusRank)
                .param("providerTimestamp", providerTimestamp)
                .update();
    }
}
