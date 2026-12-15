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
                noNul(message.id().trim()),
                noNul(message.from().trim()),
                noNul(names.get(message.from().trim())),
                type,
                noNul(text),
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
        Long epoch = epochOrNull(status.timestamp());
        if (epoch == null) {
            log.warn("Skipping status with a missing or invalid timestamp waMessageId={}", status.id());
            return Optional.empty();
        }
        DeliveryStatus deliveryStatus = parsed.get();
        return Optional.of(new ParsedStatus(
                noNul(status.id().trim()),
                deliveryStatus.token(),
                deliveryStatus.rank(),
                epoch,
                blank(status.recipientId()) ? null : noNul(status.recipientId().trim())
        ));
    }

    private static Map<String, String> profileNames(List<WebhookEnvelope.Contact> contacts) {
        Map<String, String> names = new HashMap<>();
        for (WebhookEnvelope.Contact contact : list(contacts)) {
            if (contact == null || blank(contact.waId()) || contact.profile() == null || blank(contact.profile().name())) {
                continue;
            }
            names.put(noNul(contact.waId().trim()), noNul(contact.profile().name().trim()));
        }
        return names;
    }

    private static Long epochOrNull(String timestamp) {
        if (blank(timestamp)) {
            return null;
        }
        try {
            return Long.parseLong(timestamp.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** Postgres text columns reject U+0000. The raw bytea column keeps the original bytes. */
    private static String noNul(String value) {
        if (value == null || value.indexOf('\0') < 0) {
            return value;
        }
        return value.replace("\u0000", "");
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static <T> List<T> list(List<T> value) {
        return value == null ? List.of() : value;
    }
}
