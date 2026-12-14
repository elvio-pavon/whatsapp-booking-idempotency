package dev.booking.whatsapp.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.booking.whatsapp.booking.DeliveryStatus;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class WebhookParser {

    private static final Logger log = LoggerFactory.getLogger(WebhookParser.class);

    private final ObjectMapper objectMapper;

    public WebhookParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public ParsedWebhook parse(byte[] body) {
        if (body == null || body.length == 0) {
            throw new MalformedPayloadException("Webhook body is empty");
        }
        WebhookEnvelope envelope;
        try {
            envelope = objectMapper.readValue(body, WebhookEnvelope.class);
        } catch (IOException ex) {
            throw new MalformedPayloadException("Webhook body is not valid JSON");
        }
        if (envelope == null) {
            throw new MalformedPayloadException("Webhook body is empty");
        }

        List<ParsedMessage> messages = new ArrayList<>();
        List<ParsedStatus> statuses = new ArrayList<>();
        for (WebhookEnvelope.Entry entry : list(envelope.entry())) {
            if (entry == null) {
                continue;
            }
            for (WebhookEnvelope.Change change : list(entry.changes())) {
                if (change == null || change.value() == null) {
                    continue;
                }
                WebhookEnvelope.Value value = change.value();
                Map<String, String> names = profileNames(value.contacts());
                for (WebhookEnvelope.Incoming message : list(value.messages())) {
                    parseMessage(message, names).ifPresent(messages::add);
                }
                for (WebhookEnvelope.StatusNotification status : list(value.statuses())) {
                    parseStatus(status).ifPresent(statuses::add);
                }
            }
        }
        return new ParsedWebhook(messages, statuses);
    }

    private Optional<ParsedMessage> parseMessage(WebhookEnvelope.Incoming message, Map<String, String> names) {
        if (message == null || blank(message.id()) || blank(message.from())) {
            log.warn("Skipping inbound message with no id or sender");
            return Optional.empty();
        }
        String text = null;
        if (message.text() != null) {
            text = message.text().body();
        }
        String type = blank(message.type()) ? "unknown" : message.type();
        return Optional.of(new ParsedMessage(
                message.id().trim(),
                message.from().trim(),
                names.get(message.from().trim()),
                type,
                text,
                epochOrNull(message.timestamp())
        ));
    }

    private Optional<ParsedStatus> parseStatus(WebhookEnvelope.StatusNotification status) {
        if (status == null || blank(status.id())) {
            log.warn("Skipping status with no message id");
            return Optional.empty();
        }
        Optional<DeliveryStatus> parsed = DeliveryStatus.parse(status.status());
        if (parsed.isEmpty()) {
            log.info("Ignoring unsupported status value '{}'", status.status());
            return Optional.empty();
        }
        if (blank(status.timestamp())) {
            throw new MalformedPayloadException("Status timestamp is missing");
        }
        DeliveryStatus deliveryStatus = parsed.get();
        return Optional.of(new ParsedStatus(
                status.id().trim(),
                deliveryStatus.token(),
                deliveryStatus.rank(),
                epoch(status.timestamp()),
                blank(status.recipientId()) ? null : status.recipientId().trim()
        ));
    }

    private static Map<String, String> profileNames(List<WebhookEnvelope.Contact> contacts) {
        Map<String, String> names = new HashMap<>();
        for (WebhookEnvelope.Contact contact : list(contacts)) {
            if (contact == null || blank(contact.waId()) || contact.profile() == null || blank(contact.profile().name())) {
                continue;
            }
            names.put(contact.waId().trim(), contact.profile().name().trim());
        }
        return names;
    }

    private static Long epochOrNull(String timestamp) {
        if (blank(timestamp)) {
            return null;
        }
        return epoch(timestamp);
    }

    private static long epoch(String timestamp) {
        try {
            return Long.parseLong(timestamp.trim());
        } catch (NumberFormatException ex) {
            throw new MalformedPayloadException("Timestamp is not a unix second");
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static <T> List<T> list(List<T> value) {
        return value == null ? List.of() : value;
    }
}
