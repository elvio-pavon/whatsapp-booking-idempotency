package dev.booking.whatsapp.messaging;

/**
 * Outbound WhatsApp Cloud API client. The only implementation in this demo logs
 * the send and records it locally. A production sender would publish from an outbox
 * after the booking transaction commits.
 */
public interface WhatsAppSender {

    /**
     * @return the provider message id for the outbound message
     */
    String sendText(String toWaId, String body);
}
