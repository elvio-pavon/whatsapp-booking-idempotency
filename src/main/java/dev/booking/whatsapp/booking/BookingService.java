package dev.booking.whatsapp.booking;

import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class BookingService {

    private static final Logger log = LoggerFactory.getLogger(BookingService.class);
    private static final Pattern CONFIRM = Pattern.compile("(?i)^confirm\\s+([A-Za-z0-9_-]+)\\s*$");

    private final CustomerRepository customers;
    private final SlotRepository slots;
    private final BookingRepository bookings;

    public BookingService(CustomerRepository customers, SlotRepository slots, BookingRepository bookings) {
        this.customers = customers;
        this.slots = slots;
        this.bookings = bookings;
    }

    public String handle(IncomingText message) {
        String text = message.textBody() == null ? "" : message.textBody().trim();
        if (text.equalsIgnoreCase("slots")) {
            return Replies.openings(slots.availableCodes());
        }
        Matcher matcher = CONFIRM.matcher(text);
        if (matcher.matches()) {
            return confirm(message, matcher.group(1).toUpperCase(Locale.ROOT));
        }
        return Replies.HELP;
    }

    private String confirm(IncomingText message, String code) {
        Optional<SlotRepository.Slot> slot = slots.findByCode(code);
        if (slot.isEmpty()) {
            log.info("Unknown slot code={} waMessageId={}", code, message.waMessageId());
            return Replies.unknown(code);
        }
        UUID customerId = customers.upsert(message.fromWaId(), message.profileName());
        Optional<UUID> created = bookings.tryInsert(customerId, slot.get().id(), message.waMessageId());
        if (created.isPresent()) {
            log.info("Booked slot={} waMessageId={}", slot.get().code(), message.waMessageId());
            return Replies.booked(slot.get().code());
        }
        BookingRepository.Booking existing = bookings.findBySlotId(slot.get().id())
                .orElseThrow(() -> new IllegalStateException("Booking conflict left no row for slot " + code));
        if (existing.customerId().equals(customerId)) {
            log.info("Confirm already held slot={} waMessageId={}", slot.get().code(), message.waMessageId());
            return Replies.already(slot.get().code());
        }
        log.info("Slot taken code={} waMessageId={}", slot.get().code(), message.waMessageId());
        return Replies.taken(slot.get().code());
    }
}
