-- =============================================================================
-- AUDIT_ENTRIES
-- Las lineas de auditoria de negocio (AuditLogger) guardadas como filas, para que un
-- ADMIN las pueda consultar (tpi-accounting B1). Cada linea que sale por el logger
-- accounting.audit tambien queda aca, con los mismos valores ya limpios: la accion, el
-- actor, la cuenta, la referencia, el resultado, el motivo y los detalles en JSON, mas
-- el traceId y el requestId del MDC para ir de la fila a los logs.
--
-- Cuando se escribe (docs/observability/audit.md):
--   - record dentro de una transaccion de escritura: en esa misma transaccion, asi
--     que si el cambio se revierte la fila tambien.
--   - record en una transaccion de solo lectura (las consultas): despues del commit,
--     en una transaccion propia, porque MySQL no deja insertar en una READ ONLY.
--   - recordNow, o sin transaccion: en una transaccion propia, que queda aunque la
--     del llamador se revierta.
--
-- Sin FK a student_accounts, a proposito: la fila de recordNow se escribe en una
-- transaccion aparte mientras la del llamador puede tener la cuenta bloqueada con
-- FOR UPDATE, y la FK pediria un lock compartido sobre esa misma fila (se esperarian
-- entre si hasta el timeout). Ademas una linea puede nombrar una cuenta que no existe
-- (un rechazo de ACCOUNT_NOT_FOUND). account_id queda NULL si la linea no trae una
-- cuenta con forma de UUID; esas filas no salen en la consulta por alumno.
--
-- Append-only: la aplicacion solo inserta. Por eso lleva solo el trigger de INSERT y
-- figura en INSERT_ONLY_TABLES de SchemaConformanceTest.
-- =============================================================================
CREATE TABLE audit_entries (
    id                    CHAR(36)        NOT NULL,
    action                VARCHAR(64)     NOT NULL,
    actor_type            ENUM('USER','SERVICE','SYSTEM') NOT NULL,
    actor                 VARCHAR(200)    NOT NULL,
    actor_role            VARCHAR(200)    NULL,
    account_id            CHAR(36)        NULL,
    reference             VARCHAR(200)    NULL,
    result                ENUM('SUCCESS','REJECTED','DUPLICATE','CRITICAL') NOT NULL,
    reason                VARCHAR(200)    NULL,
    details               JSON            NOT NULL,
    trace_id              VARCHAR(200)    NULL,
    request_id            VARCHAR(200)    NULL,
    created_datetime      DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user          CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user     CHAR(36)        NOT NULL,
    is_active             TINYINT(1)      NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    -- La consulta por alumno: las lineas de una cuenta, de la mas nueva a la mas vieja.
    KEY idx_audit_entries_account_created (account_id, created_datetime)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE audit_entries_audit (
    version               BIGINT AUTO_INCREMENT PRIMARY KEY,
    id                    CHAR(36)        NOT NULL,
    action                VARCHAR(64)     NOT NULL,
    actor_type            ENUM('USER','SERVICE','SYSTEM') NOT NULL,
    actor                 VARCHAR(200)    NOT NULL,
    actor_role            VARCHAR(200)    NULL,
    account_id            CHAR(36)        NULL,
    reference             VARCHAR(200)    NULL,
    result                ENUM('SUCCESS','REJECTED','DUPLICATE','CRITICAL') NOT NULL,
    reason                VARCHAR(200)    NULL,
    details               JSON            NOT NULL,
    trace_id              VARCHAR(200)    NULL,
    request_id            VARCHAR(200)    NULL,
    created_datetime      DATETIME(6)     NOT NULL,
    created_user          CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)     NOT NULL,
    last_updated_user     CHAR(36)        NOT NULL,
    is_active             TINYINT(1)      NOT NULL,
    KEY idx_audit_entries_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

DELIMITER $$

CREATE TRIGGER trg_audit_entries_ai AFTER INSERT ON audit_entries
FOR EACH ROW
BEGIN
    INSERT INTO audit_entries_audit
        (id, action, actor_type, actor, actor_role, account_id, reference, result, reason, details,
         trace_id, request_id, created_datetime, created_user, last_updated_datetime, last_updated_user,
         is_active)
    VALUES
        (NEW.id, NEW.action, NEW.actor_type, NEW.actor, NEW.actor_role, NEW.account_id, NEW.reference,
         NEW.result, NEW.reason, NEW.details, NEW.trace_id, NEW.request_id, NEW.created_datetime,
         NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
