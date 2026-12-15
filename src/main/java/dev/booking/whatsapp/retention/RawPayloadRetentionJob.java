package dev.booking.whatsapp.retention;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Drops raw webhook bytes after {@code app.retention.raw-payload-days}.
 * Deliveries are deleted. Processed inbox and status rows keep their ids and
 * state, and lose the payload. Rows that are not yet processed are left alone.
 */
@Component
public class RawPayloadRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(RawPayloadRetentionJob.class);

    private final JdbcClient jdbc;
    private final RetentionProperties properties;

    public RawPayloadRetentionJob(JdbcClient jdbc, RetentionProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    @Scheduled(cron = "${app.retention.cron:0 15 3 * * *}")
    public void scheduledPurge() {
        int removed = purge();
        if (removed > 0) {
            log.info("Raw payload retention removed or cleared {} row(s)", removed);
        }
    }

    public int purge() {
        Instant cutoff = Instant.now().minus(Duration.ofDays(properties.rawPayloadDays()));
        return purgeReceivedBefore(cutoff);
    }

    public int purgeReceivedBefore(Instant cutoff) {
        Timestamp ts = Timestamp.from(cutoff);
        int deliveries = jdbc.sql("""
                DELETE FROM webhook_deliveries
                WHERE received_at < :cutoff
                """)
                .param("cutoff", ts)
                .update();
        int inbound = jdbc.sql("""
                UPDATE inbound_messages
                SET raw_payload = NULL
                WHERE status = 'PROCESSED'
                  AND raw_payload IS NOT NULL
                  AND received_at < :cutoff
                """)
                .param("cutoff", ts)
                .update();
        int statuses = jdbc.sql("""
                UPDATE status_updates
                SET raw_payload = NULL
                WHERE processing_status = 'PROCESSED'
                  AND raw_payload IS NOT NULL
                  AND received_at < :cutoff
                """)
                .param("cutoff", ts)
                .update();
        return deliveries + inbound + statuses;
    }
}
