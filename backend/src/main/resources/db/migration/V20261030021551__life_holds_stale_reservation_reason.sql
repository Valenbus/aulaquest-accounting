-- =============================================================================
-- Motivo de liberacion nuevo de life_holds: STALE_RESERVATION.
-- Lo escribe el job que libera las reservas trabadas cuando Motor confirma que el
-- intento termino y a Accounting no le llego su cierre. No es un cierre del intento.
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita V6 ni
-- V20261007115809, que ya estan mergeadas: las completa.
-- No toca datos ni otras tablas.
--
-- La tabla espejo life_holds_audit lleva el mismo ENUM: si no, el trigger falla al
-- copiar una fila con el valor nuevo y se revierte la liberacion. Los triggers no se
-- recrean: no dependen de los valores del ENUM.
-- =============================================================================

ALTER TABLE life_holds
    MODIFY release_reason ENUM('CHALLENGE_APPROVED','SHIELD_APPLIED','ACCOUNT_DEACTIVATED','CHALLENGE_ABORTED','STALE_RESERVATION') NULL;

ALTER TABLE life_holds_audit
    MODIFY release_reason ENUM('CHALLENGE_APPROVED','SHIELD_APPLIED','ACCOUNT_DEACTIVATED','CHALLENGE_ABORTED','STALE_RESERVATION') NULL;
