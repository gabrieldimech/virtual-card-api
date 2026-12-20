-- Events waiting to be published, written in the same transaction as the change they describe.
CREATE TABLE outbox_event (
    id              UUID         NOT NULL,
    -- Publishing order. Timestamps can tie, or differ between application instances.
    sequence_number BIGINT       GENERATED ALWAYS AS IDENTITY,
    aggregate_type  VARCHAR(50)  NOT NULL,
    aggregate_id    UUID         NOT NULL,
    event_type      VARCHAR(100) NOT NULL,
    payload         JSONB        NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at    TIMESTAMPTZ,
    CONSTRAINT pk_outbox_event PRIMARY KEY (id)
);

-- Stays small however many published rows are waiting for cleanup
CREATE INDEX ix_outbox_event_unpublished ON outbox_event (sequence_number) WHERE published_at IS NULL;

-- Events received by the audit consumer. The key makes a redelivered event a no-op.
CREATE TABLE audit_log (
    event_id       UUID         NOT NULL,
    aggregate_type VARCHAR(50)  NOT NULL,
    aggregate_id   UUID         NOT NULL,
    event_type     VARCHAR(100) NOT NULL,
    payload        JSONB        NOT NULL,
    occurred_at    TIMESTAMPTZ  NOT NULL,
    recorded_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT pk_audit_log PRIMARY KEY (event_id)
);

CREATE INDEX ix_audit_log_aggregate_id_occurred_at ON audit_log (aggregate_id, occurred_at);
