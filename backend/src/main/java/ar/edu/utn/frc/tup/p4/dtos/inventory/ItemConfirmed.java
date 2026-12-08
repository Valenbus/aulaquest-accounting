package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.BoostEffect;
import ar.edu.utn.frc.tup.p4.entity.inventory.ConsumptionRule;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;

/**
 * Payload of an ITEM_CONFIRMED message from Mercado, parsed from the envelope.
 * A field Accounting does not know is ignored, so Mercado can add data to the event
 * without sending every purchase to the DLT.
 * @param studentId external student identifier
 * @param courseCohortId external cohort identifier
 * @param orderId purchase or auction order reference
 * @param catalogItemId external Market catalog identifier
 * @param itemName denormalized item name
 * @param itemType denormalized item type
 * @param itemEffect denormalized item effect
 * @param maxCharges usage ceiling decided by Mercado; null when it does not send one
 * @param applicableChallengeScope scope chosen by the professor (ALL, PRACTICAL_ONLY or
 *                                 THEORETICAL_ONLY), required: absent or null is answered with
 *                                 INVALID_ITEM; an unknown name goes to the DLT
 * @param iconShape icon shape chosen by the professor (tpi-accounting#390), raw: read as a
 *                  JSON node so a value of the wrong type is dropped by {@link ItemIcon}
 *                  instead of sending a paid purchase to the DLT; null when absent
 * @param iconVariant icon color chosen by the professor, raw like {@code iconShape}
 * @param consumptionRule when a boost spends a charge (tpi-accounting#148), raw like
 *                        {@code iconShape}: any value that is not one of the rule names,
 *                        text or not, is answered with INVALID_ITEM instead of the DLT;
 *                        null for shields and when absent
 * @param multiplier factor a boost multiplies by (tpi-accounting#439), raw like
 *                   {@code iconShape}: a boost without a valid factor is answered with
 *                   INVALID_ITEM instead of the DLT; ignored for any other effect
 * @param durationMinutes minutes a time based boost lasts (tpi-accounting#447), raw like
 *                        {@code iconShape}: an item with it and no max_charges is credited with an
 *                        end date; a value that is not a whole number from 1 to
 *                        {@link #MAX_DURATION_MINUTES} is answered with INVALID_ITEM, never the DLT;
 *                        null or absent for an item with charges
 * @param usableInExams whether the item also applies to exams (tpi-market#352), raw like
 *                      {@code iconShape}: it is required and only a JSON boolean is valid;
 *                      absent, null or any other type is answered with INVALID_ITEM, never the DLT.
 *                      {@code true} means "also in exams", never "only in exams"
 */
