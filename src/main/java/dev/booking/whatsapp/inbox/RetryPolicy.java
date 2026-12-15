package dev.booking.whatsapp.inbox;

import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;

final class RetryPolicy {

    private static final long MAX_BACKOFF_MS = 30_000L;

    private RetryPolicy() {
    }

    static boolean isTransient(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof TransientDataAccessException || current instanceof DataAccessResourceFailureException) {
                return true;
            }
            Throwable cause = current.getCause();
            current = cause == current ? null : cause;
        }
        return false;
    }

    static long backoffMs(int attemptCount, int baseMs) {
        int shift = Math.min(Math.max(attemptCount - 1, 0), 8);
        long delay = (long) baseMs << shift;
        return Math.min(delay, MAX_BACKOFF_MS);
    }
}
