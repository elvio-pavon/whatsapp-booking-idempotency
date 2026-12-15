package dev.booking.whatsapp.webhook;

import dev.booking.whatsapp.config.WhatsAppProperties;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/webhook")
public class WebhookController {

    private static final Logger log = LoggerFactory.getLogger(WebhookController.class);
    private static final int MAX_BODY_BYTES = 1024 * 1024;

    private final SignatureVerifier signatureVerifier;
    private final WebhookParser parser;
    private final WebhookIngressService ingress;
    private final WhatsAppProperties properties;

    public WebhookController(
            SignatureVerifier signatureVerifier,
            WebhookParser parser,
            WebhookIngressService ingress,
            WhatsAppProperties properties
    ) {
        this.signatureVerifier = signatureVerifier;
        this.parser = parser;
        this.ingress = ingress;
        this.properties = properties;
    }

    @GetMapping
    public ResponseEntity<String> verify(
            @RequestParam(name = "hub.mode", required = false) String mode,
            @RequestParam(name = "hub.verify_token", required = false) String token,
            @RequestParam(name = "hub.challenge", required = false) String challenge
    ) {
        String echoed = numericChallenge(challenge);
        if (!"subscribe".equals(mode) || echoed == null || !tokenMatches(properties.verifyToken(), token)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "plain", StandardCharsets.UTF_8))
                .body(echoed);
    }

    @PostMapping
    public ResponseEntity<Void> receive(
            HttpServletRequest request,
            @RequestHeader(name = "X-Hub-Signature-256", required = false) String signature
    ) throws IOException {
        // Read the servlet stream so the HMAC covers the exact bytes Meta signed.
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).build();
        }
        if (!signatureVerifier.isValid(signature, body)) {
            log.warn("Rejected webhook: signature did not match");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        ParsedWebhook parsed;
        try {
            parsed = parser.parse(body);
        } catch (MalformedPayloadException ex) {
            log.warn("Rejected webhook: {}", ex.getMessage());
            return ResponseEntity.badRequest().build();
        }
        ingress.accept(body, parsed);
        return ResponseEntity.ok().build();
    }

    /**
     * Meta's handshake challenge is a decimal integer. Echoing the raw query
     * string would reflect HTML into the response, so only a parsed number is returned.
     */
    private static String numericChallenge(String challenge) {
        if (challenge == null || !challenge.matches("[0-9]{1,18}")) {
            return null;
        }
        try {
            return Long.toString(Long.parseLong(challenge));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static boolean tokenMatches(String expected, String provided) {
        if (expected == null || provided == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                provided.getBytes(StandardCharsets.UTF_8)
        );
    }
}
