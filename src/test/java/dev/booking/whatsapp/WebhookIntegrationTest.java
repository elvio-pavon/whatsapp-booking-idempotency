package dev.booking.whatsapp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import dev.booking.whatsapp.booking.BookingRepository;
import dev.booking.whatsapp.booking.CustomerRepository;
import dev.booking.whatsapp.booking.Replies;
import dev.booking.whatsapp.inbox.MessageHandlingHook;
import dev.booking.whatsapp.messaging.OutboundMessageRepository;
import dev.booking.whatsapp.retention.RawPayloadRetentionJob;
import dev.booking.whatsapp.webhook.IngressGate;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.dao.TransientDataAccessResourceException;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class WebhookIntegrationTest extends PostgresIntegrationTest {

    private static final String APP_SECRET = "test-app-secret";
    private static final String VERIFY_TOKEN = "test-verify-token";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private BookingRepository bookings;

    @Autowired
    private CustomerRepository customers;

    @Autowired
    private OutboundMessageRepository outboundMessages;

    @Autowired
    private RawPayloadRetentionJob retention;

    @MockitoBean
    private MessageHandlingHook messageHandlingHook;

    @MockitoBean
    private IngressGate ingressGate;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @BeforeEach
    void cleanDatabase() {
        jdbc.execute("""
                TRUNCATE TABLE
                    bookings,
                    outbound_messages,
                    status_updates,
                    inbound_messages,
                    webhook_deliveries,
                    customers
                """);
    }

    @AfterEach
    void waitUntilIdle() {
        waitFor().untilAsserted(() -> {
            assertThat(count("""
                    SELECT count(*) FROM inbound_messages
                    WHERE status IN ('RECEIVED', 'PROCESSING')
                    """)).isZero();
            assertThat(count("""
                    SELECT count(*) FROM status_updates
                    WHERE processing_status IN ('RECEIVED', 'PROCESSING')
                    """)).isZero();
        });
    }

    @Test
    void verifiesTheSubscriptionChallenge() throws Exception {
        HttpResponse<String> response = get(
                "hub.mode=subscribe&hub.verify_token=" + VERIFY_TOKEN + "&hub.challenge=1158201447");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("content-type").orElse(""))
                .startsWith("text/plain");
        assertThat(response.body()).isEqualTo("1158201447");
    }

    @Test
    void rejectsABadVerifyToken() throws Exception {
        HttpResponse<String> wrongToken = get(
                "hub.mode=subscribe&hub.verify_token=nope&hub.challenge=1158201447");
        HttpResponse<String> wrongMode = get(
                "hub.mode=unsubscribe&hub.verify_token=" + VERIFY_TOKEN + "&hub.challenge=1158201447");

        HttpResponse<String> markup = get(
                "hub.mode=subscribe&hub.verify_token=" + VERIFY_TOKEN + "&hub.challenge=%3Cscript%3E");

        assertThat(wrongToken.statusCode()).isEqualTo(403);
        assertThat(wrongMode.statusCode()).isEqualTo(403);
        assertThat(markup.statusCode()).isEqualTo(403);
    }

    @Test
    void rejectsAMissingOrBadSignatureWithoutStoringTheBody() throws Exception {
        byte[] body = Payloads.textMessage("wamid.sig", "15550001001", "Ada", "confirm TUE-10");

        HttpResponse<String> missing = send(body, null);
        HttpResponse<String> wrong = send(body, "sha256=deadbeef");

        assertThat(missing.statusCode()).isEqualTo(401);
        assertThat(wrong.statusCode()).isEqualTo(401);
        assertThat(count("SELECT count(*) FROM webhook_deliveries")).isZero();
        assertThat(count("SELECT count(*) FROM inbound_messages")).isZero();
    }

    @Test
    void rejectsMalformedJsonAfterAValidSignature() throws Exception {
        byte[] body = "{".getBytes();

        HttpResponse<String> response = post(body);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(count("SELECT count(*) FROM webhook_deliveries")).isZero();
    }

    @Test
    void sequentialDuplicateDeliveryIsProcessedOnce() throws Exception {
        String wamid = "wamid.sequential";
        String phone = "15550001001";
        byte[] body = Payloads.textMessage(wamid, phone, "Ada", "confirm TUE-10");

        assertThat(post(body).statusCode()).isEqualTo(200);
        assertThat(post(body).statusCode()).isEqualTo(200);
        awaitInbound(wamid, "PROCESSED");

        assertThat(count("SELECT count(*) FROM webhook_deliveries")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM inbound_messages WHERE wa_message_id = ?", wamid)).isEqualTo(1);
        assertThat(bookingsFor("TUE-10")).isEqualTo(1);
        assertThat(outboundBodies(phone)).containsExactly(Replies.booked("TUE-10"));
        assertThat(profileName(phone)).isEqualTo("Ada");
        assertThat(bookingSource("TUE-10")).isEqualTo(wamid);
    }

    @Test
    void tenParallelIdenticalPostsProcessOnce() throws Exception {
        String wamid = "wamid.parallel";
        String phone = "15550001002";
        byte[] body = Payloads.textMessage(wamid, phone, "Ada", "confirm TUE-10");
        CyclicBarrier barrier = new CyclicBarrier(10);
        doAnswer(invocation -> {
            barrier.await(10, TimeUnit.SECONDS);
            return null;
        }).when(ingressGate).beforePersist();

        try (ExecutorService pool = Executors.newFixedThreadPool(10)) {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                tasks.add(() -> post(body).statusCode());
            }
            List<Integer> codes = new ArrayList<>();
            for (Future<Integer> future : pool.invokeAll(tasks)) {
                codes.add(future.get(15, TimeUnit.SECONDS));
            }
            assertThat(codes).containsOnly(200);
        }

        awaitInbound(wamid, "PROCESSED");
        assertThat(count("SELECT count(*) FROM webhook_deliveries")).isEqualTo(10);
        assertThat(count("SELECT count(*) FROM inbound_messages")).isEqualTo(1);
        assertThat(bookingsFor("TUE-10")).isEqualTo(1);
        assertThat(outboundBodies(phone)).containsExactly(Replies.booked("TUE-10"));
    }

    @Test
    void doubleConfirmDoesNotDoubleBook() throws Exception {
        String phone = "15550001003";
        String first = "wamid.confirm.1";
        String second = "wamid.confirm.2";

        assertThat(post(Payloads.textMessage(first, phone, "Ada", "confirm TUE-10")).statusCode()).isEqualTo(200);
        awaitInbound(first, "PROCESSED");
        assertThat(post(Payloads.textMessage(second, phone, "Ada", "confirm tue-10")).statusCode()).isEqualTo(200);
        awaitInbound(second, "PROCESSED");

        assertThat(bookingsFor("TUE-10")).isEqualTo(1);
        assertThat(bookingSource("TUE-10")).isEqualTo(first);
        assertThat(outboundBodies(phone)).containsExactlyInAnyOrder(
                Replies.booked("TUE-10"),
                Replies.already("TUE-10")
        );
    }

    @Test
    void aSlotCannotBeBookedTwice() throws Exception {
        String first = "wamid.slot.ada";
        String second = "wamid.slot.grace";

        post(Payloads.textMessage(first, "15550001004", "Ada", "confirm TUE-10"));
        awaitInbound(first, "PROCESSED");
        post(Payloads.textMessage(second, "15550001005", "Grace", "confirm TUE-10"));
        awaitInbound(second, "PROCESSED");

        assertThat(bookingsFor("TUE-10")).isEqualTo(1);
        assertThat(bookingSource("TUE-10")).isEqualTo(first);
        assertThat(outboundBodies("15550001005")).containsExactly(Replies.taken("TUE-10"));
    }

    @Test
    void oneCustomerCanBookTwoDifferentSlots() throws Exception {
        String phone = "15550001006";
        String first = "wamid.two.1";
        String second = "wamid.two.2";

        post(Payloads.textMessage(first, phone, "Ada", "confirm TUE-10"));
        awaitInbound(first, "PROCESSED");
        post(Payloads.textMessage(second, phone, "Ada", "confirm TUE-11"));
        awaitInbound(second, "PROCESSED");

        assertThat(bookingsFor("TUE-10")).isEqualTo(1);
        assertThat(bookingsFor("TUE-11")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM bookings")).isEqualTo(2);
    }

    @Test
    void unknownSlotAndUnknownCommandDoNotBook() throws Exception {
        String unknownSlot = "wamid.unknown.slot";
        String help = "wamid.help";
        String phone = "15550001007";

        post(Payloads.textMessage(unknownSlot, phone, "Ada", "confirm NOPE"));
        awaitInbound(unknownSlot, "PROCESSED");
        post(Payloads.textMessage(help, phone, "Ada", "hello"));
        awaitInbound(help, "PROCESSED");

        assertThat(count("SELECT count(*) FROM bookings")).isZero();
        assertThat(outboundBodies(phone)).containsExactly(Replies.unknown("NOPE"), Replies.HELP);
    }

    @Test
    void listingOmitsABookedSlot() throws Exception {
        String booking = "wamid.list.book";
        String listing = "wamid.list.slots";
        String phone = "15550001008";

        post(Payloads.textMessage(booking, phone, "Ada", "confirm TUE-10"));
        awaitInbound(booking, "PROCESSED");
        post(Payloads.textMessage(listing, phone, "Ada", "slots"));
        awaitInbound(listing, "PROCESSED");

        assertThat(outboundBodies(phone)).contains(Replies.openings(List.of("TUE-11", "WED-09", "WED-15")));
    }

    @Test
    void parallelBookingInsertsYieldOneRow() throws Exception {
        UUID customerId = customers.upsert("15550001999", "Race");
        UUID slotId = jdbc.queryForObject("SELECT id FROM slots WHERE code = 'TUE-10'", UUID.class);

        try (ExecutorService pool = Executors.newFixedThreadPool(10)) {
            List<Callable<Optional<UUID>>> tasks = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                String source = "wamid.race." + i;
                tasks.add(() -> bookings.tryInsert(customerId, slotId, source));
            }
            long wins = 0;
            for (Future<Optional<UUID>> future : pool.invokeAll(tasks)) {
                if (future.get(10, TimeUnit.SECONDS).isPresent()) {
                    wins++;
                }
            }
            assertThat(wins).isEqualTo(1);
        }

        assertThat(bookingsFor("TUE-10")).isEqualTo(1);
    }

    @Test
    void statusMovesForwardFromSentToRead() throws Exception {
        String wamid = "wamid.status.forward";
        post(Payloads.status(wamid, "sent", 1_735_689_600L, "15550001009"));
        awaitOutbound(wamid, "sent", 1, 1_735_689_600L);
        post(Payloads.status(wamid, "delivered", 1_735_689_660L, "15550001009"));
        awaitOutbound(wamid, "delivered", 2, 1_735_689_660L);
        post(Payloads.status(wamid, "read", 1_735_689_720L, "15550001009"));
        awaitOutbound(wamid, "read", 3, 1_735_689_720L);
    }

    @Test
    void olderStatusDoesNotOverwriteANewerOne() throws Exception {
        String phone = "15550001010";
        String inboundId = "wamid.booking.status";
        post(Payloads.textMessage(inboundId, phone, "Ada", "confirm TUE-10"));
        awaitInbound(inboundId, "PROCESSED");
        String outboundId = soleOutboundId(phone);
        assertThat(outboundRows(outboundId).get(0).body()).isEqualTo(Replies.booked("TUE-10"));

        post(Payloads.status(outboundId, "read", 1_735_689_720L, phone));
        awaitOutbound(outboundId, "read", 3, 1_735_689_720L);

        post(Payloads.status(outboundId, "delivered", 1_735_689_660L, phone));
        post(Payloads.status(outboundId, "sent", 1_735_689_600L, phone));
        awaitStatusEvent(outboundId, "delivered");
        awaitStatusEvent(outboundId, "sent");

        OutboundRow row = outboundRows(outboundId).get(0);
        assertThat(row.status()).isEqualTo("read");
        assertThat(row.rank()).isEqualTo(3);
        assertThat(row.providerTimestamp()).isEqualTo(1_735_689_720L);
        assertThat(row.body()).isEqualTo(Replies.booked("TUE-10"));

        post(Payloads.status(outboundId, "read", 1_735_689_720L, phone));
        assertThat(count("""
                SELECT count(*) FROM status_updates
                WHERE wa_message_id = ? AND status = 'read'
                """, outboundId)).isEqualTo(1);
    }

    @Test
    void anEarlyReadStaysReadWhenSentArrivesLater() throws Exception {
        String wamid = "wamid.status.early-read";
        post(Payloads.status(wamid, "read", 1_735_689_720L, "15550001011"));
        awaitOutbound(wamid, "read", 3, 1_735_689_720L);
        post(Payloads.status(wamid, "sent", 1_735_689_800L, "15550001011"));
        awaitStatusEvent(wamid, "sent");

        OutboundRow row = outboundRows(wamid).get(0);
        assertThat(row.status()).isEqualTo("read");
        assertThat(row.rank()).isEqualTo(3);
        assertThat(row.providerTimestamp()).isEqualTo(1_735_689_720L);
    }

    @Test
    void webhookAcksWhileHandlingIsStillRunning() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            if (!release.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("handler was not released");
            }
            return null;
        }).when(messageHandlingHook).beforeHandle(any());

        String wamid = "wamid.slow";
        byte[] body = Payloads.textMessage(wamid, "15550001012", "Ada", "confirm TUE-10");
        try {
            HttpResponse<String> response = post(body);

            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(inboundStatus(wamid)).isNotEqualTo("PROCESSED");
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(inboundStatus(wamid)).isEqualTo("PROCESSING");
        } finally {
            release.countDown();
        }

        awaitInbound(wamid, "PROCESSED");
        assertThat(bookingsFor("TUE-10")).isEqualTo(1);
    }

    @Test
    void permanentHandlerFailureRollsBackAndDeadLetters() throws Exception {
        doAnswer(invocation -> {
            throw new IllegalStateException("poison");
        }).when(messageHandlingHook).beforeHandle(any());

        String wamid = "wamid.poison";
        post(Payloads.textMessage(wamid, "15550001013", "Ada", "confirm TUE-10"));

        awaitInbound(wamid, "FAILED");
        assertThat(bookingsFor("TUE-10")).isZero();
        assertThat(count("SELECT count(*) FROM outbound_messages WHERE to_wa_id = '15550001013'")).isZero();
    }

    @Test
    void transientFailureIsRetriedThenProcessed() throws Exception {
        doAnswer(invocation -> {
            throw new TransientDataAccessResourceException("connection reset");
        }).doAnswer(invocation -> null).when(messageHandlingHook).beforeHandle(any());

        String wamid = "wamid.retry";
        post(Payloads.textMessage(wamid, "15550001014", "Ada", "confirm TUE-10"));

        awaitInbound(wamid, "PROCESSED");
        assertThat(bookingsFor("TUE-10")).isEqualTo(1);
        assertThat(count("SELECT attempt_count FROM inbound_messages WHERE wa_message_id = ?", wamid)).isEqualTo(2);
    }

    @Test
    void staleProcessingLeaseIsReclaimed() {
        jdbc.update("""
                INSERT INTO inbound_messages (
                    id, wa_message_id, from_wa_id, profile_name, message_type, text_body,
                    raw_payload, status, claim_token, locked_at, attempt_count
                ) VALUES (
                    ?, 'wamid.stale', '15550001015', 'Ada', 'text', 'confirm TUE-10',
                    ?, 'PROCESSING', ?, now() - interval '2 hours', 0
                )
                """,
                UUID.randomUUID(),
                "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                UUID.randomUUID()
        );

        awaitInbound("wamid.stale", "PROCESSED");
        assertThat(bookingsFor("TUE-10")).isEqualTo(1);
    }

    @Test
    void validMessageSurvivesABadStatusInTheSamePayload() throws Exception {
        String json = """
                {"object":"whatsapp_business_account","entry":[{"id":"waba-1","changes":[{"field":"messages","value":{"messaging_product":"whatsapp","contacts":[{"profile":{"name":"Ada"},"wa_id":"15550001016"}],"messages":[{"from":"15550001016","id":"wamid.mixed","timestamp":"1735689600","type":"text","text":{"body":"confirm TUE-10"}}],"statuses":[{"id":"wamid.bad-status","status":"delivered","timestamp":"not-a-time","recipient_id":"15550001016"}]}}]}]}
                """;
        byte[] body = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);

        assertThat(post(body).statusCode()).isEqualTo(200);
        awaitInbound("wamid.mixed", "PROCESSED");
        assertThat(bookingsFor("TUE-10")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM status_updates WHERE wa_message_id = 'wamid.bad-status'")).isZero();
    }

    @Test
    void nullCharacterInJsonIsStoredAsRawBytes() throws Exception {
        String json = """
                {"object":"whatsapp_business_account","entry":[{"changes":[{"value":{"messages":[{"from":"15550001017","id":"wamid.nul","timestamp":"1735689600","type":"text","text":{"body":"hello\\u0000there"}}]}}]}]}
                """;
        byte[] body = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);

        assertThat(post(body).statusCode()).isEqualTo(200);
        awaitInbound("wamid.nul", "PROCESSED");
        byte[] stored = jdbc.queryForObject("SELECT raw_body FROM webhook_deliveries", byte[].class);
        assertThat(stored).isEqualTo(body);
    }

    @Test
    void failedStatusIsTerminal() throws Exception {
        String wamid = "wamid.status.failed";
        post(Payloads.status(wamid, "failed", 1_735_689_900L, "15550001018"));
        awaitOutbound(wamid, "failed", 4, 1_735_689_900L);
        post(Payloads.status(wamid, "read", 1_735_689_960L, "15550001018"));
        awaitStatusEvent(wamid, "read");

        OutboundRow row = outboundRows(wamid).get(0);
        assertThat(row.status()).isEqualTo("failed");
        assertThat(row.rank()).isEqualTo(4);
    }

    @Test
    void sendFillsARowCreatedByAnEarlierStatus() throws Exception {
        String wamid = "wamid.status.then.send";
        post(Payloads.status(wamid, "read", 1_735_689_720L, "15550001019"));
        awaitOutbound(wamid, "read", 3, 1_735_689_720L);

        outboundMessages.insertSent(wamid, "15550001019", Replies.booked("TUE-10"));

        OutboundRow row = outboundRows(wamid).get(0);
        assertThat(row.status()).isEqualTo("read");
        assertThat(row.rank()).isEqualTo(3);
        assertThat(row.body()).isEqualTo(Replies.booked("TUE-10"));
    }

    @Test
    void retentionClearsOldRawPayloadsAndKeepsRecentAndUnprocessedRows() {
        Instant cutoff = Instant.now().minus(Duration.ofDays(30));
        Timestamp old = Timestamp.from(cutoff.minus(Duration.ofDays(1)));
        Timestamp recent = Timestamp.from(cutoff.plus(Duration.ofDays(1)));
        byte[] payload = "{\"raw\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        jdbc.update(
                "INSERT INTO webhook_deliveries (id, received_at, raw_body) VALUES (?, ?, ?)",
                UUID.randomUUID(), old, payload);
        jdbc.update(
                "INSERT INTO webhook_deliveries (id, received_at, raw_body) VALUES (?, ?, ?)",
                UUID.randomUUID(), recent, payload);
        insertInbound("wamid.ret.old", "PROCESSED", old, payload);
        insertInbound("wamid.ret.recent", "PROCESSED", recent, payload);
        insertInbound("wamid.ret.open", "RECEIVED", old, payload);
        jdbc.update("""
                INSERT INTO status_updates (
                    id, wa_message_id, status, status_rank, provider_timestamp,
                    raw_payload, processing_status, received_at
                ) VALUES (?, 'wamid.ret.status', 'sent', 1, 1, ?, 'PROCESSED', ?)
                """, UUID.randomUUID(), payload, old);

        assertThat(retention.purgeReceivedBefore(cutoff)).isEqualTo(3);

        assertThat(count("SELECT count(*) FROM webhook_deliveries WHERE received_at < ?", old)).isZero();
        assertThat(count("SELECT count(*) FROM webhook_deliveries")).isEqualTo(1);
        assertThat(payloadOf("wamid.ret.old")).isNull();
        assertThat(payloadOf("wamid.ret.recent")).isNotNull();
        assertThat(payloadOf("wamid.ret.open")).isNotNull();
        assertThat(jdbc.queryForObject(
                "SELECT raw_payload IS NULL FROM status_updates WHERE wa_message_id = 'wamid.ret.status'",
                Boolean.class)).isTrue();
    }

    private void insertInbound(String wamid, String status, Timestamp receivedAt, byte[] payload) {
        jdbc.update("""
                INSERT INTO inbound_messages (
                    id, wa_message_id, from_wa_id, text_body, raw_payload, status, received_at
                ) VALUES (?, ?, '15550001999', 'hello', ?, ?, ?)
                """, UUID.randomUUID(), wamid, payload, status, receivedAt);
    }

    private byte[] payloadOf(String wamid) {
        return jdbc.queryForObject(
                "SELECT raw_payload FROM inbound_messages WHERE wa_message_id = ?",
                byte[].class,
                wamid);
    }

    private HttpResponse<String> post(byte[] body) throws IOException, InterruptedException {
        return send(body, HmacSignatures.sign(APP_SECRET, body));
    }

    private HttpResponse<String> send(byte[] body, String signature) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/webhook"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (signature != null) {
            builder.header("X-Hub-Signature-256", signature);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String query) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/webhook?" + query))
                .timeout(Duration.ofSeconds(5))
                .GET()
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void awaitInbound(String wamid, String expected) {
        waitFor().untilAsserted(() -> assertThat(inboundStatus(wamid))
                .as("last_error=%s", lastError(wamid))
                .isEqualTo(expected));
    }

    private String inboundStatus(String wamid) {
        List<String> rows = jdbc.query(
                "SELECT status FROM inbound_messages WHERE wa_message_id = ?",
                (rs, row) -> rs.getString(1),
                wamid);
        assertThat(rows).as("inbound row %s", wamid).hasSize(1);
        return rows.get(0);
    }

    private String lastError(String wamid) {
        List<String> errors = jdbc.query(
                "SELECT last_error FROM inbound_messages WHERE wa_message_id = ?",
                (rs, row) -> rs.getString(1),
                wamid);
        return errors.isEmpty() ? "<missing>" : String.valueOf(errors.get(0));
    }

    private void awaitOutbound(String wamid, String status, int rank, long providerTimestamp) {
        waitFor().untilAsserted(() -> {
            List<OutboundRow> rows = outboundRows(wamid);
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).status()).isEqualTo(status);
            assertThat(rows.get(0).rank()).isEqualTo(rank);
            assertThat(rows.get(0).providerTimestamp()).isEqualTo(providerTimestamp);
        });
    }

    private void awaitStatusEvent(String wamid, String status) {
        waitFor().untilAsserted(() -> {
            List<String> rows = jdbc.query("""
                    SELECT processing_status FROM status_updates
                    WHERE wa_message_id = ? AND status = ?
                    """,
                    (rs, row) -> rs.getString(1),
                    wamid,
                    status);
            assertThat(rows).containsExactly("PROCESSED");
        });
    }

    private List<OutboundRow> outboundRows(String wamid) {
        return jdbc.query("""
                SELECT status, status_rank, provider_timestamp, body
                FROM outbound_messages
                WHERE wa_message_id = ?
                """,
                (rs, row) -> new OutboundRow(rs.getString(1), rs.getInt(2), rs.getLong(3), rs.getString(4)),
                wamid);
    }

    private String soleOutboundId(String toWaId) {
        List<String> ids = jdbc.query(
                "SELECT wa_message_id FROM outbound_messages WHERE to_wa_id = ?",
                (rs, row) -> rs.getString(1),
                toWaId);
        assertThat(ids).hasSize(1);
        return ids.get(0);
    }

    private List<String> outboundBodies(String toWaId) {
        return jdbc.query(
                "SELECT body FROM outbound_messages WHERE to_wa_id = ? ORDER BY created_at, wa_message_id",
                (rs, row) -> rs.getString(1),
                toWaId);
    }

    private int bookingsFor(String code) {
        return count("""
                SELECT count(*)
                FROM bookings b
                JOIN slots s ON s.id = b.slot_id
                WHERE s.code = ?
                """, code);
    }

    private String bookingSource(String code) {
        return jdbc.queryForObject("""
                SELECT b.source_wa_message_id
                FROM bookings b
                JOIN slots s ON s.id = b.slot_id
                WHERE s.code = ?
                """, String.class, code);
    }

    private String profileName(String waId) {
        return jdbc.queryForObject("SELECT profile_name FROM customers WHERE wa_id = ?", String.class, waId);
    }

    private int count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : Math.toIntExact(value);
    }

    private static ConditionFactory waitFor() {
        return await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(25));
    }

    private record OutboundRow(String status, int rank, long providerTimestamp, String body) {
    }
}
