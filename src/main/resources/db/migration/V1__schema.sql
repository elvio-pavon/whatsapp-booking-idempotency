-- Every accepted POST is appended here, including retries of a message we already have.
-- The worker does not read this table. It is the raw payload log.
CREATE TABLE webhook_deliveries (
    id          UUID PRIMARY KEY,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    raw_body    JSONB NOT NULL
);

-- One row per WhatsApp inbound message id. The unique index is the idempotency lock:
-- concurrent duplicate deliveries insert one row and the rest conflict.
CREATE TABLE inbound_messages (
    id                   UUID PRIMARY KEY,
    wa_message_id        TEXT NOT NULL,
    from_wa_id           TEXT NOT NULL,
    profile_name         TEXT,
    message_type         TEXT,
    text_body            TEXT,
    provider_timestamp   BIGINT,
    raw_payload          JSONB NOT NULL,
    status               TEXT NOT NULL,
    claim_token          UUID,
    received_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    locked_at            TIMESTAMPTZ,
    processed_at         TIMESTAMPTZ,
    attempt_count        INT NOT NULL DEFAULT 0,
    last_error           TEXT,
    CONSTRAINT uq_inbound_wa_message_id UNIQUE (wa_message_id),
    CONSTRAINT ck_inbound_status CHECK (status IN ('RECEIVED', 'PROCESSING', 'PROCESSED', 'FAILED'))
);

CREATE INDEX ix_inbound_ready ON inbound_messages (received_at, id) WHERE status = 'RECEIVED';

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

-- uq_bookings_slot: a slot can be held only once.
-- uq_bookings_customer_slot: a retried confirm for the same customer and slot inserts nothing.
-- The insert uses ON CONFLICT DO NOTHING with no target, because either index may be the one that fires.
CREATE TABLE bookings (
    id                   UUID PRIMARY KEY,
    customer_id          UUID NOT NULL REFERENCES customers (id),
    slot_id              UUID NOT NULL REFERENCES slots (id),
    source_wa_message_id TEXT NOT NULL,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_bookings_customer_slot UNIQUE (customer_id, slot_id),
    CONSTRAINT uq_bookings_slot UNIQUE (slot_id)
);

-- status_rank moves only forward: sent=1, delivered=2, read=3.
CREATE TABLE outbound_messages (
    id                  UUID PRIMARY KEY,
    wa_message_id       TEXT NOT NULL,
    to_wa_id            TEXT NOT NULL,
    body                TEXT NOT NULL,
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
    raw_payload         JSONB NOT NULL,
    processing_status   TEXT NOT NULL,
    claim_token         UUID,
    received_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    processed_at        TIMESTAMPTZ,
    attempt_count       INT NOT NULL DEFAULT 0,
    last_error          TEXT,
    CONSTRAINT uq_status_event UNIQUE (wa_message_id, status, provider_timestamp),
    CONSTRAINT ck_status_processing CHECK (processing_status IN ('RECEIVED', 'PROCESSING', 'PROCESSED', 'FAILED')),
    CONSTRAINT ck_status_rank CHECK (
        (status = 'sent' AND status_rank = 1)
        OR (status = 'delivered' AND status_rank = 2)
        OR (status = 'read' AND status_rank = 3)
    )
);

CREATE INDEX ix_status_ready ON status_updates (received_at, id) WHERE processing_status = 'RECEIVED';
