package dev.booking.whatsapp.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import dev.booking.whatsapp.HmacSignatures;
import dev.booking.whatsapp.config.WhatsAppProperties;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class SignatureVerifierTest {

    private static final String SECRET = "test-app-secret";
    private static final byte[] BODY = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
    private static final String KNOWN_HEX = "e4bd7a7c9a107186893babbae3cb3f2ac51b81ad652aafd1a17108c64ec15199";

    @Test
    void acceptsTheKnownVector() {
        assertThat(verifier().isValid("sha256=" + KNOWN_HEX, BODY)).isTrue();
    }

    @Test
    void acceptsUppercasePrefixAndHex() {
        assertThat(verifier().isValid("SHA256=" + KNOWN_HEX.toUpperCase(), BODY)).isTrue();
    }

    @Test
    void rejectsATamperedBody() {
        byte[] tampered = "{\"ok\":false}".getBytes(StandardCharsets.UTF_8);
        assertThat(verifier().isValid("sha256=" + KNOWN_HEX, tampered)).isFalse();
    }

    @Test
    void rejectsADifferentSecret() {
        SignatureVerifier other = verifierWith("other-secret");
        assertThat(other.isValid(HmacSignatures.sign(SECRET, BODY), BODY)).isFalse();
    }

    @Test
    void rejectsMissingOrMalformedHeaders() {
        SignatureVerifier verifier = verifier();
        assertThat(verifier.isValid(null, BODY)).isFalse();
        assertThat(verifier.isValid("", BODY)).isFalse();
        assertThat(verifier.isValid("sha1=" + KNOWN_HEX, BODY)).isFalse();
        assertThat(verifier.isValid("sha256=abc", BODY)).isFalse();
        assertThat(verifier.isValid("sha256=", BODY)).isFalse();
    }

    private static SignatureVerifier verifier() {
        return verifierWith(SECRET);
    }

    private static SignatureVerifier verifierWith(String secret) {
        return new SignatureVerifier(new WhatsAppProperties(
                "token",
                secret,
                new WhatsAppProperties.Worker(200, 10, 30, 5, 500)
        ));
    }
}
