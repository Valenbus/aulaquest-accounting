-- =============================================================================
-- DB-06 (#528): indice de coins_ledgers por tipo de movimiento.
-- Version = timestamp real de creacion (skill migraciones-flyway).
--
-- El listado de ajustes manuales de la organizacion (GET /coin-grants/entries) filtra
-- por movement_type IN ('MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT'), ordena por
-- created_datetime e id y cuenta el total. Ningun indice empezaba por movement_type, asi
-- que cada pagina, y su conteo, recorria todos los asientos de las cuentas de la
-- organizacion. Con este indice lee solo los ajustes manuales; con un solo tipo (el
-- filtro operation) tambien sale ordenado del indice.
--
-- Solo agrega un indice secundario: no cambia filas ni dispara triggers. INPLACE y
-- LOCK=NONE hacen que MySQL lo construya sin frenar las escrituras de los asientos, y
-- que la migracion falle en vez de bloquear la tabla si no pudiera.
-- =============================================================================
ALTER TABLE coins_ledgers
    ADD KEY idx_coins_ledgers_movement_created (movement_type, created_datetime, id),
    ALGORITHM = INPLACE, LOCK = NONE;
