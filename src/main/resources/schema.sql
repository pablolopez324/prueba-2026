CREATE SEQUENCE IF NOT EXISTS rci_reference START WITH 1;
CREATE SEQUENCE IF NOT EXISTS movement_id START WITH 100;

CREATE TABLE IF NOT EXISTS accounts (
    number VARCHAR(20) PRIMARY KEY,
    holder VARCHAR(120) NOT NULL,
    document VARCHAR(30) NOT NULL,
    type VARCHAR(30) NOT NULL,
    balance BIGINT NOT NULL CHECK (balance >= 0),
    held BIGINT NOT NULL CHECK (held >= 0 AND held <= balance),
    gmf_exempt BOOLEAN NOT NULL,
    status VARCHAR(15) NOT NULL
);
CREATE INDEX IF NOT EXISTS ix_accounts_document ON accounts(document, number);

CREATE TABLE IF NOT EXISTS transfers (
    id UUID PRIMARY KEY,
    client_document VARCHAR(30) NOT NULL,
    idempotency_key UUID NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    reference VARCHAR(16) NOT NULL UNIQUE,
    source_account VARCHAR(20) NOT NULL REFERENCES accounts(number),
    destination_bank VARCHAR(4) NOT NULL,
    destination_account VARCHAR(20) NOT NULL,
    destination_document VARCHAR(30) NOT NULL,
    description VARCHAR(60) NOT NULL,
    amount BIGINT NOT NULL CHECK (amount > 0),
    gmf BIGINT NOT NULL CHECK (gmf >= 0),
    status VARCHAR(15) NOT NULL,
    rejection_reason VARCHAR(100),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    business_date DATE NOT NULL,
    next_attempt TIMESTAMP WITH TIME ZONE NOT NULL,
    locked_until TIMESTAMP WITH TIME ZONE NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    UNIQUE(client_document, idempotency_key)
);
CREATE INDEX IF NOT EXISTS ix_transfers_daily ON transfers(client_document, business_date, status);
CREATE INDEX IF NOT EXISTS ix_transfers_pending ON transfers(status, next_attempt, locked_until);

CREATE TABLE IF NOT EXISTS movements (
    id BIGINT PRIMARY KEY DEFAULT NEXT VALUE FOR movement_id,
    account_number VARCHAR(20) NOT NULL REFERENCES accounts(number),
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    type VARCHAR(35) NOT NULL,
    amount BIGINT NOT NULL,
    reference VARCHAR(30) NOT NULL,
    UNIQUE(account_number, reference, type)
);
CREATE INDEX IF NOT EXISTS ix_movements_seek ON movements(account_number, occurred_at DESC, id DESC);
