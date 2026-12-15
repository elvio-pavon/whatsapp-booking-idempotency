package dev.booking.whatsapp.retention;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.retention")
public record RetentionProperties(int rawPayloadDays) {

    public RetentionProperties {
        if (rawPayloadDays < 1) {
            throw new IllegalArgumentException("app.retention.raw-payload-days must be >= 1");
        }
    }
}
