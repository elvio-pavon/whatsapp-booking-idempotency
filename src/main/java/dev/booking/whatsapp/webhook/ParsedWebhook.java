package dev.booking.whatsapp.webhook;

import java.util.List;

public record ParsedWebhook(List<ParsedMessage> messages, List<ParsedStatus> statuses) {

    public ParsedWebhook {
        messages = List.copyOf(messages);
        statuses = List.copyOf(statuses);
    }
}
