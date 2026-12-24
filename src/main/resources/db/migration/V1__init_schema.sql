-- Limites configurados por cuenta y canal.
CREATE TABLE account_channel_limits (
    id                  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id          VARCHAR(64)    NOT NULL,
    channel_id          VARCHAR(16)    NOT NULL,
    daily_limit         NUMERIC(19, 2) NOT NULL,
    per_operation_limit NUMERIC(19, 2) NOT NULL,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT uq_account_channel_limits UNIQUE (account_id, channel_id),
    CONSTRAINT ck_limits_account_id CHECK (account_id ~ '^[A-Za-z0-9_-]{1,64}$'),
    CONSTRAINT ck_limits_channel CHECK (channel_id IN ('MOBILE_APP', 'WEB', 'BRANCH')),
    CONSTRAINT ck_limits_daily CHECK (daily_limit >= 0.01),
    CONSTRAINT ck_limits_per_operation CHECK (
        per_operation_limit >= 0.01 AND per_operation_limit <= daily_limit)
);

-- Consumo acumulado por cuenta, canal y dia operativo. El dia nuevo empieza sin fila,
-- por eso el reinicio diario no necesita ningun proceso programado.
CREATE TABLE daily_limit_consumption (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    account_id       VARCHAR(64)    NOT NULL,
    channel_id       VARCHAR(16)    NOT NULL,
    usage_date       DATE           NOT NULL,
    consumed_amount  NUMERIC(19, 2) NOT NULL DEFAULT 0,
    operations_count INTEGER        NOT NULL DEFAULT 0,
    updated_at       TIMESTAMPTZ    NOT NULL DEFAULT now(),
    CONSTRAINT uq_daily_consumption UNIQUE (account_id, channel_id, usage_date),
    CONSTRAINT fk_daily_consumption_limit FOREIGN KEY (account_id, channel_id)
        REFERENCES account_channel_limits (account_id, channel_id),
    CONSTRAINT ck_consumption_amount CHECK (consumed_amount >= 0),
    CONSTRAINT ck_consumption_operations CHECK (operations_count >= 0)
);
