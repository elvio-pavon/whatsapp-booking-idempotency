package dev.booking.whatsapp.messaging;

import dev.booking.whatsapp.booking.DeliveryStatus;
import java.sql.Types;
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

    /**
     * Records a send. If a status webhook already created the row, fill in the body
     * and recipient and leave the status the webhook set.
     */
    public void insertSent(String waMessageId, String toWaId, String body) {
        DeliveryStatus sent = DeliveryStatus.SENT;
        jdbc.sql("""
                INSERT INTO outbound_messages (
                    id, wa_message_id, to_wa_id, body, status, status_rank, provider_timestamp
                ) VALUES (
                    :id, :waMessageId, :toWaId, :body, :status, :statusRank, :providerTimestamp
                )
                ON CONFLICT (wa_message_id) DO UPDATE
                SET to_wa_id = EXCLUDED.to_wa_id,
                    body = EXCLUDED.body
                WHERE outbound_messages.body IS NULL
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
     * and leaves the stored status, rank, timestamp, and body alone. {@code failed} has the
     * highest rank, so it is terminal.
     */
    public void applyIfNewer(String waMessageId, String toWaId, String status, int statusRank, long providerTimestamp) {
        String recipient = toWaId == null || toWaId.isBlank() ? null : toWaId;
        jdbc.sql("""
                INSERT INTO outbound_messages (
                    id, wa_message_id, to_wa_id, body, status, status_rank, provider_timestamp, updated_at
                ) VALUES (
                    :id, :waMessageId, :toWaId, NULL, :status, :statusRank, :providerTimestamp, now()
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
                .param("toWaId", recipient, Types.VARCHAR)
                .param("status", status)
                .param("statusRank", statusRank)
                .param("providerTimestamp", providerTimestamp)
                .update();
    }
}
