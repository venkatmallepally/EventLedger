CREATE TABLE IF NOT EXISTS events (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    event_id     VARCHAR(255)  NOT NULL UNIQUE,
    account_id   VARCHAR(255)  NOT NULL,
    type         VARCHAR(10)   NOT NULL,
    amount       DECIMAL(19,4) NOT NULL,
    currency     VARCHAR(10)   NOT NULL,
    event_ts     TIMESTAMP     NOT NULL,
    metadata     CLOB,
    received_at  TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    status       VARCHAR(20)   NOT NULL DEFAULT 'ACCEPTED'
);

CREATE INDEX IF NOT EXISTS idx_evt_account ON events(account_id);
CREATE INDEX IF NOT EXISTS idx_evt_ts      ON events(account_id, event_ts);
