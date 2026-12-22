-- SquadUp Squad service schema: users, squads, membership, and the plumbing for events.

CREATE TABLE users (
    id            uuid PRIMARY KEY,
    email         text        NOT NULL UNIQUE,
    display_name  text        NOT NULL,
    password_hash text        NOT NULL,
    roles         text        NOT NULL DEFAULT '',   -- comma-separated platform roles, e.g. ADMIN
    created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE squads (
    id                      uuid PRIMARY KEY,
    name                    text        NOT NULL,
    type                    text        NOT NULL CHECK (type IN ('TRIP', 'EVENT', 'HOUSE', 'GIFT')),
    lead_id                 uuid        NOT NULL REFERENCES users (id),
    status                  text        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'CLOSING', 'CLOSED')),
    rules                   jsonb       NOT NULL DEFAULT '{}',
    topup_deadline          timestamptz,
    closes_at               timestamptz,
    invite_token            text        NOT NULL UNIQUE,
    reminder_sent_at        timestamptz,
    deadline_notice_sent_at timestamptz,
    created_at              timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX squads_closes_at_idx ON squads (closes_at) WHERE status = 'OPEN';
CREATE INDEX squads_deadline_idx ON squads (topup_deadline) WHERE status = 'OPEN';

CREATE TABLE squad_members (
    squad_id        uuid        NOT NULL REFERENCES squads (id),
    user_id         uuid        NOT NULL REFERENCES users (id),
    role            text        NOT NULL CHECK (role IN ('LEAD', 'MEMBER')),
    joined_at       timestamptz NOT NULL DEFAULT now(),
    left_at         timestamptz,
    -- Projection of TopupCredited events from the Wallet: how much this member has put in.
    topped_up_cents bigint      NOT NULL DEFAULT 0,
    PRIMARY KEY (squad_id, user_id)
);
CREATE INDEX squad_members_user_idx ON squad_members (user_id);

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
