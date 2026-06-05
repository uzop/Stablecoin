-- STABLECOIN WALLET - FULL DATABASE SCHEMA
-- PostgreSQL

-- 1. Users Table
CREATE TABLE IF NOT EXISTS users (
    id              VARCHAR(50) PRIMARY KEY,
    email           VARCHAR(255) UNIQUE NOT NULL,
    password        VARCHAR(255) NOT NULL,
    full_name       VARCHAR(255),
    enabled         BOOLEAN DEFAULT TRUE,
    kyc_completed   BOOLEAN DEFAULT FALSE,
    created_at      TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- 2. Accounts Table (Embedded AccountId)
CREATE TABLE IF NOT EXISTS accounts (
    user_id             VARCHAR(50) NOT NULL,
    currency            VARCHAR(10) NOT NULL,

    ledger_balance      NUMERIC(20, 8) DEFAULT 0.00000000,
    available_balance   NUMERIC(20, 8) DEFAULT 0.00000000,
    locked_balance      NUMERIC(20, 8) DEFAULT 0.00000000,

    created_at          TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP DEFAULT CURRENT_TIMESTAMP,

    PRIMARY KEY (user_id, currency),
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

-- 3. Transactions Table (Business Level)
CREATE TABLE IF NOT EXISTS transactions (
    id                  VARCHAR(50) PRIMARY KEY,
    user_id             VARCHAR(50) NOT NULL,
    type                VARCHAR(30) NOT NULL,           -- DEPOSIT, WITHDRAWAL, etc.
    source_currency     VARCHAR(10) NOT NULL,
    target_currency     VARCHAR(10),
    amount              NUMERIC(20, 8) NOT NULL,
    rate                NUMERIC(20, 8),
    status              VARCHAR(20) NOT NULL,           -- PENDING, COMPLETED, FAILED, REVERSED
    external_reference  VARCHAR(100),
    reversal_of         VARCHAR(50),
    failure_reason      TEXT,
    created_at          TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP DEFAULT CURRENT_TIMESTAMP,

    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

-- 4. Ledger Entries Table (Double-Entry Accounting)
CREATE TABLE IF NOT EXISTS ledger_entries (
    entry_id        VARCHAR(50) PRIMARY KEY,
    transaction_id  VARCHAR(50) NOT NULL,
    user_id         VARCHAR(50) NOT NULL,
    currency        VARCHAR(10) NOT NULL,
    amount          NUMERIC(20, 8) NOT NULL,           -- Positive = Credit, Negative = Debit
    description     TEXT,
    external_ref    VARCHAR(100),
    timestamp       TIMESTAMP DEFAULT CURRENT_TIMESTAMP,

    FOREIGN KEY (transaction_id) REFERENCES transactions(id) ON DELETE CASCADE,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

-- 5. Outbox Events (for Kafka integration)
CREATE TABLE IF NOT EXISTS outbox_events (
    id              VARCHAR(50) PRIMARY KEY,
    aggregate_type  VARCHAR(50) NOT NULL,
    aggregate_id    VARCHAR(50) NOT NULL,
    event_type      VARCHAR(100) NOT NULL,
    payload         TEXT NOT NULL,
    created_at      TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    processed       BOOLEAN DEFAULT FALSE,
    processed_at    TIMESTAMP
);

-- INDEXES FOR PERFORMANCE

-- Ledger performance
CREATE INDEX IF NOT EXISTS idx_ledger_user_currency ON ledger_entries(user_id, currency);
CREATE INDEX IF NOT EXISTS idx_ledger_transaction_id ON ledger_entries(transaction_id);
CREATE INDEX IF NOT EXISTS idx_ledger_external_ref ON ledger_entries(external_ref);
CREATE INDEX IF NOT EXISTS idx_ledger_timestamp ON ledger_entries(timestamp DESC);

-- Transactions
CREATE INDEX IF NOT EXISTS idx_tx_user_id ON transactions(user_id);
CREATE INDEX IF NOT EXISTS idx_tx_external_ref ON transactions(external_reference);
CREATE INDEX IF NOT EXISTS idx_tx_status ON transactions(status);
CREATE INDEX IF NOT EXISTS idx_tx_created_at ON transactions(created_at DESC);

-- Users
CREATE INDEX IF NOT EXISTS idx_users_email ON users(email);

-- Outbox
CREATE INDEX IF NOT EXISTS idx_outbox_processed ON outbox_events(processed) WHERE processed = FALSE;

-- Index for fast balance lookups
CREATE INDEX IF NOT EXISTS idx_accounts_user_currency ON accounts(user_id, currency);

-- COMMENTS

COMMENT ON TABLE ledger_entries IS 'Immutable double-entry accounting ledger';
COMMENT ON TABLE transactions IS 'Business transaction log with status';
COMMENT ON TABLE outbox_events IS 'Outbox pattern for reliable Kafka publishing';