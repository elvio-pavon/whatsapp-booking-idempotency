package dev.booking.whatsapp;

import java.nio.charset.StandardCharsets;

public final class Payloads {

    private Payloads() {
    }

    static byte[] textMessage(String wamid, String from, String name, String text) {
        String json = """
                {"object":"whatsapp_business_account","entry":[{"id":"waba-1","changes":[{"field":"messages","value":{"messaging_product":"whatsapp","metadata":{"display_phone_number":"15550001111","phone_number_id":"pn-1"},"contacts":[{"profile":{"name":"%s"},"wa_id":"%s"}],"messages":[{"from":"%s","id":"%s","timestamp":"1735689600","type":"text","text":{"body":"%s"}}]}}]}]}
                """.formatted(escape(name), escape(from), escape(from), escape(wamid), escape(text));
        return json.strip().getBytes(StandardCharsets.UTF_8);
    }

    static byte[] status(String wamid, String status, long epochSeconds, String recipient) {
        String json = """
                {"object":"whatsapp_business_account","entry":[{"id":"waba-1","changes":[{"field":"messages","value":{"messaging_product":"whatsapp","metadata":{"display_phone_number":"15550001111","phone_number_id":"pn-1"},"statuses":[{"id":"%s","status":"%s","timestamp":"%d","recipient_id":"%s"}]}}]}]}
                """.formatted(escape(wamid), escape(status), epochSeconds, escape(recipient));
        return json.strip().getBytes(StandardCharsets.UTF_8);
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
