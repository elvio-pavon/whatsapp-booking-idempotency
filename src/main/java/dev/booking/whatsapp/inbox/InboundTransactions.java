package dev.booking.whatsapp.inbox;

import dev.booking.whatsapp.booking.BookingService;
import dev.booking.whatsapp.booking.IncomingText;
import dev.booking.whatsapp.config.WhatsAppProperties;
import dev.booking.whatsapp.messaging.WhatsAppSender;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class InboundTransactions {

    private static final Logger log = LoggerFactory.getLogger(InboundTransactions.class);

    private final InboundMessageRepository inboundMessages;
    private final BookingService bookingService;
    private final WhatsAppSender sender;
    private final MessageHandlingHook hook;
    private final WhatsAppProperties properties;

    public InboundTransactions(
            InboundMessageRepository inboundMessages,
            BookingService bookingService,
            WhatsAppSender sender,
            MessageHandlingHook hook,
            WhatsAppProperties properties
    ) {
        this.inboundMessages = inboundMessages;
        this.bookingService = bookingService;
        this.sender = sender;
        this.hook = hook;
        this.properties = properties;
    }

    @Transactional
    public Optional<ClaimedInbound> claim() {
        WhatsAppProperties.Worker worker = properties.worker();
        return inboundMessages.claimNext(UUID.randomUUID(), worker.maxAttempts(), worker.leaseSeconds());
    }

    @Transactional
    public void apply(ClaimedInbound message) {
        hook.beforeHandle(message.waMessageId());
        String reply = bookingService.handle(new IncomingText(
                message.waMessageId(),
                message.fromWaId(),
                message.profileName(),
                message.textBody()
        ));
        sender.sendText(message.fromWaId(), reply);
        int updated = inboundMessages.markProcessed(message.id(), message.claimToken());
        if (updated != 1) {
            throw new IllegalStateException("Inbound claim was lost for " + message.waMessageId());
        }
    }

    @Transactional
    public void scheduleRetry(ClaimedInbound message, RuntimeException error) {
        long backoffMs = RetryPolicy.backoffMs(message.attemptCount(), properties.worker().retryBackoffMs());
        log.warn(
                "Retrying inbound waMessageId={} attempt={} backoffMs={}",
                message.waMessageId(),
                message.attemptCount(),
                backoffMs
        );
        int updated = inboundMessages.scheduleRetry(
                message.id(),
                message.claimToken(),
                backoffMs,
                FailureMessages.rootMessage(error)
        );
        if (updated != 1) {
            log.warn("Could not reschedule inbound waMessageId={}", message.waMessageId());
        }
    }

    @Transactional
    public void fail(ClaimedInbound message, RuntimeException error) {
        log.error("Inbound processing failed waMessageId={}", message.waMessageId(), error);
        int updated = inboundMessages.markFailed(message.id(), message.claimToken(), FailureMessages.rootMessage(error));
        if (updated != 1) {
            log.warn("Could not mark inbound failed waMessageId={}", message.waMessageId());
        }
    }
}
