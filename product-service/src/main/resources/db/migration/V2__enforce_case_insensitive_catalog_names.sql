CREATE UNIQUE INDEX categories_name_lower_uq ON categories (lower(name));
CREATE UNIQUE INDEX products_sku_lower_uq ON products (lower(sku));
