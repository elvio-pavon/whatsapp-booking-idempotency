package dev.booking.whatsapp.inbox;

/**
 * Runs on the worker thread immediately before an inbound message is handled.
 * The production bean returns immediately. Tests replace it when they need the
 * handler to stay busy after the HTTP ack has already been sent.
 */
@FunctionalInterface
public interface MessageHandlingHook {

    void beforeHandle(String waMessageId);
}
