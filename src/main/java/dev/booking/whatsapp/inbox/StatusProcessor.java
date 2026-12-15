package dev.booking.whatsapp.inbox;

import dev.booking.whatsapp.config.WhatsAppProperties;
import org.springframework.stereotype.Component;

@Component
public class StatusProcessor {

    private final StatusTransactions transactions;
    private final WhatsAppProperties properties;

    public StatusProcessor(StatusTransactions transactions, WhatsAppProperties properties) {
        this.transactions = transactions;
        this.properties = properties;
    }

    public boolean processNext() {
        return transactions.claim().map(status -> {
            try {
                transactions.apply(status);
            } catch (RuntimeException ex) {
                if (RetryPolicy.isTransient(ex) && status.attemptCount() < properties.worker().maxAttempts()) {
                    transactions.scheduleRetry(status, ex);
                } else {
                    transactions.fail(status, ex);
                }
            }
            return true;
        }).orElse(false);
    }
}
