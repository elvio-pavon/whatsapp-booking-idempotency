package dev.booking.whatsapp.webhook;

/**
 * Runs inside the accept transaction, before the inbox inserts.
 * The production bean returns immediately. Tests use it to hold several
 * deliveries open so their inserts actually overlap.
 */
@FunctionalInterface
public interface IngressGate {

    void beforePersist();
}
