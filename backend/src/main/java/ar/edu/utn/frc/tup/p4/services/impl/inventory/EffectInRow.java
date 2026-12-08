package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;

/**
 * An effect occupies one equipment row, independently of its catalog item.
 *
 * @param effect the exact item effect
 * @param row the equipped row
 */
record EffectInRow(String effect, EquipmentRow row) { }
