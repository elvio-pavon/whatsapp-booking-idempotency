package dev.booking.whatsapp.inbox;

import dev.booking.whatsapp.db.Jsonb;
import dev.booking.whatsapp.webhook.ParsedMessage;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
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
    public boolean insertIfAbsent(ParsedMessage message, String rawPayload) {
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
                .param("rawPayload", Jsonb.of(rawPayload))
                .update();
        return inserted == 1;
    }

    public Optional<ClaimedInbound> claimNext(UUID claimToken) {
        return jdbc.sql("""
                WITH next AS (
                    SELECT id
                    FROM inbound_messages
                    WHERE status = 'RECEIVED'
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
                RETURNING m.id, m.claim_token, m.wa_message_id, m.from_wa_id, m.profile_name, m.text_body
                """)
                .param("claimToken", claimToken)
                .query(InboundMessageRepository::mapClaim)
                .optional();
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
                rs.getString("text_body")
        );
    }
}
