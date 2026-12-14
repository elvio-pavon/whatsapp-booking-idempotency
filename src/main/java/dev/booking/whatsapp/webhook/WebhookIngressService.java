package dev.booking.whatsapp.webhook;

import dev.booking.whatsapp.inbox.InboundMessageRepository;
import dev.booking.whatsapp.inbox.StatusUpdateRepository;
import dev.booking.whatsapp.inbox.WebhookDeliveryRepository;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WebhookIngressService {

    private static final Logger log = LoggerFactory.getLogger(WebhookIngressService.class);

    private final WebhookDeliveryRepository deliveries;
    private final InboundMessageRepository inboundMessages;
    private final StatusUpdateRepository statusUpdates;

    public WebhookIngressService(
            WebhookDeliveryRepository deliveries,
            InboundMessageRepository inboundMessages,
            StatusUpdateRepository statusUpdates
    ) {
        this.deliveries = deliveries;
        this.inboundMessages = inboundMessages;
        this.statusUpdates = statusUpdates;
    }

    @Transactional
    public void accept(byte[] rawBody, ParsedWebhook parsed) {
        String raw = new String(rawBody, StandardCharsets.UTF_8);
        deliveries.insert(raw);
        for (ParsedMessage message : parsed.messages()) {
            if (inboundMessages.insertIfAbsent(message, raw)) {
                log.info("Enqueued waMessageId={}", message.waMessageId());
            } else {
                log.info("Duplicate waMessageId={} ignored", message.waMessageId());
            }
        }
        for (ParsedStatus status : parsed.statuses()) {
            if (statusUpdates.insertIfAbsent(status, raw)) {
                log.info("Enqueued status waMessageId={} status={}", status.waMessageId(), status.status());
            } else {
                log.info("Duplicate status waMessageId={} status={} ignored", status.waMessageId(), status.status());
            }
        }
    }
}
