-- The lead comes from the Squad service's SquadCreated event.
ALTER TABLE squad_wallets ADD COLUMN lead_id uuid;

-- Refund sender: attempts and when to look at the refund next (retry, or reconcile a SENT refund).
ALTER TABLE refunds ADD COLUMN attempts int NOT NULL DEFAULT 0;
ALTER TABLE refunds ADD COLUMN next_attempt_at timestamptz;
CREATE INDEX refunds_due_idx ON refunds (next_attempt_at) WHERE state IN ('REQUESTED', 'SENT');

-- A member starts a top-up here; the gateway confirms it by webhook. Pending intents count
-- towards the per-member cap until they succeed or expire.
CREATE TABLE topup_intents (
    id           bigserial PRIMARY KEY,
    squad_id     uuid        NOT NULL REFERENCES squad_wallets (squad_id),
    member_id    uuid        NOT NULL,
    method       text        NOT NULL CHECK (method IN ('CARD', 'LANKAQR', 'BANK_TRANSFER')),
    amount_cents bigint      NOT NULL CHECK (amount_cents > 0),
    payment_id   text UNIQUE,
    checkout_url text,
    status       text        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SUCCEEDED', 'EXPIRED')),
    created_at   timestamptz NOT NULL DEFAULT now(),
    expires_at   timestamptz NOT NULL
);
CREATE INDEX topup_intents_pending_idx ON topup_intents (squad_id, member_id) WHERE status = 'PENDING';

CREATE INDEX reservations_expiry_idx ON reservations (expires_at) WHERE status = 'ACTIVE';
