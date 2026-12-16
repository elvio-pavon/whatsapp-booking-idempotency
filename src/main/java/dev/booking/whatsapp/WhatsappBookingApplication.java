package dev.booking.whatsapp;

import dev.booking.whatsapp.config.WhatsAppProperties;
import dev.booking.whatsapp.retention.RetentionProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties({WhatsAppProperties.class, RetentionProperties.class})
public class WhatsappBookingApplication {

    public static void main(String[] args) {
        SpringApplication.run(WhatsappBookingApplication.class, args);
    }
}
