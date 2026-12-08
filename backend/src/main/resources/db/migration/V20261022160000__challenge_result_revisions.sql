-- =============================================================================
-- CHALLENGE_RESULT_REVISIONS
-- Registro de las rectificaciones de nota de Motor (CHALLENGE_RESULT_RECTIFIED) que
-- Accounting aplico: una fila por cuenta, intento (challenge_id es el id_attempt de
-- Motor) y result_revision, escrita en la misma transaccion del ajuste, con la
-- cuenta ya bloqueada. La ultima revision del intento es la de mayor result_revision.
-- target_coins es el total que Motor dijo que vale el intento; applied_coins es el
-- delta que se asento en coins_ledgers (con signo, 0 si no hubo movimiento).
-- verdict es el veredicto que Accounting tiene aplicado despues de esta revision: con el
-- se decide si la siguiente cambia el veredicto (y entonces mueve monedas) o se descarta.
-- Es un registro de hechos propios: no guarda estados de la nota de Motor.
--
-- Append-only: la aplicacion solo inserta y nunca actualiza ni borra. Por eso lleva
-- solo el trigger de INSERT, como challenge_settlements, y figura en
-- INSERT_ONLY_TABLES de SchemaConformanceTest.
--
-- Sin indice propio para la FK ni para buscar la ultima revision:
-- uq_challenge_result_revisions_attempt empieza por account_id y challenge_id.
-- Sin backfill: los intentos liquidados antes de esta tabla no tienen fila.
-- =============================================================================
CREATE TABLE challenge_result_revisions (
    id                    CHAR(36)        NOT NULL,
    account_id            CHAR(36)        NOT NULL,
    challenge_id          CHAR(36)        NOT NULL,
    result_revision       INT             NOT NULL,
    target_coins          DECIMAL(12,2)   NOT NULL,
    applied_coins         DECIMAL(12,2)   NOT NULL,
    verdict               ENUM('APPROVED','DISAPPROVE') NOT NULL,
    event_id              CHAR(36)        NOT NULL,
    created_datetime      DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user          CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user     CHAR(36)        NOT NULL,
    is_active             TINYINT(1)      NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    UNIQUE KEY uq_challenge_result_revisions_attempt (account_id, challenge_id, result_revision),
    CONSTRAINT fk_challenge_result_revisions_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_challenge_result_revisions_values CHECK (result_revision >= 1 AND target_coins >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE challenge_result_revisions_audit (
    version               BIGINT AUTO_INCREMENT PRIMARY KEY,
    id                    CHAR(36)        NOT NULL,
    account_id            CHAR(36)        NOT NULL,
    challenge_id          CHAR(36)        NOT NULL,
    result_revision       INT             NOT NULL,
    target_coins          DECIMAL(12,2)   NOT NULL,
    applied_coins         DECIMAL(12,2)   NOT NULL,
    verdict               ENUM('APPROVED','DISAPPROVE') NOT NULL,
    event_id              CHAR(36)        NOT NULL,
    created_datetime      DATETIME(6)     NOT NULL,
    created_user          CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)     NOT NULL,
    last_updated_user     CHAR(36)        NOT NULL,
    is_active             TINYINT(1)      NOT NULL,
    KEY idx_challenge_result_revisions_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

DELIMITER $$

CREATE TRIGGER trg_challenge_result_revisions_ai AFTER INSERT ON challenge_result_revisions
FOR EACH ROW
BEGIN
    INSERT INTO challenge_result_revisions_audit
        (id, account_id, challenge_id, result_revision, target_coins, applied_coins, verdict, event_id,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.challenge_id, NEW.result_revision, NEW.target_coins,
         NEW.applied_coins, NEW.verdict, NEW.event_id, NEW.created_datetime, NEW.created_user,
         NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
