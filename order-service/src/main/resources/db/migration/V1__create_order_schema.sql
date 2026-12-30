CREATE TABLE orders (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL,
    idempotency_key varchar(200) NOT NULL,
    status varchar(24) NOT NULL
        CHECK (status IN ('PENDING_PAYMENT', 'CONFIRMED', 'CANCELLED', 'EXPIRED')),
    reservation_state varchar(16) NOT NULL
        CHECK (reservation_state IN ('PENDING', 'RESERVED', 'CONFIRMED', 'RELEASED', 'EXPIRED', 'FAILED')),
    payment_outcome varchar(8)
        CHECK (payment_outcome IS NULL OR payment_outcome IN ('SUCCESS', 'FAILURE')),
    refund_required boolean NOT NULL DEFAULT false,
    cart_clear_pending boolean NOT NULL DEFAULT false,
    reservation_expires_at timestamptz,
    total numeric(19, 2) NOT NULL CHECK (total >= 0),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL,
    UNIQUE (user_id, idempotency_key)
);

CREATE INDEX orders_user_created_idx ON orders (user_id, created_at DESC, id);
CREATE INDEX orders_recovery_idx ON orders (status, updated_at, id);

CREATE TABLE order_items (
    order_id uuid NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    product_id uuid NOT NULL,
    product_name varchar(300) NOT NULL,
    quantity bigint NOT NULL CHECK (quantity > 0),
    unit_price numeric(19, 2) NOT NULL CHECK (unit_price >= 0),
    cart_item_id uuid NOT NULL,
    cart_revision uuid NOT NULL,
    cart_additions_total bigint NOT NULL CHECK (cart_additions_total >= 0),
    cart_edit_version bigint NOT NULL CHECK (cart_edit_version >= 0),
    PRIMARY KEY (order_id, product_id)
);

CREATE TABLE order_payment_events (
    event_id uuid PRIMARY KEY,
    order_id uuid NOT NULL REFERENCES orders (id) ON DELETE RESTRICT,
    outcome varchar(8) NOT NULL CHECK (outcome IN ('SUCCESS', 'FAILURE')),
    result varchar(24) NOT NULL CHECK (result IN ('PENDING', 'CONFIRMED', 'CANCELLED', 'REFUND_REQUIRED',
        'ALREADY_CONFIRMED')),
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL
);

CREATE INDEX order_payment_events_pending_idx ON order_payment_events (order_id, updated_at)
    WHERE result = 'PENDING';
