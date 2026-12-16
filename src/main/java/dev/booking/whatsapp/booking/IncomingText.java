package dev.booking.whatsapp.booking;

public record IncomingText(String waMessageId, String fromWaId, String profileName, String textBody) {
}
