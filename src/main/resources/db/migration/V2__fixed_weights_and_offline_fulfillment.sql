ALTER TABLE product ADD COLUMN selling boolean NOT NULL DEFAULT true;
ALTER TABLE sku ADD COLUMN weight_jin integer UNIQUE;
ALTER TABLE sku ADD CONSTRAINT sale_option_has_fixed_price
    CHECK (weight_jin IS NULL OR (weight_jin = 10 AND price = 5000) OR (weight_jin = 20 AND price = 10000));
INSERT INTO sku(name, price, stock, enabled, weight_jin)
VALUES ('10 斤', 5000, 0, true, 10), ('20 斤', 10000, 0, true, 20);

ALTER TABLE shop_order DROP CONSTRAINT shop_order_quantity_check;
ALTER TABLE shop_order ADD CONSTRAINT shop_order_quantity_positive CHECK (quantity > 0);
CREATE INDEX paid_order_export ON shop_order(paid_at, id) WHERE payment_status = 'PAID';
