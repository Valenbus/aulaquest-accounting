-- =============================================================================
-- V11 (Persona 2): desempate estable por id en el indice de historial de monedas.
-- El plan de Persona 2 exige orden created_datetime DESC, id DESC; el indice de
-- V2 solo cubria (account_id, created_datetime). Reemplaza el indice previo:
-- el nuevo indice tiene al viejo como prefijo, nada se pierde. No toca datos.
-- Nunca se edita una migracion ya aplicada (V2 queda intacta).
-- =============================================================================
ALTER TABLE coins_ledgers
    DROP INDEX idx_coins_ledgers_account_created,
    ADD KEY idx_coins_ledgers_account_created (account_id, created_datetime, id);
