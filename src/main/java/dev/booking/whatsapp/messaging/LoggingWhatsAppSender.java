package dev.booking.whatsapp.messaging;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class LoggingWhatsAppSender implements WhatsAppSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingWhatsAppSender.class);

    private final OutboundMessageRepository outboundMessages;

    public LoggingWhatsAppSender(OutboundMessageRepository outboundMessages) {
        this.outboundMessages = outboundMessages;
    }

    @Override
    public String sendText(String toWaId, String body) {
        String waMessageId = "wamid.local." + UUID.randomUUID();
        outboundMessages.insertSent(waMessageId, toWaId, body);
        log.info("WhatsApp stub send wamid={} to={} body={}", waMessageId, toWaId, body);
        return waMessageId;
    }
}
