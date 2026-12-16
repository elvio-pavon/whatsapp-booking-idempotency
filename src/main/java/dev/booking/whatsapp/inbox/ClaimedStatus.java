package dev.booking.whatsapp.inbox;

import java.util.UUID;

public record ClaimedStatus(
        UUID id,
        UUID claimToken,
        String waMessageId,
        String status,
        int statusRank,
        long providerTimestamp,
        String recipientWaId,
        int attemptCount
) {
}
