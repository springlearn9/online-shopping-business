CREATE TABLE stock_items (
    product_id         uuid PRIMARY KEY,
    available_quantity bigint NOT NULL CHECK (available_quantity >= 0),
    reserved_quantity  bigint NOT NULL CHECK (reserved_quantity >= 0),
    updated_at         timestamptz NOT NULL,
    CHECK (available_quantity::numeric + reserved_quantity::numeric <= 9223372036854775807::numeric)
);

CREATE TABLE reservations (
    order_id   uuid PRIMARY KEY,
    status     varchar(20) NOT NULL
        CHECK (status IN ('PENDING', 'RESERVED', 'CONFIRMED', 'RELEASED', 'EXPIRED')),
    expires_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL
);

CREATE INDEX reservations_expiry_idx ON reservations (expires_at, order_id)
    WHERE status = 'RESERVED';

CREATE TABLE reservation_items (
    order_id   uuid NOT NULL REFERENCES reservations (order_id) ON DELETE CASCADE,
    product_id uuid NOT NULL REFERENCES stock_items (product_id) ON DELETE RESTRICT,
    quantity   bigint NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (order_id, product_id)
);
