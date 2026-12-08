package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.ConsumptionRule;

import java.math.BigDecimal;

/**
 * Snapshot of the purchased item captured from the confirmation event.
 * @param catalogItemId external Market catalog identifier
 * @param itemName denormalized item name
 * @param itemType denormalized item type
 * @param itemEffect denormalized item effect
 * @param applicableChallengeScope scope of the item, required
 * @param orderId purchase or auction reference
 * @param maxCharges usage ceiling, also the initial remaining uses; null in a time based item
 * @param iconShape icon shape chosen by the professor, already checked; null when none
 * @param iconVariant icon color chosen by the professor, already checked; null when none
 * @param consumptionRule when a boost spends a charge, already checked; null when Mercado sends none
 * @param multiplier factor of a boost, already checked; null for any other effect
 * @param usableInExams whether the item also applies to exams, already checked (tpi-market#352)
 */
@SuppressWarnings("PMD.CommentSize")
public record ItemSnapshot(String catalogItemId, String itemName, String itemType, String itemEffect,
                           ApplicableChallengeScope applicableChallengeScope, String orderId, Integer maxCharges,
                           Integer iconShape, String iconVariant,
                           ConsumptionRule consumptionRule, BigDecimal multiplier,
                           boolean usableInExams) {
}
