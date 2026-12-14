package dev.booking.whatsapp.inbox;

import org.springframework.stereotype.Component;

@Component
public class NoOpMessageHandlingHook implements MessageHandlingHook {

    @Override
    public void beforeHandle(String waMessageId) {
    }
}
