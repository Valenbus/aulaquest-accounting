-- =============================================================================
-- Boost por tiempo (TTL, tpi-accounting#447): el reloj arranca al equiparlo por
-- primera vez, no al acreditarlo.
--
-- Al acreditar un item con duracion, duration_minutes se guarda y expires_datetime
-- nace NULL (no activado todavia). Al equiparlo por primera vez, expires_datetime
-- pasa a now + duration_minutes.
--
-- Se relaja chk_inventory_items_charges_or_duration para admitir que expires_datetime
-- sea NULL en items por tiempo, manteniendo la regla de exclusion mutua (cargas XOR duracion).
-- Las filas existentes mantienen su fecha de vencimiento actual (no se tocan).
-- =============================================================================

ALTER TABLE inventory_items
    DROP CHECK chk_inventory_items_charges_or_duration;

ALTER TABLE inventory_items
    ADD CONSTRAINT chk_inventory_items_charges_or_duration CHECK (
        (max_charges IS NOT NULL AND remaining_uses IS NOT NULL
            AND duration_minutes IS NULL AND expires_datetime IS NULL)
        OR (max_charges IS NULL AND remaining_uses IS NULL
            AND duration_minutes IS NOT NULL AND duration_minutes > 0)
    );
