CREATE TABLE payments (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL,
    order_id uuid NOT NULL UNIQUE,
    idempotency_key varchar(200) NOT NULL,
    amount numeric(19, 2) NOT NULL CHECK (amount >= 0),
    outcome varchar(8) NOT NULL CHECK (outcome IN ('SUCCESS', 'FAILURE')),
    callback_pending boolean NOT NULL DEFAULT true,
    refund_required boolean NOT NULL DEFAULT false,
    refunded boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    UNIQUE (user_id, idempotency_key)
);

CREATE INDEX payments_callback_pending_idx ON payments (updated_at, id)
    WHERE callback_pending = true;

CREATE TABLE payment_refunds (
    payment_id uuid PRIMARY KEY REFERENCES payments (id) ON DELETE RESTRICT,
    amount numeric(19, 2) NOT NULL CHECK (amount >= 0),
    created_at timestamptz NOT NULL
);
