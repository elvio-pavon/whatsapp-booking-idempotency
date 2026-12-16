package dev.booking.whatsapp.webhook;

import dev.booking.whatsapp.config.WhatsAppProperties;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

@Component
public class SignatureVerifier {

    private static final String PREFIX = "sha256=";
    private static final String HMAC_SHA256 = "HmacSHA256";

    private final byte[] secret;

    public SignatureVerifier(WhatsAppProperties properties) {
        this.secret = properties.appSecret().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * WhatsApp sends {@code X-Hub-Signature-256: sha256=<hex>} over the raw request bytes.
     * The app secret is the HMAC key as a UTF-8 string.
     */
    public boolean isValid(String header, byte[] body) {
        if (header == null || body == null) {
            return false;
        }
        String value = header.trim();
        if (value.length() <= PREFIX.length() || !value.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            return false;
        }
        byte[] provided;
        try {
            provided = HexFormat.of().parseHex(value.substring(PREFIX.length()).trim());
        } catch (IllegalArgumentException ex) {
            return false;
        }
        byte[] expected = hmac(body);
        return MessageDigest.isEqual(expected, provided);
    }

    private byte[] hmac(byte[] body) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(secret, HMAC_SHA256));
            return mac.doFinal(body);
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("HmacSHA256 is not available", ex);
        }
    }
}
