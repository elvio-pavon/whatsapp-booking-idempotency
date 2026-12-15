# Idempotent WhatsApp booking webhook

A small appointment service that receives [WhatsApp Cloud API](https://developers.facebook.com/docs/whatsapp/cloud-api/guides/set-up-webhooks) webhooks and books a slot. The interesting part is delivery, not the calendar: Meta retries, and a retry must not book the same appointment twice or rewind a message from `read` back to `sent`.

Java 21, Spring Boot 3.5, Postgres 16, Flyway, Testcontainers. Outbound WhatsApp sends go through a `WhatsAppSender` interface. The only implementation logs the message and stores a local id. Nothing in this repo calls the Graph API.

## The story: building and breaking it

WhatsApp's Cloud API delivers webhooks at least once. Retries, duplicate deliveries, and out-of-order status updates are normal. In a booking bot, each of those can become a second booking. This demo handles that, and the reviews below are the attempts to break it.

The accept path checks the HMAC over the raw request bytes with a constant-time compare, stores the delivery, and dedupes on the WhatsApp message id with a unique index, then returns 200. A worker processes the row afterward. Workers claim with `FOR UPDATE SKIP LOCKED` and a lease, so a crash does not leave the message claimed forever. Postgres allows one booking per slot, and delivery status only moves forward (`failed` is terminal). Concurrent duplicate posts are tested against Postgres in Testcontainers. The mechanics are in [The problem](#the-problem), [Design](#design), and [Run the tests](#run-the-tests).

An independent code review ([`e76de07`](https://github.com/elvio-pavon/whatsapp-booking-idempotency/commit/e76de07dd33b74a972b02a9507af15147ac1e7af)) found that a message acknowledged just before a crash could stay `PROCESSING` forever, because the 200 was already sent and WhatsApp would not retry it. The claim is now a lease. Transient database errors are retried with backoff. After the attempt cap the row is `FAILED` and stays there. See [Process path](#process-path).

An independent security review ([`3c57bcb`](https://github.com/elvio-pavon/whatsapp-booking-idempotency/commit/3c57bcb359cad1f5c33d201bf4eb437be6f1c862)) led to patched Tomcat, Jackson, and Postgres driver versions, Actions pinned to commit SHAs, weekly Dependabot updates, and CodeQL. Raw webhook bytes are purged after 30 days ([What I would add in production](#what-i-would-add-in-production)). CodeQL then flagged the subscription handshake for echoing `hub.challenge` straight back ([`e68af8c`](https://github.com/elvio-pavon/whatsapp-booking-idempotency/commit/e68af8c18c366d11898d5116d18921f6c8888174)). The response is now the decimal form of that challenge, and anything else is rejected.

Idempotency here is not one unique key. It is the whole path: the ack, the crash, the retry, and the recovery.

Further reading:

- [WhatsApp Cloud API webhooks](https://developers.facebook.com/docs/whatsapp/cloud-api/guides/set-up-webhooks)
- [Postgres `SELECT`, including `FOR UPDATE SKIP LOCKED`](https://www.postgresql.org/docs/current/sql-select.html)
- [Stripe on idempotency](https://stripe.com/blog/idempotency)

## The problem

Webhook providers deliver **at least once**. WhatsApp retries a notification when the endpoint does not answer `200`, and a timeout can produce a duplicate even after a successful handler: the work finished, the acknowledgement was lost, and the same message id shows up again. Those retries are often in flight together, so a check-then-insert (`SELECT` the id, then `INSERT` if missing) loses the race.

Two separate guarantees fall out of that:

1. **Accept quickly.** A slow booking or a slow send keeps the HTTP call open. The provider times out and retries, which creates more duplicates.
2. **Make the effect idempotent.** The duplicate that still gets in must not create a second booking, and an older delivery status must not overwrite a newer one.

## What the bot does

With the `local` or `test` profile, Flyway also loads demo openings `TUE-10`, `TUE-11`, `WED-09`, and `WED-15` from `db/seed`. They are fixed rows, so the commands do not depend on today's date. A production boot, with only `db/migration`, creates the schema and does not insert those slots.

| Text | Effect |
| --- | --- |
| `slots` | Lists openings that have no booking |
| `confirm CODE` | Books that slot for the sender |
| anything else | Replies with the command list |

`confirm tue-10` matches `TUE-10`. A second `confirm` for a slot this customer already holds replies that the booking exists. A different customer gets told the slot is taken.

## Design

```mermaid
sequenceDiagram
    autonumber
    participant Meta as WhatsApp Cloud API
    participant API as WebhookController
    participant DB as Postgres
    participant Worker as InboxWorker
    participant Book as BookingService
    participant Send as WhatsAppSender

    Meta->>API: POST /webhook with raw body and signature
    API->>API: HMAC-SHA256 the raw bytes
    API->>DB: Insert webhook_deliveries
    API->>DB: Insert inbound_messages on conflict do nothing
    API-->>Meta: 200 OK
    Note over Meta,API: A retry stores another delivery and does not insert a second inbox row
    Worker->>DB: Claim one RECEIVED row with SKIP LOCKED
    Worker->>Book: confirm customer and slot
    Book->>DB: Insert bookings on conflict do nothing
    Book->>Send: sendText, log only
    Worker->>DB: Mark the inbox row PROCESSED
```

### Accept path

`GET /webhook` is the subscription handshake. It returns `hub.challenge` as `text/plain` when `hub.mode` is `subscribe`, `hub.verify_token` matches the configured token, and the challenge is a decimal integer. The response is that parsed number, not the raw query string. Anything else is `403`.

`POST /webhook` reads the servlet input stream and checks `X-Hub-Signature-256`. The header is `sha256=` plus HMAC-SHA256 of those exact bytes, keyed with the app secret as a UTF-8 string. A missing or wrong signature is `401`, and the body is not stored. The comparison of the digest uses `MessageDigest.isEqual`.

A valid body is parsed, then one transaction:

1. Appends the raw request bytes to `webhook_deliveries` (every attempt, including retries). The column is `bytea`, so the stored value is the bytes that were signed, and a JSON `\u0000` does not fail the insert.
2. Inserts each inbound message with `ON CONFLICT (wa_message_id) DO NOTHING`.
3. Inserts each `sent`, `delivered`, `read`, or `failed` status with `ON CONFLICT (wa_message_id, status, provider_timestamp) DO NOTHING`.

The transaction commits, then the controller returns `200`. Malformed JSON is `400` and is not stored, so a truncated body can be retried. A bad timestamp or an unknown status on one item is skipped and logged. It does not reject the other items in the same body.

There is no `SELECT` before those inserts. Two transactions that carry the same message id both try to insert; the unique index admits one row; the other statement affects zero rows and both requests still return `200`.

### Process path

`InboxWorker` polls on a fixed delay (200ms by default). Each tick claims up to `batch-size` inbound rows and the same number of status rows:

```sql
WITH next AS (
    SELECT id FROM inbound_messages
    WHERE attempt_count < :maxAttempts
      AND (
        (status = 'RECEIVED' AND available_at <= now())
        OR (status = 'PROCESSING' AND locked_at < now() - make_interval(secs => :leaseSeconds))
      )
    ORDER BY received_at, id
    FOR UPDATE SKIP LOCKED
    LIMIT 1
)
UPDATE inbound_messages AS m
SET status = 'PROCESSING', claim_token = :token, attempt_count = m.attempt_count + 1, locked_at = now()
FROM next
WHERE m.id = next.id
```

The claim is a lease (`locked_at`, default 30 seconds). A crash after the claim leaves the row `PROCESSING`; the next poll takes it back once the lease expires, until `attempt_count` hits the cap (default 5). Past the cap the row is marked `FAILED` and left there. `SKIP LOCKED` is what makes a second worker safe: it will not block on a row another worker already claimed.

The handler transaction books the slot, writes the outbound stub row, and marks the inbox row `PROCESSED` only if `claim_token` still matches. If it throws, that transaction rolls back (no booking, no outbound row). A transient data-access error (deadlock, lost connection) puts the row back to `RECEIVED` with `available_at = now() + backoff`. Any other error, or a transient error after the attempt cap, marks the row `FAILED`.

### Booking rules

`bookings` has one uniqueness rule: `UNIQUE (slot_id)`. One opening can be held only once, so a retried `confirm` for that slot cannot insert a second row either. The insert is `ON CONFLICT (slot_id) DO NOTHING`. The loser reads the winning row. The same customer gets "you already have this"; a different customer gets "already booked". A customer can still hold two different slots. A composite `(customer_id, slot_id)` index would only matter if a slot could hold more than one booking, and this model does not do that.

### Status rules

```mermaid
flowchart LR
    sent["sent rank 1"] --> delivered["delivered rank 2"] --> read["read rank 3"]
    failed["failed rank 4, terminal"]
```

`outbound_messages.status_rank` moves only upward. `failed` outranks `read`, so once a message is failed a later `sent`, `delivered`, or `read` does not clear it. The write is an insert, or an update whose `WHERE` clause requires the stored rank to be strictly lower:

```sql
ON CONFLICT (wa_message_id) DO UPDATE
SET status = EXCLUDED.status,
    status_rank = EXCLUDED.status_rank,
    provider_timestamp = EXCLUDED.provider_timestamp,
    updated_at = now()
WHERE outbound_messages.status_rank < EXCLUDED.status_rank
```

A `read` that arrives before `delivered` stays `read`. A second `read` with the same provider timestamp does not insert another status row. The timestamp is stored and is not the ordering key: a `sent` with a later timestamp still loses to an existing `read`. The update does not touch `body`, so a confirmation text stays in place.

The stub's local id looks like `wamid.local.<uuid>`. Status webhooks for that id, and status webhooks for an id this process never sent, both go through the same statement.

### What "once" means here

The inbox row and the booking row are committed in the handler transaction together with the stub's outbound insert. A crash before that commit re-runs the handler. The unique indexes make that re-run safe for the booking. A real HTTP call to Meta would not roll back with the database, so a replay could send the text twice. That is the outbox item in the production section. This project does not claim end-to-end exactly-once delivery to WhatsApp.

## Inbox poller, and the alternative of `@Async`

The request thread inserts the delivery and the deduped inbox row, then returns. A scheduled worker does the booking on a later tick.

That costs one poll interval of latency (configured, default 200ms) and a cheap query when the inbox is empty. In return the accepted message is a committed row: the process can die after `200` and the worker will still see it, and `FOR UPDATE SKIP LOCKED` lets more than one worker claim without blocking each other.

`@Async` hands the same work to another thread before the request returns, so the ack does not wait on the handler either, and it avoids the poll delay. The handoff is in memory. A crash after `200` and before that task runs drops the message, and Meta will not retry it, because the acknowledgement already succeeded. Two overlapping requests can also both pass an in-memory "have I seen this id" check. The database unique key would still be required. The inbox is the durable queue; the unique key is the idempotency lock. The ack stays fast because the request transaction does not book the slot and does not call the sender.

## Run locally

Docker and Java 21.

```bash
docker compose up -d
SPRING_PROFILES_ACTIVE=local ./mvnw spring-boot:run
```

The compose file starts Postgres 16 on `localhost:5432` with database `booking`, user `booking`, password `booking`. `application.yml` does not embed that password or the WhatsApp secrets: the process refuses to start until `WHATSAPP_VERIFY_TOKEN` and `WHATSAPP_APP_SECRET` are set. The `local` profile (`application-local.yml`) supplies the dev values below. Set the same variables yourself if you do not want that profile.

| Setting | Local profile | Environment variable |
| --- | --- | --- |
| Verify token | `dev-verify-token` | `WHATSAPP_VERIFY_TOKEN` |
| App secret | `dev-app-secret` | `WHATSAPP_APP_SECRET` |
| Database password | `booking` | `SPRING_DATASOURCE_PASSWORD` |
| Poll delay | `200` ms | `whatsapp.worker.poll-delay-ms` via Spring |
| Claim lease | `30` s | `whatsapp.worker.lease-seconds` via Spring |
| Attempt cap | `5` | `whatsapp.worker.max-attempts` via Spring |
| Retry backoff | `500` ms, doubling | `whatsapp.worker.retry-backoff-ms` via Spring |

Subscribe check:

```bash
curl -sS "http://localhost:8080/webhook?hub.mode=subscribe&hub.verify_token=dev-verify-token&hub.challenge=1158201447"
```

That prints `1158201447`.

Book a slot. The signature is over the file bytes, and curl must send those same bytes (`--data-binary`):

```bash
export WHATSAPP_APP_SECRET=dev-app-secret
cat > /tmp/wa-message.json <<'EOF'
{"object":"whatsapp_business_account","entry":[{"id":"waba-1","changes":[{"field":"messages","value":{"messaging_product":"whatsapp","metadata":{"display_phone_number":"15550001111","phone_number_id":"pn-1"},"contacts":[{"profile":{"name":"Ada"},"wa_id":"15551230001"}],"messages":[{"from":"15551230001","id":"wamid.DEMO1","timestamp":"1735689600","type":"text","text":{"body":"confirm TUE-10"}}]}}]}]}
EOF
SIG=$(openssl dgst -sha256 -hmac "$WHATSAPP_APP_SECRET" -hex /tmp/wa-message.json | awk '{print $NF}')
curl -sS -D - -o /tmp/wa-body.txt \
  -H "Content-Type: application/json" \
  -H "X-Hub-Signature-256: sha256=${SIG}" \
  --data-binary @/tmp/wa-message.json \
  http://localhost:8080/webhook
```

The response is `200` with an empty body. Within a poll or two the log shows a stub send (`Booked TUE-10...`). Posting the same file again logs `Duplicate waMessageId=wamid.DEMO1 ignored` and does not send a second confirmation.

```bash
docker compose exec postgres psql -U booking -d booking \
  -c "SELECT wa_message_id, status FROM inbound_messages;" \
  -c "SELECT s.code, c.wa_id FROM bookings b JOIN slots s ON s.id = b.slot_id JOIN customers c ON c.id = b.customer_id;"
```

A status callback for the stub's id (copy `wa_message_id` from `outbound_messages`) uses the same signature steps. `"status":"read"` then a later `"status":"sent"` leaves the row at `read`.

Data lives in the `booking-data` volume. `docker compose down -v` drops it. The next boot with the `local` profile reapplies the schema and the demo slots. Postgres is published only on `127.0.0.1:5432`.

## Run the tests

The tests need a running Docker daemon. Testcontainers starts `postgres:16-alpine`; they do not use the compose database. CI turns Ryuk off and pulls that image from the public ECR mirror, because the GitHub runner's route to Docker Hub timed out. CI also downloads the Maven distribution with curl before `./mvnw` runs. The stock wrapper tries wget first, and wget on the Ubuntu 26.04 runner exits before curl would be tried.

```bash
./mvnw verify
```

`./mvnw test` runs the same suite. GitHub Actions (`.github/workflows/ci.yml`) runs `./mvnw verify` on Java 21.

| Test | What it pins |
| --- | --- |
| Sequential duplicate POST | Both calls return 200, two raw deliveries, one inbox row, one booking, one stub send |
| 10 parallel identical POSTs | All 10 return 200, one inbox row reaches `PROCESSED`, one booking |
| Double `confirm` | Two message ids, one booking, the second reply says it already exists |
| Second customer, same slot | One booking, the second sender is told the slot is taken |
| 10 parallel `tryInsert` calls | One winner, one row, no check-then-insert |
| Status `sent` then `delivered` then `read` | The row follows that order |
| `read`, then `delivered` and `sent` | Rank stays `read`, the confirmation body stays, a redelivered `read` is one status row |
| `read` before `sent`, including a later `sent` timestamp | The row stays `read` |
| Handler blocked on a latch | `POST` returns 200 while the inbox row is still `PROCESSING`, then the booking completes |
| Stale `PROCESSING` lease | A row locked two hours ago is processed once |
| Transient data-access error | The row is retried, then one booking is created |
| Permanent handler error | The row is `FAILED`, with no booking and no outbound row |

Unit tests cover the HMAC header (including a fixed test vector) and the status rank parse. They do not need Docker.

## What I would add in production

**Outbox.** `LoggingWhatsAppSender` inserts the outbound row in the same transaction as the booking. That is the right shape for a log line and the wrong shape for an HTTP call: the database connection would sit open across the Graph API, and a crash after Meta accepted the message and before this transaction committed would send the text again on retry. The booking transaction should insert an outbox row. A dispatcher sends after commit and stores the id Meta returns. Status webhooks then match that id. The `wamid.local.*` values exist because the stub has no provider response to save.

**Retries, backoff, and a dead letter.** Transient data-access errors are already rescheduled with exponential backoff until `max-attempts`, and a stale `PROCESSING` lease is claimed again until that same cap. Past the cap the row is `FAILED`. What is still missing is jitter, a separate error class for "Meta returned 429", and a way for an operator to replay a dead letter without a SQL update.

**Observability.** Logs carry the WhatsApp message id on accept, duplicate, book, and failure. The stub logs that id and does not log the phone number or the message text. I would add the inbox depth, the age of the oldest `RECEIVED` row, signature failures, and handler failures, plus a trace that ties the HTTP span to the worker span with that message id. I would set an alert on age and on the failure count rather than guessing a threshold in this README.

**Partitioning.** `webhook_deliveries` can be partitioned by month once the raw log is large. The dedupe tables should stay unpartitioned, or the partition key has to be part of the unique index. Postgres enforces a unique constraint on a partitioned table inside each partition. A unique index on `wa_message_id` alone would allow the same id into two months, and the duplicate would be processed twice.

**Retention.** A daily job (`app.retention.raw-payload-days`, default 30) deletes `webhook_deliveries` older than that and sets `raw_payload` to null on processed inbound and status rows. Rows that are still `RECEIVED`, `PROCESSING`, or `FAILED` keep their bytes. The message id and booking stay. What is still missing is a separate, longer hold for the dedupe key if you ever purge those rows too, and an operator view of what the job deleted. The app secret is required configuration, not a default in `application.yml`.

The 1 MiB body cap and the `401` on a bad signature would stay. So would the unique indexes: more workers and a faster poll do not replace them.
