package dev.booking.whatsapp.inbox;

import dev.booking.whatsapp.webhook.ParsedMessage;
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
public class InboundMessageRepository {

    private final JdbcClient jdbc;

    public InboundMessageRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @return true when this call inserted the row. False means the unique index
     * already holds {@code wa_message_id}, including when a concurrent transaction inserted it.
     */
    public boolean insertIfAbsent(ParsedMessage message, byte[] rawPayload) {
        int inserted = jdbc.sql("""
                INSERT INTO inbound_messages (
                    id, wa_message_id, from_wa_id, profile_name, message_type, text_body,
                    provider_timestamp, raw_payload, status
                ) VALUES (
                    :id, :waMessageId, :fromWaId, :profileName, :messageType, :textBody,
                    :providerTimestamp, :rawPayload, 'RECEIVED'
                )
                ON CONFLICT (wa_message_id) DO NOTHING
                """)
                .param("id", UUID.randomUUID())
                .param("waMessageId", message.waMessageId())
                .param("fromWaId", message.fromWaId())
                .param("profileName", message.profileName(), Types.VARCHAR)
                .param("messageType", message.messageType(), Types.VARCHAR)
                .param("textBody", message.textBody(), Types.VARCHAR)
                .param("providerTimestamp", message.providerTimestamp(), Types.BIGINT)
                .param("rawPayload", rawPayload)
                .update();
        return inserted == 1;
    }

    /**
     * Claims a due RECEIVED row, or a PROCESSING row whose lease has expired.
     * Rows at the attempt cap are left for {@link #deadLetterExhausted}.
     */
    public Optional<ClaimedInbound> claimNext(UUID claimToken, int maxAttempts, int leaseSeconds) {
        return jdbc.sql("""
                WITH next AS (
                    SELECT id
                    FROM inbound_messages
                    WHERE attempt_count < :maxAttempts
                      AND (
                        (status = 'RECEIVED' AND available_at <= now())
                        OR (
                          status = 'PROCESSING'
                          AND locked_at < now() - make_interval(secs => :leaseSeconds)
                        )
                      )
                    ORDER BY received_at, id
                    FOR UPDATE SKIP LOCKED
                    LIMIT 1
                )
                UPDATE inbound_messages AS m
                SET status = 'PROCESSING',
                    claim_token = :claimToken,
                    attempt_count = m.attempt_count + 1,
                    locked_at = now()
                FROM next
                WHERE m.id = next.id
                RETURNING m.id, m.claim_token, m.wa_message_id, m.from_wa_id, m.profile_name,
                          m.text_body, m.attempt_count
                """)
                .param("claimToken", claimToken)
                .param("maxAttempts", maxAttempts)
                .param("leaseSeconds", leaseSeconds)
                .query(InboundMessageRepository::mapClaim)
                .optional();
    }

    public int deadLetterExhausted(int maxAttempts, int leaseSeconds) {
        return jdbc.sql("""
                UPDATE inbound_messages
                SET status = 'FAILED',
                    processed_at = now(),
                    claim_token = NULL,
                    last_error = COALESCE(last_error, 'attempt limit reached')
                WHERE attempt_count >= :maxAttempts
                  AND (
                    (status = 'RECEIVED' AND available_at <= now())
                    OR (
                      status = 'PROCESSING'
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
                UPDATE inbound_messages
                SET status = 'PROCESSED',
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
                UPDATE inbound_messages
                SET status = 'RECEIVED',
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
                UPDATE inbound_messages
                SET status = 'FAILED',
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

    private static ClaimedInbound mapClaim(ResultSet rs, int rowNum) throws SQLException {
        return new ClaimedInbound(
                rs.getObject("id", UUID.class),
                rs.getObject("claim_token", UUID.class),
                rs.getString("wa_message_id"),
                rs.getString("from_wa_id"),
                rs.getString("profile_name"),
                rs.getString("text_body"),
                rs.getInt("attempt_count")
        );
    }
}
