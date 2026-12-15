-- Exact request bytes, including retries. bytea keeps the payload that was signed,
-- including a JSON \u0000 that jsonb would reject. received_at is the purge key;
-- this demo does not delete rows.
CREATE TABLE webhook_deliveries (
    id          UUID PRIMARY KEY,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    raw_body    BYTEA NOT NULL
);

CREATE INDEX ix_webhook_deliveries_received ON webhook_deliveries (received_at);

-- One row per WhatsApp inbound message id. The unique index is the idempotency lock:
-- concurrent duplicate deliveries insert one row and the rest conflict.
-- A claim is a lease: PROCESSING rows older than the lease are eligible again,
-- until attempt_count reaches the cap.
CREATE TABLE inbound_messages (
    id                   UUID PRIMARY KEY,
    wa_message_id        TEXT NOT NULL,
    from_wa_id           TEXT NOT NULL,
    profile_name         TEXT,
    message_type         TEXT,
    text_body            TEXT,
    provider_timestamp   BIGINT,
    raw_payload          BYTEA NOT NULL,
    status               TEXT NOT NULL,
    claim_token          UUID,
    received_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    available_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    locked_at            TIMESTAMPTZ,
    processed_at         TIMESTAMPTZ,
    attempt_count        INT NOT NULL DEFAULT 0,
    last_error           TEXT,
    CONSTRAINT uq_inbound_wa_message_id UNIQUE (wa_message_id),
    CONSTRAINT ck_inbound_status CHECK (status IN ('RECEIVED', 'PROCESSING', 'PROCESSED', 'FAILED'))
);

CREATE INDEX ix_inbound_ready ON inbound_messages (status, available_at, locked_at, received_at);

CREATE TABLE customers (
    id           UUID PRIMARY KEY,
    wa_id        TEXT NOT NULL,
    profile_name TEXT,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_customers_wa_id UNIQUE (wa_id)
);

CREATE TABLE slots (
    id        UUID PRIMARY KEY,
    code      TEXT NOT NULL,
    starts_at TIMESTAMPTZ NOT NULL,
    ends_at   TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_slots_code UNIQUE (code)
);

-- One booking per slot. A retried confirm for the same customer hits this index
-- and is recognised by reading the winning row. A second customer hits it too.
CREATE TABLE bookings (
    id                   UUID PRIMARY KEY,
    customer_id          UUID NOT NULL REFERENCES customers (id),
    slot_id              UUID NOT NULL REFERENCES slots (id),
    source_wa_message_id TEXT NOT NULL,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_bookings_slot UNIQUE (slot_id)
);

-- status_rank moves only forward: sent=1, delivered=2, read=3, failed=4.
-- failed is terminal. body and to_wa_id stay null until the send is recorded,
-- so a status that arrives first does not block insertSent.
CREATE TABLE outbound_messages (
    id                  UUID PRIMARY KEY,
    wa_message_id       TEXT NOT NULL,
    to_wa_id            TEXT,
    body                TEXT,
    status              TEXT NOT NULL,
    status_rank         INT NOT NULL,
    provider_timestamp  BIGINT NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_outbound_wa_message_id UNIQUE (wa_message_id),
    CONSTRAINT ck_outbound_status_rank CHECK (
        (status = 'sent' AND status_rank = 1)
        OR (status = 'delivered' AND status_rank = 2)
        OR (status = 'read' AND status_rank = 3)
        OR (status = 'failed' AND status_rank = 4)
    )
);

-- A retried status event has the same message id, status, and provider timestamp.
CREATE TABLE status_updates (
    id                  UUID PRIMARY KEY,
    wa_message_id       TEXT NOT NULL,
    status              TEXT NOT NULL,
    status_rank         INT NOT NULL,
    provider_timestamp  BIGINT NOT NULL,
    recipient_wa_id     TEXT,
    raw_payload         BYTEA NOT NULL,
    processing_status   TEXT NOT NULL,
    claim_token         UUID,
    received_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    available_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    locked_at           TIMESTAMPTZ,
    processed_at        TIMESTAMPTZ,
    attempt_count       INT NOT NULL DEFAULT 0,
    last_error          TEXT,
    CONSTRAINT uq_status_event UNIQUE (wa_message_id, status, provider_timestamp),
    CONSTRAINT ck_status_processing CHECK (processing_status IN ('RECEIVED', 'PROCESSING', 'PROCESSED', 'FAILED')),
    CONSTRAINT ck_status_rank CHECK (
        (status = 'sent' AND status_rank = 1)
        OR (status = 'delivered' AND status_rank = 2)
        OR (status = 'read' AND status_rank = 3)
        OR (status = 'failed' AND status_rank = 4)
    )
);

CREATE INDEX ix_status_ready ON status_updates (processing_status, available_at, locked_at, received_at);
