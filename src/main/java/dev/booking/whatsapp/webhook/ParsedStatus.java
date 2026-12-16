package dev.booking.whatsapp.webhook;

public record ParsedStatus(
        String waMessageId,
        String status,
        int statusRank,
        long providerTimestamp,
        String recipientWaId
) {
}
