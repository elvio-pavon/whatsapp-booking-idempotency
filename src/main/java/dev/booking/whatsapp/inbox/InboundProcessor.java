package dev.booking.whatsapp.inbox;

import dev.booking.whatsapp.config.WhatsAppProperties;
import org.springframework.stereotype.Component;

@Component
public class InboundProcessor {

    private final InboundTransactions transactions;
    private final WhatsAppProperties properties;

    public InboundProcessor(InboundTransactions transactions, WhatsAppProperties properties) {
        this.transactions = transactions;
        this.properties = properties;
    }

    /**
     * Claims one inbox row in its own transaction, then handles it in a second transaction.
     * A handler failure rolls the booking and the outbound insert back. A transient data-access
     * error is scheduled again until the attempt cap; anything else is dead-lettered.
     *
     * @return false when the inbox has nothing to claim
     */
    public boolean processNext() {
        return transactions.claim().map(message -> {
            try {
                transactions.apply(message);
            } catch (RuntimeException ex) {
                if (RetryPolicy.isTransient(ex) && message.attemptCount() < properties.worker().maxAttempts()) {
                    transactions.scheduleRetry(message, ex);
                } else {
                    transactions.fail(message, ex);
                }
            }
            return true;
        }).orElse(false);
    }
}