@SuppressWarnings("PMD.CommentSize")
@JsonIgnoreProperties(ignoreUnknown = true)
public record ItemConfirmed(String studentId, @JsonProperty("course_id") String courseCohortId, String orderId,
                            String catalogItemId, String itemName, String itemType,
                            @JsonProperty("effect") String itemEffect, Integer maxCharges,
                            String applicableChallengeScope, JsonNode iconShape, JsonNode iconVariant,
                            JsonNode consumptionRule, JsonNode multiplier, JsonNode durationMinutes,
                            JsonNode usableInExams) {

    /**
     * Longest duration a time based boost can have, in minutes: one year (365 days), as long
     * as the longest course. It is a business limit, not a technical one: expires_datetime fits
     * far beyond it. Market sets no limit: a longer offer is answered with
     * INVALID_ITEM and Market cancels the order. Change it here only, and tell
     * Market (tpi-accounting#447).
     */
    public static final int MAX_DURATION_MINUTES = 525_600;

    /** Decimals a factor can have, the scale of inventory_items.multiplier. */
    private static final int MULTIPLIER_SCALE = 2;
    /** Largest factor inventory_items.multiplier holds. */
    private static final BigDecimal MULTIPLIER_MAX = new BigDecimal("9999.99");

    /**
     * Whether the message carries a duration: the node is there and is not null.
     * @return true for any value, valid or not
     */
    public boolean durationPresent() {
        return durationMinutes != null && !durationMinutes.isNull();
    }

    /**
     * Whether the item is a time based boost: no max_charges and a duration (valid or not).
     * @return true when it has a duration instead of charges
     */
    public boolean timeBased() {
        return maxCharges == null && durationPresent();
    }

    /**
     * Whether duration_minutes can be stored: absent, null or a whole JSON number from 1 to
     * {@link #MAX_DURATION_MINUTES}.
     * @return false for text, a decimal, zero, a negative, a bigger number, a boolean or an object
     */
    public boolean durationMinutesValid() {
        return !durationPresent() || durationMinutes.isInt()
                && durationMinutes.intValue() >= 1
                && durationMinutes.intValue() <= MAX_DURATION_MINUTES;
    }

    /**
     * The duration to store; the reporting handler already answered an invalid one.
     * @return the minutes, or null when the message has no duration
     * @throws IllegalArgumentException when {@link #durationMinutesValid()} is false
     */
    public Integer validDurationMinutes() {
        if (!durationMinutesValid()) {
            throw new IllegalArgumentException("duration_minutes is not a valid duration");
        }
        return durationPresent() ? durationMinutes.intValue() : null;
    }

    /**
     * Whether usable_in_exams can be stored: Mercado always sends it, as a JSON boolean.
     * @return false when absent, null, text, a number, an object or an array
     */
    public boolean usableInExamsValid() {
        return usableInExams != null && usableInExams.isBoolean();
    }

    /**
     * The flag to store; the reporting handler already answered an invalid one.
     * @return true when the item also applies to exams
     * @throws IllegalArgumentException when {@link #usableInExamsValid()} is false
     */
    public boolean validUsableInExams() {
        if (!usableInExamsValid()) {
            throw new IllegalArgumentException("usable_in_exams is required and must be a boolean");
        }
        return usableInExams.booleanValue();
    }

    /**
     * Whether consumption_rule can be stored: absent, null or exactly a rule name.
     * @return false for any other text and for a number, boolean, object or array
     */
    public boolean consumptionRuleKnown() {
        return consumptionRule == null || consumptionRule.isNull()
                || consumptionRule.isTextual() && ConsumptionRule.isKnown(consumptionRule.textValue());
    }

    /**
     * The rule to store; the reporting handler already answered an unknown one.
     * @return the rule, or null when absent or null
     * @throws IllegalArgumentException when {@link #consumptionRuleKnown()} is false
     */
    public ConsumptionRule knownConsumptionRule() {
        if (!consumptionRuleKnown()) {
            throw new IllegalArgumentException("consumption_rule is not a known rule");
        }
        return consumptionRule == null || consumptionRule.isNull()
                ? null : ConsumptionRule.valueOf(consumptionRule.textValue());
    }

    /**
     * Whether the item can be stored with its factor: only a boost needs one.
     * @return false for a boost whose multiplier is not a valid factor
     */
    public boolean multiplierValid() {
        return !BoostEffect.isBoost(itemEffect) || validFactor(multiplier);
    }

    /**
     * The factor to store; the reporting handler already answered an invalid one.
     * @return the factor with two decimals, or null when the item is not a boost
     * @throws IllegalArgumentException when {@link #multiplierValid()} is false
     */
    public BigDecimal validMultiplier() {
        if (!multiplierValid()) {
            throw new IllegalArgumentException("multiplier is not a valid boost factor");
        }
        return BoostEffect.isBoost(itemEffect)
                ? multiplier.decimalValue().setScale(MULTIPLIER_SCALE) : null;
    }

    // Un numero como 1e400 llega como infinito y decimalValue() lanzaria: sin
    // esta guarda el mensaje iria al DLT. Los ceros finales no cuentan (2.750).
    private static boolean validFactor(JsonNode node) {
        if (node == null || !node.isNumber() || !Double.isFinite(node.doubleValue())) {
            return false;
        }
        BigDecimal factor = node.decimalValue().stripTrailingZeros();
        return factor.compareTo(BigDecimal.ONE) > 0 && factor.scale() <= MULTIPLIER_SCALE
                && factor.compareTo(MULTIPLIER_MAX) <= 0;
    }
}
