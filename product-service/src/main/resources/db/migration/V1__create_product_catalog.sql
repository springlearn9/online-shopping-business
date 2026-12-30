CREATE TABLE categories (
    id          uuid PRIMARY KEY,
    name        varchar(120) NOT NULL UNIQUE,
    description varchar(1000)
);

CREATE TABLE products (
    id          uuid PRIMARY KEY,
    sku         varchar(80) NOT NULL UNIQUE,
    name        varchar(200) NOT NULL,
    description varchar(2000),
    price       numeric(12, 2) NOT NULL CHECK (price > 0),
    active      boolean NOT NULL DEFAULT true,
    category_id uuid NOT NULL REFERENCES categories (id) ON DELETE RESTRICT,
    created_at  timestamptz NOT NULL,
    updated_at  timestamptz NOT NULL
);

CREATE INDEX products_category_id_idx ON products (category_id);
CREATE INDEX products_active_idx ON products (active);
CREATE INDEX products_name_idx ON products (name);
