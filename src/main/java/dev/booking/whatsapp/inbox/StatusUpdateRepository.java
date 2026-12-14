package dev.booking.whatsapp.inbox;

import dev.booking.whatsapp.db.Jsonb;
import dev.booking.whatsapp.webhook.ParsedStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class StatusUpdateRepository {

    private final JdbcClient jdbc;

    public StatusUpdateRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public boolean insertIfAbsent(ParsedStatus status, String rawPayload) {
        int inserted = jdbc.sql("""
                INSERT INTO status_updates (
                    id, wa_message_id, status, status_rank, provider_timestamp,
                    recipient_wa_id, raw_payload, processing_status
                ) VALUES (
                    :id, :waMessageId, :status, :statusRank, :providerTimestamp,
                    :recipientWaId, :rawPayload, 'RECEIVED'
                )
                ON CONFLICT (wa_message_id, status, provider_timestamp) DO NOTHING
                """)
                .param("id", UUID.randomUUID())
                .param("waMessageId", status.waMessageId())
                .param("status", status.status())
                .param("statusRank", status.statusRank())
                .param("providerTimestamp", status.providerTimestamp())
                .param("recipientWaId", status.recipientWaId(), Types.VARCHAR)
                .param("rawPayload", Jsonb.of(rawPayload))
                .update();
        return inserted == 1;
    }

    public Optional<ClaimedStatus> claimNext(UUID claimToken) {
        return jdbc.sql("""
                WITH next AS (
                    SELECT id
                    FROM status_updates
                    WHERE processing_status = 'RECEIVED'
                    ORDER BY received_at, id
                    FOR UPDATE SKIP LOCKED
                    LIMIT 1
                )
                UPDATE status_updates AS s
                SET processing_status = 'PROCESSING',
                    claim_token = :claimToken,
                    attempt_count = s.attempt_count + 1
                FROM next
                WHERE s.id = next.id
                RETURNING s.id, s.claim_token, s.wa_message_id, s.status, s.status_rank,
                          s.provider_timestamp, s.recipient_wa_id
                """)
                .param("claimToken", claimToken)
                .query(StatusUpdateRepository::mapClaim)
                .optional();
    }

    public int markProcessed(UUID id, UUID claimToken) {
        return jdbc.sql("""
                UPDATE status_updates
                SET processing_status = 'PROCESSED',
                    processed_at = now(),
                    claim_token = NULL
                WHERE id = :id AND claim_token = :claimToken
                """)
                .param("id", id)
                .param("claimToken", claimToken)
                .update();
    }

    public int markFailed(UUID id, UUID claimToken, String error) {
        return jdbc.sql("""
                UPDATE status_updates
                SET processing_status = 'FAILED',
                    processed_at = now(),
                    last_error = :error,
                    claim_token = NULL
                WHERE id = :id AND claim_token = :claimToken
                """)
                .param("id", id)
                .param("claimToken", claimToken)
                .param("error", error)
                .update();
    }

    private static ClaimedStatus mapClaim(ResultSet rs, int rowNum) throws SQLException {
        return new ClaimedStatus(
                rs.getObject("id", UUID.class),
                rs.getObject("claim_token", UUID.class),
                rs.getString("wa_message_id"),
                rs.getString("status"),
                rs.getInt("status_rank"),
                rs.getLong("provider_timestamp"),
                rs.getString("recipient_wa_id")
        );
    }
}
