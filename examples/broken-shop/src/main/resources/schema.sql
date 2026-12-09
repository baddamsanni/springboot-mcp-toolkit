CREATE TABLE orders (
    id          BIGINT PRIMARY KEY,
    customer    VARCHAR(100) NOT NULL,
    total       DECIMAL(10,2) NOT NULL,
    created_at  TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
