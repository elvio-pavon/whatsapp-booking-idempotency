package dev.booking.whatsapp.inbox;

import org.springframework.stereotype.Component;

@Component
public class StatusProcessor {

    private final StatusTransactions transactions;

    public StatusProcessor(StatusTransactions transactions) {
        this.transactions = transactions;
    }

    public boolean processNext() {
        return transactions.claim().map(status -> {
            try {
                transactions.apply(status);
            } catch (RuntimeException ex) {
                transactions.fail(status, ex);
            }
            return true;
        }).orElse(false);
    }
}
