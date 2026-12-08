-- =============================================================================
-- CHALLENGE_SETTLEMENTS
-- Registro de los cierres de Motor que Accounting proceso sin rechazo: una fila por
-- cuenta e intento (challenge_id es el id_attempt de Motor), escrita en la misma
-- transaccion del cierre, con la cuenta ya bloqueada. Un segundo cierre del mismo
-- intento (CHALLENGE_COMPLETED o CHALLENGE_ABORTED, con otro eventId) choca con el
-- UNIQUE y se rechaza segun como termino el primero (closure_type).
-- Es un registro de hechos propios: no guarda estados del intento de Motor ni valida
-- que el intento sea del alumno.
--
-- Append-only: la aplicacion solo inserta (INSERT ... ON DUPLICATE KEY UPDATE id = id,
-- que ante un duplicado no cambia nada) y nunca actualiza ni borra. Por eso lleva solo
-- el trigger de INSERT, como coins_ledgers, lives_ledgers y processed_events, y figura
-- en INSERT_ONLY_TABLES de SchemaConformanceTest.
--
-- Sin indice propio para la FK: uq_challenge_settlements_account_challenge empieza por
-- account_id y le sirve a la FK.
-- Sin backfill: los intentos cerrados antes de esta tabla no tienen fila.
-- =============================================================================
CREATE TABLE challenge_settlements (
    id                    CHAR(36)        NOT NULL,
    account_id            CHAR(36)        NOT NULL,
    challenge_id          CHAR(36)        NOT NULL,
    closure_type          ENUM('COMPLETED','ABORTED') NOT NULL,
    challenge_type        ENUM('NORMAL','LLM','LIVES') NULL,
    verdict               ENUM('APPROVED','DISAPPROVE') NULL,
    event_id              CHAR(36)        NOT NULL,
    created_datetime      DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user          CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user     CHAR(36)        NOT NULL,
    is_active             TINYINT(1)      NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    UNIQUE KEY uq_challenge_settlements_account_challenge (account_id, challenge_id),
    CONSTRAINT fk_challenge_settlements_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    -- Una anulacion no trae tipo de desafio ni veredicto; un cierre completado trae los dos.
    CONSTRAINT chk_challenge_settlements_closure_fields CHECK (
        (closure_type = 'COMPLETED' AND challenge_type IS NOT NULL AND verdict IS NOT NULL)
        OR (closure_type = 'ABORTED' AND challenge_type IS NULL AND verdict IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE challenge_settlements_audit (
    version               BIGINT AUTO_INCREMENT PRIMARY KEY,
    id                    CHAR(36)        NOT NULL,
    account_id            CHAR(36)        NOT NULL,
    challenge_id          CHAR(36)        NOT NULL,
    closure_type          ENUM('COMPLETED','ABORTED') NOT NULL,
    challenge_type        ENUM('NORMAL','LLM','LIVES') NULL,
    verdict               ENUM('APPROVED','DISAPPROVE') NULL,
    event_id              CHAR(36)        NOT NULL,
    created_datetime      DATETIME(6)     NOT NULL,
    created_user          CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)     NOT NULL,
    last_updated_user     CHAR(36)        NOT NULL,
    is_active             TINYINT(1)      NOT NULL,
    KEY idx_challenge_settlements_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

DELIMITER $$

CREATE TRIGGER trg_challenge_settlements_ai AFTER INSERT ON challenge_settlements
FOR EACH ROW
BEGIN
    INSERT INTO challenge_settlements_audit
        (id, account_id, challenge_id, closure_type, challenge_type, verdict, event_id, created_datetime,
         created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.challenge_id, NEW.closure_type, NEW.challenge_type, NEW.verdict,
         NEW.event_id, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
