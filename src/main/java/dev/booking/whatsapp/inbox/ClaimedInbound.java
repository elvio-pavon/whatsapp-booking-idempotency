package dev.booking.whatsapp.inbox;

import java.util.UUID;

public record ClaimedInbound(
        UUID id,
        UUID claimToken,
        String waMessageId,
        String fromWaId,
        String profileName,
        String textBody,
        int attemptCount
) {
}
