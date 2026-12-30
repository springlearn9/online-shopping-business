ALTER TABLE cart_items
    ADD COLUMN item_id uuid NOT NULL DEFAULT gen_random_uuid(),
    ADD COLUMN additions_total bigint NOT NULL DEFAULT 0 CHECK (additions_total >= 0),
    ADD COLUMN edit_version bigint NOT NULL DEFAULT 0 CHECK (edit_version >= 0);

CREATE TABLE cart_checkout_clears (
    order_id   uuid PRIMARY KEY,
    user_id    uuid NOT NULL,
    created_at timestamptz NOT NULL
);
