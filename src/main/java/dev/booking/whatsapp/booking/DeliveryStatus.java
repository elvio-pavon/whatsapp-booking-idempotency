package dev.booking.whatsapp.booking;

import java.util.Locale;
import java.util.Optional;

/**
 * WhatsApp delivery progression. Rank is the order that matters: a later webhook
 * that carries an earlier status must not move the row backwards. {@code failed}
 * is terminal and outranks the success states, so a later sent/delivered/read
 * does not clear it. Timestamps are stored, and they are not the ordering key.
 */
public enum DeliveryStatus {
    SENT("sent", 1),
    DELIVERED("delivered", 2),
    READ("read", 3),
    FAILED("failed", 4);

    private final String token;
    private final int rank;

    DeliveryStatus(String token, int rank) {
        this.token = token;
        this.rank = rank;
    }

    public String token() {
        return token;
    }

    public int rank() {
        return rank;
    }

    public static Optional<DeliveryStatus> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "sent" -> Optional.of(SENT);
            case "delivered" -> Optional.of(DELIVERED);
            case "read" -> Optional.of(READ);
            case "failed" -> Optional.of(FAILED);
            default -> Optional.empty();
        };
    }
}
