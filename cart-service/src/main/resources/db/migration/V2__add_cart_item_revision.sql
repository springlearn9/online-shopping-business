ALTER TABLE cart_items
    ADD COLUMN revision uuid NOT NULL DEFAULT gen_random_uuid();
