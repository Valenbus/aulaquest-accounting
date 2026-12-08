-- =============================================================================
-- Tipos de debito de la meta colectiva en coins_ledgers (G12-HU101).
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita V2 ni
-- V9, que ya estan mergeadas: las completa.
-- No toca datos ni tablas de otros modulos.
--
-- COLLECTIVE_PURCHASE_DEBIT: la meta se cumplio y se cobra el aporte.
-- COLLECTIVE_FORFEIT_DEBIT: la meta fallo y el profesor configuro que las monedas
-- se pierden. Son dos hechos economicos distintos y el historial del alumno los
-- tiene que poder separar. Los dos son debitos (monto negativo).
--
-- La tabla espejo coins_ledgers_audit lleva el mismo ENUM: si no, el trigger de
-- V10 falla al copiar una fila con el valor nuevo y se revierte el asiento. Los
-- triggers no se recrean: copian la columna por nombre.
--
-- Los valores nuevos van al final del ENUM, asi MySQL no reescribe las filas
-- existentes. chk_coins_ledgers_reversal_actor no cambia: exige actor nulo para
-- todo movimiento que no sea COINS_REVERSAL, y los dos tipos nuevos lo cumplen.
-- =============================================================================
ALTER TABLE coins_ledgers
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT') NOT NULL;

ALTER TABLE coins_ledgers_audit
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT') NOT NULL;
