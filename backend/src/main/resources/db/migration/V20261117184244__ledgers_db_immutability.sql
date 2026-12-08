-- =============================================================================
-- Inmutabilidad y reglas de los ledgers reforzadas en la base.
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita
-- migraciones anteriores: las completa.
--
-- Hasta ahora coins_ledgers y lives_ledgers eran inmutables solo por la
-- aplicacion (entidades @Immutable, repositorios sin update ni delete,
-- LedgerImmutabilityArchTest). docs/accounting-modelo.md pide blindarlas tambien
-- en la base, y persona-3-entrega-b.md pide hacerlo en los dos ledgers a la vez.
--
-- 1. coins_ledgers: CHECK de signo por tipo de movimiento, copia exacta de
--    CoinsLedgerEntryEntity.validateSign: nunca 0, los creditos positivos, los
--    debitos negativos y COINS_REVERSAL en cualquiera de los dos sentidos.
--    Un tipo de movimiento nuevo de monedas se suma a este CHECK en la misma
--    migracion que lo agrega al ENUM: si no, todo insert de ese tipo falla.
-- 2. coins_ledgers: reversion_of_id si y solo si el asiento es COINS_REVERSAL
--    (la entidad exige el original en toda reversion). lives_ledgers ya tiene su
--    CHECK (chk_lives_ledgers_reversion_link) y no cambia: alli una LIFE_REVERSAL
--    puede no tener original (recuperacion que no dejo asiento).
-- 3. Los dos ledgers: una reversion solo puede apuntar a un asiento de su misma
--    cuenta. Un CHECK no puede leer otra fila, por eso va en un trigger
--    BEFORE INSERT. SQLSTATE 23000 para que llegue como violacion de integridad.
-- 4. Los dos ledgers: BEFORE UPDATE rechaza siempre, sin excepciones.
-- 5. Los dos ledgers: BEFORE DELETE rechaza, salvo que la conexion haya
--    prendido la variable de sesion @accounting_ledger_cleanup = 1. Existe solo
--    para que los tests de integracion limpien sus filas (LedgerCleanup, en
--    src/test). El codigo Java de src/main/java nunca la nombra (lo controla
--    LedgerCleanupVariableTest). Frena un error, no a alguien con acceso a la base
--    que la prende a proposito.
--
-- Los ALTER TABLE no disparan triggers, asi que una migracion futura de esquema
-- sigue funcionando. Los CHECK se validan contra las filas existentes: una base
-- con un asiento que ya viola una regla (cargado a mano) hace fallar esta
-- migracion, y hay que revisarlo antes de desplegar: consultas en
-- docs/runbooks/ledgers-precheck-inmutabilidad.md.
--
-- Igual que los triggers de auditoria (V10), crear un trigger con el binlog
-- prendido necesita SUPER o log_bin_trust_function_creators.
-- =============================================================================

ALTER TABLE coins_ledgers
    ADD CONSTRAINT chk_coins_ledgers_amount_sign CHECK (
        (movement_type IN ('CHALLENGE_CREDIT', 'CHALLENGE_ADJUSTMENT_CREDIT', 'CHEST_REWARD_CREDIT',
                           'CHEST_COIN_PRIZE_CREDIT', 'MANUAL_GRANT_CREDIT', 'CASINO_PAYOUT_CREDIT')
            AND amount > 0)
        OR (movement_type IN ('DIRECT_PURCHASE_DEBIT', 'AUCTION_WIN_DEBIT', 'AUCTION_LOSING_BID_DEBIT',
                              'COLLECTIVE_PURCHASE_DEBIT', 'COLLECTIVE_FORFEIT_DEBIT',
                              'CHALLENGE_ADJUSTMENT_DEBIT', 'MANUAL_GRANT_DEBIT', 'CASINO_BUY_IN_DEBIT')
            AND amount < 0)
        OR (movement_type = 'COINS_REVERSAL' AND amount <> 0)
    ),
    ADD CONSTRAINT chk_coins_ledgers_reversion_link CHECK (
        (movement_type = 'COINS_REVERSAL') = (reversion_of_id IS NOT NULL)
    );

-- Si un intento anterior fallo despues del ALTER (por ejemplo, sin SUPER ni
-- log_bin_trust_function_creators), puede haber dejado algun trigger creado: se
-- borran antes para que el reintento no choque con ellos. Los CHECK de arriba no
-- se pueden reintentar asi: ver "Si la migracion ya fallo" en el runbook.
DROP TRIGGER IF EXISTS trg_coins_ledgers_bi;
DROP TRIGGER IF EXISTS trg_coins_ledgers_bu;
DROP TRIGGER IF EXISTS trg_coins_ledgers_bd;
DROP TRIGGER IF EXISTS trg_lives_ledgers_bi;
DROP TRIGGER IF EXISTS trg_lives_ledgers_bu;
DROP TRIGGER IF EXISTS trg_lives_ledgers_bd;

DELIMITER $$

CREATE TRIGGER trg_coins_ledgers_bi BEFORE INSERT ON coins_ledgers
FOR EACH ROW
BEGIN
    IF NEW.reversion_of_id IS NOT NULL
        AND NOT EXISTS (SELECT 1 FROM coins_ledgers
                        WHERE id = NEW.reversion_of_id AND account_id = NEW.account_id) THEN
        SIGNAL SQLSTATE '23000'
            SET MESSAGE_TEXT = 'coins_ledgers: a reversal must point at an entry of the same account';
    END IF;
END$$

CREATE TRIGGER trg_coins_ledgers_bu BEFORE UPDATE ON coins_ledgers
FOR EACH ROW
BEGIN
    SIGNAL SQLSTATE '45000'
        SET MESSAGE_TEXT = 'coins_ledgers is append-only: UPDATE is not allowed';
END$$

CREATE TRIGGER trg_coins_ledgers_bd BEFORE DELETE ON coins_ledgers
FOR EACH ROW
BEGIN
    IF COALESCE(@accounting_ledger_cleanup, 0) <> 1 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'coins_ledgers is append-only: DELETE is not allowed';
    END IF;
END$$

CREATE TRIGGER trg_lives_ledgers_bi BEFORE INSERT ON lives_ledgers
FOR EACH ROW
BEGIN
    IF NEW.reversion_of_id IS NOT NULL
        AND NOT EXISTS (SELECT 1 FROM lives_ledgers
                        WHERE id = NEW.reversion_of_id AND account_id = NEW.account_id) THEN
        SIGNAL SQLSTATE '23000'
            SET MESSAGE_TEXT = 'lives_ledgers: a reversal must point at an entry of the same account';
    END IF;
END$$

CREATE TRIGGER trg_lives_ledgers_bu BEFORE UPDATE ON lives_ledgers
FOR EACH ROW
BEGIN
    SIGNAL SQLSTATE '45000'
        SET MESSAGE_TEXT = 'lives_ledgers is append-only: UPDATE is not allowed';
END$$

CREATE TRIGGER trg_lives_ledgers_bd BEFORE DELETE ON lives_ledgers
FOR EACH ROW
BEGIN
    IF COALESCE(@accounting_ledger_cleanup, 0) <> 1 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'lives_ledgers is append-only: DELETE is not allowed';
    END IF;
END$$

DELIMITER ;
