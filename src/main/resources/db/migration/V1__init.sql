CREATE TABLE card (
    id              UUID           NOT NULL,
    cardholder_name VARCHAR(255)   NOT NULL,
    balance         NUMERIC(19, 2) NOT NULL,
    status          VARCHAR(20)    NOT NULL,
    created_at      TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT pk_card PRIMARY KEY (id),
    CONSTRAINT ck_card_balance_not_negative CHECK (balance >= 0),
    CONSTRAINT ck_card_status CHECK (status IN ('ACTIVE', 'BLOCKED', 'CLOSED'))
);

-- Append-only ledger. card.balance is a projection of its SUCCESSFUL rows.
CREATE TABLE card_transaction (
    id             UUID           NOT NULL,
    card_id        UUID           NOT NULL,
    type           VARCHAR(20)    NOT NULL,
    amount         NUMERIC(19, 2) NOT NULL,
    status         VARCHAR(20)    NOT NULL,
    decline_reason VARCHAR(50),
    created_at     TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT pk_card_transaction PRIMARY KEY (id),
    CONSTRAINT fk_card_transaction_card FOREIGN KEY (card_id) REFERENCES card (id),
    CONSTRAINT ck_card_transaction_type CHECK (type IN ('INITIAL_LOAD', 'SPEND', 'TOP_UP')),
    CONSTRAINT ck_card_transaction_amount_positive CHECK (amount > 0),
    CONSTRAINT ck_card_transaction_status CHECK (status IN ('SUCCESSFUL', 'DECLINED', 'PENDING'))
);

CREATE INDEX ix_card_transaction_card_id_created_at ON card_transaction (card_id, created_at);

CREATE FUNCTION reject_card_transaction_change() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'card_transaction is append-only: % is not allowed', TG_OP
        USING ERRCODE = 'restrict_violation';
END;
$$;

CREATE TRIGGER trg_card_transaction_append_only
    BEFORE UPDATE OR DELETE ON card_transaction
    FOR EACH ROW
EXECUTE FUNCTION reject_card_transaction_change();

CREATE TABLE idempotency_key (
    key             VARCHAR(255) NOT NULL,
    operation       VARCHAR(50)  NOT NULL,
    -- SHA-256 (hex) of the operation, the card id from the URL and the request body
    request_hash    VARCHAR(64)  NOT NULL,
    response_status INTEGER      NOT NULL,
    -- TEXT rather than JSONB, so a replay returns the original body unchanged
    response_body   TEXT         NOT NULL,
    resource_id     UUID         NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT pk_idempotency_key PRIMARY KEY (key, operation)
);
