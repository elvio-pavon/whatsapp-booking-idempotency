package dev.booking.whatsapp.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "whatsapp")
public record WhatsAppProperties(String verifyToken, String appSecret, Worker worker) {

    public WhatsAppProperties {
        if (verifyToken == null || verifyToken.isBlank()) {
            throw new IllegalArgumentException("whatsapp.verify-token must be set");
        }
        if (appSecret == null || appSecret.isBlank()) {
            throw new IllegalArgumentException("whatsapp.app-secret must be set");
        }
        if (worker == null) {
            throw new IllegalArgumentException("whatsapp.worker must be set");
        }
    }

    @Override
    public String toString() {
        return "WhatsAppProperties[verifyToken=****, appSecret=****, worker=" + worker + "]";
    }

    public record Worker(int pollDelayMs, int batchSize, int leaseSeconds, int maxAttempts, int retryBackoffMs) {

        public Worker {
            if (pollDelayMs < 0) {
                throw new IllegalArgumentException("whatsapp.worker.poll-delay-ms must be >= 0");
            }
            if (batchSize < 1) {
                throw new IllegalArgumentException("whatsapp.worker.batch-size must be >= 1");
            }
            if (leaseSeconds < 1) {
                throw new IllegalArgumentException("whatsapp.worker.lease-seconds must be >= 1");
            }
            if (maxAttempts < 1) {
                throw new IllegalArgumentException("whatsapp.worker.max-attempts must be >= 1");
            }
            if (retryBackoffMs < 0) {
                throw new IllegalArgumentException("whatsapp.worker.retry-backoff-ms must be >= 0");
            }
        }
    }
}
