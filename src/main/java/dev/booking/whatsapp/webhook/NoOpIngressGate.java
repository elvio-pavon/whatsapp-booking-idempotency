package dev.booking.whatsapp.webhook;

import org.springframework.stereotype.Component;

@Component
public class NoOpIngressGate implements IngressGate {

    @Override
    public void beforePersist() {
    }
}
