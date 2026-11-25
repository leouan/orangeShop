CREATE TABLE product (
    id integer PRIMARY KEY CHECK (id = 1),
    name varchar(80) NOT NULL,
    subtitle varchar(120) NOT NULL,
    description varchar(2000) NOT NULL,
    image bytea,
    image_type varchar(20),
    contact varchar(120) NOT NULL,
    privacy varchar(4000) NOT NULL
);
INSERT INTO product VALUES (1, '赣南脐橙', '', '', NULL, NULL, '', '');
CREATE TABLE sku (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name varchar(40) NOT NULL,
    price integer NOT NULL CHECK (price BETWEEN 1 AND 1000000),
    stock integer NOT NULL CHECK (stock >= 0),
    enabled boolean NOT NULL,
    version bigint NOT NULL DEFAULT 0
);
CREATE TABLE shipping_rate (
    province varchar(12) PRIMARY KEY,
    fee integer NOT NULL CHECK (fee BETWEEN 0 AND 100000)
);
CREATE TABLE customer_session (
    token_hash char(64) PRIMARY KEY,
    open_id varchar(128) NOT NULL,
    expires_at timestamptz NOT NULL
);
CREATE INDEX customer_session_expires ON customer_session(expires_at);

CREATE TABLE shop_order (
    id varchar(32) PRIMARY KEY,
    open_id varchar(128) NOT NULL,
    request_key uuid NOT NULL,
    sku_id bigint NOT NULL REFERENCES sku(id),
    product_name varchar(80) NOT NULL,
    sku_name varchar(40) NOT NULL,
    quantity integer NOT NULL CHECK (quantity BETWEEN 1 AND 10),
    unit_price integer NOT NULL,
    shipping_fee integer NOT NULL,
    total integer NOT NULL CHECK (total = unit_price * quantity + shipping_fee),
    receiver varchar(40) NOT NULL,
    phone varchar(20) NOT NULL,
    province varchar(12) NOT NULL,
    address varchar(240) NOT NULL,
    payment_status varchar(12) NOT NULL DEFAULT 'UNPAID' CHECK (payment_status IN ('UNPAID', 'PAID', 'CLOSED')),
    shipping_status varchar(12) NOT NULL DEFAULT 'UNSHIPPED'
        CHECK (shipping_status IN ('UNSHIPPED', 'SYNCING', 'FAILED', 'SHIPPED')),
    shipping_at timestamptz,
    shipping_error varchar(200),
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    paid_at timestamptz,
    paid_amount integer CHECK (paid_amount BETWEEN 0 AND total),
    transaction_id varchar(64) UNIQUE,
    UNIQUE (open_id, request_key)
);
CREATE INDEX shop_order_customer ON shop_order(open_id, created_at DESC);
CREATE INDEX shop_order_expiry ON shop_order(expires_at) WHERE payment_status = 'UNPAID';
CREATE INDEX shop_order_recent ON shop_order(created_at DESC);

CREATE TABLE parcel (
    order_id varchar(32) NOT NULL REFERENCES shop_order(id),
    position integer NOT NULL,
    carrier varchar(24) NOT NULL,
    tracking varchar(40) NOT NULL,
    PRIMARY KEY (order_id, position),
    UNIQUE (order_id, carrier, tracking)
);
CREATE TABLE refund (
    id varchar(32) PRIMARY KEY,
    order_id varchar(32) NOT NULL REFERENCES shop_order(id),
    request_key uuid NOT NULL,
    amount integer NOT NULL CHECK (amount > 0),
    reason varchar(80) NOT NULL,
    status varchar(12) NOT NULL CHECK (status IN ('PROCESSING', 'SUCCESS', 'CLOSED', 'ABNORMAL')),
    created_at timestamptz NOT NULL,
    UNIQUE (order_id, request_key)
);
CREATE INDEX refund_waiting ON refund(created_at) WHERE status IN ('PROCESSING', 'ABNORMAL');
CREATE INDEX refund_order ON refund(order_id, created_at);
