package dev.booking.whatsapp.webhook;

public record ParsedMessage(
        String waMessageId,
        String fromWaId,
        String profileName,
        String messageType,
        String textBody,
        Long providerTimestamp
) {
}
