-- =============================================================================
-- Persona 3 - Entrega B: refuerzos de integridad de lives_ledgers.
-- V3 y V10 ya estan mergeadas: no se editan, se completan con esta migracion.
-- Version = timestamp real de creacion (skill migraciones-flyway). Queda despues de
-- V3/V10 tambien con la renumeracion propuesta en la PR #18 (V20260925110003/110010).
-- No toca datos ni tablas de otros modulos.
--
-- Sin triggers a proposito: la inmutabilidad (sin UPDATE ni DELETE) se garantiza en
-- la aplicacion, igual que en coins_ledgers, para que los dos ledgers queden
-- protegidos con el mismo criterio.
-- =============================================================================

-- 1. Desempate estable del historial: orden fijo created_datetime DESC, id DESC.
--    El indice nuevo tiene al viejo como prefijo (y sigue cubriendo la FK de account_id).
-- 2. Una cuenta tiene como maximo un INITIAL_CREDIT. Indice funcional: para cualquier
--    otro tipo la expresion da NULL y los NULL no colisionan en un UNIQUE, asi que
--    varias compras o varias perdidas de la misma cuenta siguen permitidas.
-- 3. El signo de quantity tiene que ser coherente con el tipo de movimiento, aunque el
--    asiento llegue por SQL nativo y no por las fabricas de la entidad:
--      CHALLENGE_RECOVERY_CREDIT = +1, CHALLENGE_DEDUCT = -1,
--      LIFE_PURCHASE_CREDIT >= 0 (delta aplicado; cero si la cuenta ya estaba al maximo),
--      INITIAL_CREDIT >= 0 (initialLives de PAR-12, que puede ser cero).
--    LIFE_REVERSAL no se restringe: su signo es el opuesto del original y la politica
--    de reversion de vidas es Fase 2.
-- 4. La cuenta parte de cero vidas: en INITIAL_CREDIT el cambio aplicado es igual al
--    resultado (quantity = lives_after).
-- 5. reversion_of_id se usa si y solo si el asiento es una reversion.
ALTER TABLE lives_ledgers
    DROP INDEX idx_lives_ledgers_account_created,
    ADD KEY idx_lives_ledgers_account_created (account_id, created_datetime, id),
    ADD UNIQUE KEY uq_lives_ledgers_initial_credit
        ((CASE WHEN movement_type = 'INITIAL_CREDIT' THEN account_id END)),
    ADD CONSTRAINT chk_lives_ledgers_quantity_sign CHECK (
        (movement_type = 'CHALLENGE_RECOVERY_CREDIT' AND quantity = 1)
        OR (movement_type = 'CHALLENGE_DEDUCT' AND quantity = -1)
        OR (movement_type IN ('LIFE_PURCHASE_CREDIT', 'INITIAL_CREDIT') AND quantity >= 0)
        OR movement_type = 'LIFE_REVERSAL'
    ),
    ADD CONSTRAINT chk_lives_ledgers_initial_quantity CHECK (
        movement_type <> 'INITIAL_CREDIT' OR quantity = lives_after
    ),
    ADD CONSTRAINT chk_lives_ledgers_reversion_link CHECK (
        (movement_type = 'LIFE_REVERSAL') = (reversion_of_id IS NOT NULL)
    );
