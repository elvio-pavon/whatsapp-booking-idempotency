package dev.booking.whatsapp.inbox;

import dev.booking.whatsapp.webhook.ParsedStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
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

    public boolean insertIfAbsent(ParsedStatus status, byte[] rawPayload) {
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
                .param("rawPayload", rawPayload)
                .update();
        return inserted == 1;
    }

    public Optional<ClaimedStatus> claimNext(UUID claimToken, int maxAttempts, int leaseSeconds) {
        return jdbc.sql("""
                WITH next AS (
                    SELECT id
                    FROM status_updates
                    WHERE attempt_count < :maxAttempts
                      AND (
                        (processing_status = 'RECEIVED' AND available_at <= now())
                        OR (
                          processing_status = 'PROCESSING'
                          AND locked_at < now() - make_interval(secs => :leaseSeconds)
                        )
                      )
                    ORDER BY received_at, id
                    FOR UPDATE SKIP LOCKED
                    LIMIT 1
                )
                UPDATE status_updates AS s
                SET processing_status = 'PROCESSING',
                    claim_token = :claimToken,
                    attempt_count = s.attempt_count + 1,
                    locked_at = now()
                FROM next
                WHERE s.id = next.id
                RETURNING s.id, s.claim_token, s.wa_message_id, s.status, s.status_rank,
                          s.provider_timestamp, s.recipient_wa_id, s.attempt_count
                """)
                .param("claimToken", claimToken)
                .param("maxAttempts", maxAttempts)
                .param("leaseSeconds", leaseSeconds)
                .query(StatusUpdateRepository::mapClaim)
                .optional();
    }

    public int deadLetterExhausted(int maxAttempts, int leaseSeconds) {
        return jdbc.sql("""
                UPDATE status_updates
                SET processing_status = 'FAILED',
                    processed_at = now(),
                    claim_token = NULL,
                    last_error = COALESCE(last_error, 'attempt limit reached')
                WHERE attempt_count >= :maxAttempts
                  AND (
                    (processing_status = 'RECEIVED' AND available_at <= now())
                    OR (
                      processing_status = 'PROCESSING'
                      AND locked_at < now() - make_interval(secs => :leaseSeconds)
                    )
                  )
                """)
                .param("maxAttempts", maxAttempts)
                .param("leaseSeconds", leaseSeconds)
                .update();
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

    public int scheduleRetry(UUID id, UUID claimToken, long backoffMs, String error) {
        return jdbc.sql("""
                UPDATE status_updates
                SET processing_status = 'RECEIVED',
                    claim_token = NULL,
                    locked_at = NULL,
                    available_at = :availableAt,
                    last_error = :error
                WHERE id = :id AND claim_token = :claimToken
                """)
                .param("id", id)
                .param("claimToken", claimToken)
                .param("availableAt", Timestamp.from(Instant.now().plusMillis(backoffMs)))
                .param("error", error)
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
                rs.getString("recipient_wa_id"),
                rs.getInt("attempt_count")
        );
    }
}
