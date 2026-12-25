-- Transferencias aprobadas con Idempotency-Key. Guarda lo necesario para repetir la respuesta
-- original; se confirma junto con el consumo. Los rechazos no se guardan porque no consumen.
CREATE TABLE transfer_approvals (
    id                   BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id           VARCHAR(64)    NOT NULL,
    idempotency_key      VARCHAR(64)    NOT NULL,
    channel_id           VARCHAR(16)    NOT NULL,
    amount               NUMERIC(19, 2) NOT NULL,
    daily_limit          NUMERIC(19, 2) NOT NULL,
    per_operation_limit  NUMERIC(19, 2) NOT NULL,
    daily_consumed_after NUMERIC(19, 2) NOT NULL,
    evaluated_at         TIMESTAMPTZ    NOT NULL,
    CONSTRAINT uq_transfer_approvals UNIQUE (account_id, idempotency_key),
    CONSTRAINT fk_transfer_approvals_limit FOREIGN KEY (account_id, channel_id)
        REFERENCES account_channel_limits (account_id, channel_id),
    CONSTRAINT ck_approvals_key CHECK (idempotency_key ~ '^[A-Za-z0-9_-]{1,64}$'),
    CONSTRAINT ck_approvals_amount CHECK (amount >= 0.01)
);

-- Para una purga futura por antiguedad.
CREATE INDEX ix_transfer_approvals_evaluated_at ON transfer_approvals (evaluated_at);
