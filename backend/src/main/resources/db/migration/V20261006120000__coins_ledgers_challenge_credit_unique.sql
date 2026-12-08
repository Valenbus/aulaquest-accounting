-- =============================================================================
-- Un intento de desafio acredita monedas una sola vez por cuenta (riesgo R1/R9).
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita V2 ni
-- V9, que ya estan mergeadas: las completa.
-- No toca datos ni tablas de otros modulos.
--
-- La idempotencia del mensaje (processed_events) es por eventId. Si Motor reenvia el
-- mismo intento con otro eventId, el CHALLENGE_CREDIT se escribiria dos veces. La
-- aplicacion lo evita con la cuenta bloqueada (CoinsCreditServiceImpl no escribe un
-- segundo credito para el mismo intento); este indice es la red de seguridad en la base.
--
-- Indice funcional, por cuenta e intento (source_reference_id es el id_attempt de
-- Motor): para cualquier otro movement_type las dos expresiones dan NULL y los NULL no
-- colisionan en un UNIQUE, igual que uq_lives_ledgers_initial_credit. Las
-- COINS_REVERSAL comparten source_reference_id con su original y no chocan.
-- =============================================================================
ALTER TABLE coins_ledgers
    ADD UNIQUE KEY uq_coins_ledgers_challenge_credit
        ((CASE WHEN movement_type = 'CHALLENGE_CREDIT' THEN account_id END),
         (CASE WHEN movement_type = 'CHALLENGE_CREDIT' THEN source_reference_id END));
