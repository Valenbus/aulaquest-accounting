-- =============================================================================
-- CHALLENGE_LIFE_OUTCOMES
-- Fuente autoritativa por intento del efecto efectivo de vidas en Accounting.
-- Una fila por cuenta e intento (challenge_id es el id_attempt de Motor),
-- escrita atomicamente en la misma transaccion de la liquidacion inicial
-- (CHALLENGE_COMPLETED o CHALLENGE_ABORTED) y actualizada atomicamente ante
-- rectificaciones (CHALLENGE_RESULT_RECTIFIED) o reversion (CHALLENGE_REVERSED).
--
-- Preserva la auditoria original (initial_life_delta, initial_life_reason,
-- initial_event_id) y mantiene el snapshot vigente versionado (outcome_version,
-- result_revision, last_life_delta, net_life_delta, life_reason, correlation_id,
-- settlement_status, reversed).
-- =============================================================================
CREATE TABLE challenge_life_outcomes (
    id                    CHAR(36)        NOT NULL,
    account_id            CHAR(36)        NOT NULL,
    challenge_id          CHAR(36)        NOT NULL,
    closure_type          ENUM('COMPLETED','ABORTED') NOT NULL,
    settlement_status     ENUM('SETTLED','RECTIFIED','ABORTED','REVERSED') NOT NULL,
    outcome_version       INT             NULL,
    result_revision       INT             NOT NULL,
    reversed              TINYINT(1)      NOT NULL DEFAULT 0,
    initial_life_delta    INT             NULL,
    initial_life_reason   VARCHAR(40)     NULL,
    initial_event_id      CHAR(36)        NOT NULL,
    last_life_delta       INT             NOT NULL,
    net_life_delta        INT             NULL,
    life_reason           VARCHAR(40)     NULL,
    correlation_id        CHAR(36)        NOT NULL,
    created_datetime      DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user          CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user     CHAR(36)        NOT NULL,
    is_active             TINYINT(1)      NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    UNIQUE KEY uq_challenge_life_outcomes_account_challenge (account_id, challenge_id),
    CONSTRAINT fk_challenge_life_outcomes_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_challenge_life_outcomes_values CHECK (
        result_revision >= 0
        AND reversed IN (0, 1)
        AND last_life_delta IN (-1, 0, 1)
        AND (initial_life_delta IS NULL OR initial_life_delta IN (-1, 0, 1))
        AND (
            (outcome_version IS NOT NULL AND outcome_version >= 1 AND initial_life_delta IS NOT NULL AND net_life_delta IS NOT NULL)
            OR (outcome_version IS NULL AND initial_life_delta IS NULL AND net_life_delta IS NULL)
        )
        AND (
            (settlement_status = 'REVERSED' AND reversed = 1)
            OR (settlement_status IN ('SETTLED','RECTIFIED','ABORTED') AND reversed = 0)
        )
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE challenge_life_outcomes_audit (
    version               BIGINT AUTO_INCREMENT PRIMARY KEY,
    id                    CHAR(36)        NOT NULL,
    account_id            CHAR(36)        NOT NULL,
    challenge_id          CHAR(36)        NOT NULL,
    closure_type          ENUM('COMPLETED','ABORTED') NOT NULL,
    settlement_status     ENUM('SETTLED','RECTIFIED','ABORTED','REVERSED') NOT NULL,
    outcome_version       INT             NULL,
    result_revision       INT             NOT NULL,
    reversed              TINYINT(1)      NOT NULL,
    initial_life_delta    INT             NULL,
    initial_life_reason   VARCHAR(40)     NULL,
    initial_event_id      CHAR(36)        NOT NULL,
    last_life_delta       INT             NOT NULL,
    net_life_delta        INT             NULL,
    life_reason           VARCHAR(40)     NULL,
    correlation_id        CHAR(36)        NOT NULL,
    created_datetime      DATETIME(6)     NOT NULL,
    created_user          CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)     NOT NULL,
    last_updated_user     CHAR(36)        NOT NULL,
    is_active             TINYINT(1)      NOT NULL,
    KEY idx_challenge_life_outcomes_audit_id (id),
    KEY idx_challenge_life_outcomes_audit_account_id (account_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

DELIMITER $$

CREATE TRIGGER trg_challenge_life_outcomes_ai AFTER INSERT ON challenge_life_outcomes
FOR EACH ROW
BEGIN
    INSERT INTO challenge_life_outcomes_audit
        (id, account_id, challenge_id, closure_type, settlement_status, outcome_version,
         result_revision, reversed, initial_life_delta, initial_life_reason, initial_event_id,
         last_life_delta, net_life_delta, life_reason, correlation_id,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.challenge_id, NEW.closure_type, NEW.settlement_status,
         NEW.outcome_version, NEW.result_revision, NEW.reversed, NEW.initial_life_delta,
         NEW.initial_life_reason, NEW.initial_event_id, NEW.last_life_delta, NEW.net_life_delta,
         NEW.life_reason, NEW.correlation_id, NEW.created_datetime, NEW.created_user,
         NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_challenge_life_outcomes_au AFTER UPDATE ON challenge_life_outcomes
FOR EACH ROW
BEGIN
    INSERT INTO challenge_life_outcomes_audit
        (id, account_id, challenge_id, closure_type, settlement_status, outcome_version,
         result_revision, reversed, initial_life_delta, initial_life_reason, initial_event_id,
         last_life_delta, net_life_delta, life_reason, correlation_id,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.challenge_id, NEW.closure_type, NEW.settlement_status,
         NEW.outcome_version, NEW.result_revision, NEW.reversed, NEW.initial_life_delta,
         NEW.initial_life_reason, NEW.initial_event_id, NEW.last_life_delta, NEW.net_life_delta,
         NEW.life_reason, NEW.correlation_id, NEW.created_datetime, NEW.created_user,
         NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
