package dev.booking.whatsapp.inbox;

import dev.booking.whatsapp.config.WhatsAppProperties;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class InboxWorker {

    private static final Logger log = LoggerFactory.getLogger(InboxWorker.class);

    private final InboundProcessor inboundProcessor;
    private final StatusProcessor statusProcessor;
    private final InboundMessageRepository inboundMessages;
    private final StatusUpdateRepository statusUpdates;
    private final WhatsAppProperties properties;

    public InboxWorker(
            InboundProcessor inboundProcessor,
            StatusProcessor statusProcessor,
            InboundMessageRepository inboundMessages,
            StatusUpdateRepository statusUpdates,
            WhatsAppProperties properties
    ) {
        this.inboundProcessor = inboundProcessor;
        this.statusProcessor = statusProcessor;
        this.inboundMessages = inboundMessages;
        this.statusUpdates = statusUpdates;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${whatsapp.worker.poll-delay-ms}")
    public void poll() {
        WhatsAppProperties.Worker worker = properties.worker();
        inboundMessages.deadLetterExhausted(worker.maxAttempts(), worker.leaseSeconds());
        statusUpdates.deadLetterExhausted(worker.maxAttempts(), worker.leaseSeconds());
        int batch = worker.batchSize();
        int inbound = drain(batch, inboundProcessor::processNext);
        int statuses = drain(batch, statusProcessor::processNext);
        if (inbound > 0 || statuses > 0) {
            log.debug("Drained inbound={} statuses={}", inbound, statuses);
        }
    }

    private static int drain(int batch, BooleanSupplier step) {
        int count = 0;
        for (int i = 0; i < batch; i++) {
            if (!step.getAsBoolean()) {
                break;
            }
            count++;
        }
        return count;
    }
}
