-- =============================================================================
-- Persona 3 - Entrega D: una orden de compra de Mercado acredita vidas una sola vez.
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita V3 ni
-- V20260925122321, que ya estan mergeadas: las completa.
-- No toca datos ni tablas de otros modulos.
--
-- La idempotencia del mensaje (processed_events) es por eventId. Si Mercado reenvia
-- la misma orden con otro eventId, el asiento se escribiria dos veces. La aplicacion
-- lo evita con la cuenta bloqueada (no escribe un segundo LIFE_PURCHASE_CREDIT para
-- la misma orden); este indice es la red de seguridad en la base.
--
-- Indice funcional, global por orderId (en Mercado el orderId es unico en todo el
-- sistema): para cualquier otro tipo de movimiento la expresion da NULL y los NULL
-- no colisionan en un UNIQUE, igual que uq_lives_ledgers_initial_credit.
-- =============================================================================
ALTER TABLE lives_ledgers
    ADD UNIQUE KEY uq_lives_ledgers_purchase_order
        ((CASE WHEN movement_type = 'LIFE_PURCHASE_CREDIT' THEN source_reference_id END));
