package dev.booking.whatsapp.inbox;

import org.springframework.stereotype.Component;

@Component
public class InboundProcessor {

    private final InboundTransactions transactions;

    public InboundProcessor(InboundTransactions transactions) {
        this.transactions = transactions;
    }

    /**
     * Claims one inbox row in its own transaction, then handles it in a second transaction.
     * A handler failure rolls the booking and the outbound insert back, and a third transaction
     * marks the row FAILED so the poller does not spin on it.
     *
     * @return false when the inbox has nothing to claim
     */
    public boolean processNext() {
        return transactions.claim().map(message -> {
            try {
                transactions.apply(message);
            } catch (RuntimeException ex) {
                transactions.fail(message, ex);
            }
            return true;
        }).orElse(false);
    }
}
