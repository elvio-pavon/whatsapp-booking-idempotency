package dev.booking.whatsapp.inbox;

import dev.booking.whatsapp.config.WhatsAppProperties;
import dev.booking.whatsapp.messaging.OutboundMessageRepository;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class StatusTransactions {

    private static final Logger log = LoggerFactory.getLogger(StatusTransactions.class);

    private final StatusUpdateRepository statusUpdates;
    private final OutboundMessageRepository outboundMessages;
    private final WhatsAppProperties properties;

    public StatusTransactions(
            StatusUpdateRepository statusUpdates,
            OutboundMessageRepository outboundMessages,
            WhatsAppProperties properties
    ) {
        this.statusUpdates = statusUpdates;
        this.outboundMessages = outboundMessages;
        this.properties = properties;
    }

    @Transactional
    public Optional<ClaimedStatus> claim() {
        WhatsAppProperties.Worker worker = properties.worker();
        return statusUpdates.claimNext(UUID.randomUUID(), worker.maxAttempts(), worker.leaseSeconds());
    }

    @Transactional
    public void apply(ClaimedStatus status) {
        outboundMessages.applyIfNewer(
                status.waMessageId(),
                status.recipientWaId(),
                status.status(),
                status.statusRank(),
                status.providerTimestamp()
        );
        int updated = statusUpdates.markProcessed(status.id(), status.claimToken());
        if (updated != 1) {
            throw new IllegalStateException("Status claim was lost for " + status.waMessageId());
        }
    }

    @Transactional
    public void scheduleRetry(ClaimedStatus status, RuntimeException error) {
        long backoffMs = RetryPolicy.backoffMs(status.attemptCount(), properties.worker().retryBackoffMs());
        log.warn(
                "Retrying status waMessageId={} status={} attempt={} backoffMs={}",
                status.waMessageId(),
                status.status(),
                status.attemptCount(),
                backoffMs
        );
        int updated = statusUpdates.scheduleRetry(
                status.id(),
                status.claimToken(),
                backoffMs,
                FailureMessages.rootMessage(error)
        );
        if (updated != 1) {
            log.warn("Could not reschedule status waMessageId={}", status.waMessageId());
        }
    }

    @Transactional
    public void fail(ClaimedStatus status, RuntimeException error) {
        log.error("Status processing failed waMessageId={} status={}", status.waMessageId(), status.status(), error);
        int updated = statusUpdates.markFailed(status.id(), status.claimToken(), FailureMessages.rootMessage(error));
        if (updated != 1) {
            log.warn("Could not mark status failed waMessageId={}", status.waMessageId());
        }
    }
}
