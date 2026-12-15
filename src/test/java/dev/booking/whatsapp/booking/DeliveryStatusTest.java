package dev.booking.whatsapp.booking;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DeliveryStatusTest {

    @Test
    void ranksMoveFromSentToRead() {
        assertThat(DeliveryStatus.SENT.rank()).isLessThan(DeliveryStatus.DELIVERED.rank());
        assertThat(DeliveryStatus.DELIVERED.rank()).isLessThan(DeliveryStatus.READ.rank());
        assertThat(DeliveryStatus.READ.rank()).isLessThan(DeliveryStatus.FAILED.rank());
    }

    @Test
    void parsesWebhookTokensAndIgnoresOtherValues() {
        assertThat(DeliveryStatus.parse("READ")).contains(DeliveryStatus.READ);
        assertThat(DeliveryStatus.parse(" delivered ")).contains(DeliveryStatus.DELIVERED);
        assertThat(DeliveryStatus.parse("failed")).contains(DeliveryStatus.FAILED);
        assertThat(DeliveryStatus.parse("deleted")).isEmpty();
        assertThat(DeliveryStatus.parse(null)).isEmpty();
    }
}
