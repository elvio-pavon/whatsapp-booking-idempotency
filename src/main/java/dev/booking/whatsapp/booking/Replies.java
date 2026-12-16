package dev.booking.whatsapp.booking;

import java.util.List;

public final class Replies {

    public static final String HELP = "Send 'slots' to list openings, or 'confirm CODE' to book one.";

    private Replies() {
    }

    public static String booked(String code) {
        return "Booked " + code + ". You're on the calendar.";
    }

    public static String already(String code) {
        return "You already have " + code + ". No second booking was created.";
    }

    public static String taken(String code) {
        return code + " is already booked. Send 'slots' for what is still open.";
    }

    public static String unknown(String code) {
        return "Unknown slot " + code + ". Send 'slots' to see openings.";
    }

    public static String openings(List<String> codes) {
        if (codes.isEmpty()) {
            return "No openings right now.";
        }
        return "Openings: " + String.join(", ", codes);
    }
}
