-- SquadUp Wallet and ledger schema.
-- Sign convention for ledger_entries.amount_cents: positive = debit, negative = credit.
-- Member, hold, merchant and refunds_pending accounts are liabilities (credits increase them);
-- gateway_clearing is an asset (debits increase it).

CREATE TABLE squad_wallets (
    squad_id   uuid PRIMARY KEY,
    status     text        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSED')),
    created_at timestamptz NOT NULL DEFAULT now(),
    closed_at  timestamptz
);

CREATE TABLE ledger_accounts (
    id         bigserial PRIMARY KEY,
    code       text        NOT NULL UNIQUE,
    type       text        NOT NULL CHECK (type IN ('MEMBER', 'MEMBER_HOLD', 'MERCHANT', 'REFUNDS_PENDING', 'GATEWAY_CLEARING')),
    squad_id   uuid REFERENCES squad_wallets (squad_id),
    owner_id   uuid,
    created_at timestamptz NOT NULL DEFAULT now(),
    closed_at  timestamptz
);
CREATE INDEX ledger_accounts_squad_idx ON ledger_accounts (squad_id);

-- Materialised balances, only for member and hold accounts: these are the rows spends lock.
-- System accounts (gateway_clearing, merchant, refunds_pending) are summed from entries,
-- so they never become a hot row that serialises every squad.
CREATE TABLE account_balances (
    account_id    bigint PRIMARY KEY REFERENCES ledger_accounts (id),
    balance_cents bigint      NOT NULL DEFAULT 0 CHECK (balance_cents >= 0),
    updated_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE ledger_transactions (
    id              bigserial PRIMARY KEY,
    type            text        NOT NULL CHECK (type IN ('TOPUP', 'SPEND', 'REFUND', 'REFUND_CONFIRM', 'REFUND_REVERSAL',
                                                         'RESERVE', 'CAPTURE', 'RELEASE')),
    squad_id        uuid,
    caller_id       text        NOT NULL,
    idempotency_key text        NOT NULL,
    request_hash    text        NOT NULL,
    status          text        NOT NULL DEFAULT 'POSTED' CHECK (status = 'POSTED'),
    created_at      timestamptz NOT NULL DEFAULT now(),
    UNIQUE (caller_id, idempotency_key)
);

CREATE TABLE ledger_entries (
    id             bigserial PRIMARY KEY,
    transaction_id bigint      NOT NULL REFERENCES ledger_transactions (id),
    account_id     bigint      NOT NULL REFERENCES ledger_accounts (id),
    amount_cents   bigint      NOT NULL CHECK (amount_cents <> 0),
    created_at     timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ledger_entries_transaction_idx ON ledger_entries (transaction_id);
CREATE INDEX ledger_entries_account_idx ON ledger_entries (account_id);

-- Entries and transactions are append-only: corrections are new reversing transactions.
CREATE FUNCTION reject_ledger_mutation() RETURNS trigger AS
$$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME USING ERRCODE = 'restrict_violation';
END
$$ LANGUAGE plpgsql;

CREATE TRIGGER ledger_entries_append_only
    BEFORE UPDATE OR DELETE ON ledger_entries
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();

CREATE TRIGGER ledger_transactions_append_only
    BEFORE UPDATE OR DELETE ON ledger_transactions
    FOR EACH ROW EXECUTE FUNCTION reject_ledger_mutation();

-- Every transaction's entries sum to zero, checked at commit inside the same database transaction.
CREATE FUNCTION check_transaction_balanced() RETURNS trigger AS
$$
DECLARE
    total bigint;
BEGIN
    SELECT coalesce(sum(amount_cents), 0) INTO total FROM ledger_entries WHERE transaction_id = NEW.transaction_id;
    IF total <> 0 THEN
        RAISE EXCEPTION 'ledger transaction % does not balance (sum %)', NEW.transaction_id, total
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER ledger_entries_balanced
    AFTER INSERT ON ledger_entries
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_transaction_balanced();

CREATE TABLE topups (
    id                    bigserial PRIMARY KEY,
    squad_id              uuid        NOT NULL REFERENCES squad_wallets (squad_id),
    member_id             uuid        NOT NULL,
    method                text        NOT NULL CHECK (method IN ('CARD', 'LANKAQR', 'BANK_TRANSFER')),
    amount_cents          bigint      NOT NULL CHECK (amount_cents > 0),
    refunded_cents        bigint      NOT NULL DEFAULT 0,
    gateway_payment_id    text        NOT NULL UNIQUE,
    ledger_transaction_id bigint      NOT NULL REFERENCES ledger_transactions (id),
    created_at            timestamptz NOT NULL DEFAULT now(),
    CHECK (refunded_cents BETWEEN 0 AND amount_cents)
);
CREATE INDEX topups_member_idx ON topups (squad_id, member_id);

CREATE TABLE refunds (
    id              bigserial PRIMARY KEY,
    topup_id        bigint      NOT NULL REFERENCES topups (id),
    squad_id        uuid        NOT NULL,
    member_id       uuid        NOT NULL,
    amount_cents    bigint      NOT NULL CHECK (amount_cents > 0),
    state           text        NOT NULL DEFAULT 'REQUESTED' CHECK (state IN ('REQUESTED', 'SENT', 'CONFIRMED', 'FAILED')),
    idempotency_key text        NOT NULL UNIQUE,
    gateway_ref     text,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE reservations (
    id           bigserial PRIMARY KEY,
    squad_id     uuid        NOT NULL,
    member_id    uuid        NOT NULL,
    saga_id      text        NOT NULL,
    amount_cents bigint      NOT NULL CHECK (amount_cents > 0),
    status       text        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'CAPTURED', 'RELEASED')),
    expires_at   timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (saga_id, member_id)
);
CREATE INDEX reservations_active_idx ON reservations (squad_id) WHERE status = 'ACTIVE';

CREATE TABLE spends (
    id                    bigserial PRIMARY KEY,
    squad_id              uuid        NOT NULL REFERENCES squad_wallets (squad_id),
    merchant_id           uuid        NOT NULL,
    total_cents           bigint      NOT NULL CHECK (total_cents > 0),
    split_method          text        NOT NULL CHECK (split_method IN ('EQUAL', 'BY_ITEM', 'CUSTOM')),
    tagged_members        jsonb       NOT NULL,
    description           text,
    ledger_transaction_id bigint      NOT NULL UNIQUE REFERENCES ledger_transactions (id),
    created_at            timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE outbox (
    id           bigserial PRIMARY KEY,
    aggregate    text        NOT NULL,
    aggregate_id text        NOT NULL,
    event_type   text        NOT NULL,
    payload      jsonb       NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    published_at timestamptz
);
CREATE INDEX outbox_unpublished_idx ON outbox (id) WHERE published_at IS NULL;

CREATE TABLE processed_events (
    consumer     text        NOT NULL,
    event_id     text        NOT NULL,
    processed_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, event_id)
);

INSERT INTO ledger_accounts (code, type) VALUES ('gateway_clearing', 'GATEWAY_CLEARING'),
                                                ('refunds_pending', 'REFUNDS_PENDING');
