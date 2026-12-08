-- =============================================================================
-- Actor de servicio en las reversiones de monedas (issue #435).
-- Version = timestamp real de creacion (skill migraciones-flyway). Completa el
-- ENUM de V2 y V9 sin editarlas; el valor nuevo va al final, asi MySQL no
-- reescribe filas. La tabla espejo lleva el mismo ENUM: si no, el trigger de
-- V10 falla y se revierte el asiento.
--
-- La devolucion de una compra confirmada sin entrega (PURCHASE_REFUND_REQUESTED)
-- la pide Mercado, sin una persona detras: el asiento COINS_REVERSAL guarda el
-- rol SERVICE y el id fijo de SystemActor. El CHECK de actor no cambia: una
-- reversion sigue exigiendo actor y rol.
-- =============================================================================
ALTER TABLE coins_ledgers
    MODIFY performed_by_actor_role ENUM('ADMIN','GESTOR','PROFESSOR','STUDENT','SERVICE') NULL;

ALTER TABLE coins_ledgers_audit
    MODIFY performed_by_actor_role ENUM('ADMIN','GESTOR','PROFESSOR','STUDENT','SERVICE') NULL;
