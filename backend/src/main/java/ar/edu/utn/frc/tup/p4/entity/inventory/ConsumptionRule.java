package ar.edu.utn.frc.tup.p4.entity.inventory;

/**
 * When a boost listed by Motor spends a charge at the close of an attempt
 * (tpi-accounting#148). Mercado decides it per offer and sends it in
 * ITEM_CONFIRMED; Accounting applies it, as agreed with Motor in
 * tpi-engine-challenge#362. The shield (effect ABSORB_FAILURE) keeps its own
 * rule and never reads this one.
 */
public enum ConsumptionRule {
    /** Spends a charge on every closed attempt, approved or not. */
    ALWAYS_CONSUME,
    /** Spends a charge only when the attempt is approved. */
    CONSUME_ON_PASS_ONLY;

    /**
     * Rule in force for an item: one credited before the rule existed, or one
     * Mercado sends without a rule, behaves as before, so it always spends.
     * @param stored the rule saved with the item, maybe null
     * @return the stored rule, or ALWAYS_CONSUME when there is none
     */
    public static ConsumptionRule orDefault(ConsumptionRule stored) {
        return stored == null ? ALWAYS_CONSUME : stored;
    }

    /**
     * Whether the text is one of the rule names, exactly.
     * @param value text received from Mercado, maybe null
     * @return true for ALWAYS_CONSUME or CONSUME_ON_PASS_ONLY
     */
    public static boolean isKnown(String value) {
        for (ConsumptionRule rule : values()) {
            if (rule.name().equals(value)) {
                return true;
            }
        }
        return false;
    }
}
