package dev.booking.whatsapp.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class WebhookParserTest {

    private final WebhookParser parser = new WebhookParser(new ObjectMapper());

    @Test
    void keepsAMessageWhenTheStatusInTheSamePayloadIsBad() {
        byte[] body = """
                {"entry":[{"changes":[{"value":{
                  "contacts":[{"profile":{"name":"Ada"},"wa_id":"1555"}],
                  "messages":[{"from":"1555","id":"wamid.ok","timestamp":"1735689600","type":"text","text":{"body":"confirm TUE-10"}}],
                  "statuses":[{"id":"wamid.bad","status":"delivered","timestamp":"nope","recipient_id":"1555"}]
                }}]}]}
                """.getBytes(StandardCharsets.UTF_8);

        ParsedWebhook parsed = parser.parse(body);

        assertThat(parsed.messages()).hasSize(1);
        assertThat(parsed.messages().get(0).waMessageId()).isEqualTo("wamid.ok");
        assertThat(parsed.messages().get(0).profileName()).isEqualTo("Ada");
        assertThat(parsed.statuses()).isEmpty();
    }

    @Test
    void missingContactsLeaveTheProfileNameUnset() {
        byte[] body = """
                {"entry":[{"changes":[{"value":{
                  "messages":[{"from":"1555","id":"wamid.nocontact","type":"text","text":{"body":"slots"}}]
                }}]}]}
                """.getBytes(StandardCharsets.UTF_8);

        ParsedMessage message = parser.parse(body).messages().get(0);

        assertThat(message.profileName()).isNull();
        assertThat(message.textBody()).isEqualTo("slots");
    }

    @Test
    void nonTextMessagesAreKeptWithNoTextBody() {
        byte[] body = """
                {"entry":[{"changes":[{"value":{
                  "messages":[{"from":"1555","id":"wamid.image","timestamp":"not-a-number","type":"image"}]
                }}]}]}
                """.getBytes(StandardCharsets.UTF_8);

        ParsedMessage message = parser.parse(body).messages().get(0);

        assertThat(message.messageType()).isEqualTo("image");
        assertThat(message.textBody()).isNull();
        assertThat(message.providerTimestamp()).isNull();
    }

    @Test
    void invalidJsonIsAnEnvelopeError() {
        assertThatThrownBy(() -> parser.parse("{".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(MalformedPayloadException.class);
    }
}
