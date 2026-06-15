CREATE TABLE IF NOT EXISTS transactions (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id     VARCHAR(255) NOT NULL UNIQUE,
    account_id   VARCHAR(255) NOT NULL,
    type         VARCHAR(10)  NOT NULL,
    amount       DECIMAL(19,4) NOT NULL,
    currency     VARCHAR(10)  NOT NULL,
    event_ts     TIMESTAMP    NOT NULL,
    received_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_txn_account ON transactions(account_id);
CREATE INDEX IF NOT EXISTS idx_txn_event_ts ON transactions(account_id, event_ts);
