package ar.edu.utn.frc.tup.p4.services.catalog;

import ar.edu.utn.frc.tup.p4.dtos.catalog.ParameterCatalogEntry;
import ar.edu.utn.frc.tup.p4.dtos.catalog.ParameterCatalogEntry.IntegerRules;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parameters Accounting declares to Backoffice: the three hold TTLs agreed in
 * tpi-accounting#375, READY since version 3 (the hold services read them from the
 * parameter cache). PAR-12 is not re-declared (Backoffice owns it). Raise
 * CATALOG_VERSION whenever the list changes: the guard test fails otherwise.
 * Every parameter has scope ORGANIZATION since version 5.
 */
public final class ParameterCatalog {

    /** Owner code agreed with Backoffice (V55); it is also the Kafka record key. */
    public static final String OWNER_MICROSERVICE = "T08_ACCOUNTING";

    /** Bumped by hand every time the declared list changes. */
    public static final long CATALOG_VERSION = 5L;

    /** Lifetime of a direct purchase hold. */
    public static final String DIRECT_PURCHASE_TTL_KEY = "t08.holds.direct_purchase_ttl_seconds";
    /** Cap of the lifetime of an auction bid hold. */
    public static final String AUCTION_MAX_TTL_KEY = "t08.holds.auction_max_ttl_seconds";
    /** Cap of the lifetime of a collective goal hold. */
    public static final String COLLECTIVE_MAX_TTL_KEY = "t08.holds.collective_max_ttl_seconds";

    /** Limit of coins moved by hand, per student and adjustment. */
    public static final String COIN_GRANT_MAX_AMOUNT_KEY = "t08.coin_grants.max_amount";
    /** Until an administrator sets one: no limit in practice. */
    public static final long COIN_GRANT_MAX_AMOUNT_DEFAULT = 1_000_000L;

    /** Parameters Accounting offers; hold defaults mirror application.properties. */
    private static final List<ParameterCatalogEntry> PARAMETERS = List.of(
            system(DIRECT_PURCHASE_TTL_KEY, "TTL de la compra directa",
                    "Segundos que vive la reserva de monedas de una compra directa antes de vencer",
                    300, new IntegerRules(60, 86_400)),
            system(AUCTION_MAX_TTL_KEY, "TTL maximo de una subasta",
                    "Tope en segundos del vencimiento de la reserva de una puja de subasta",
                    1_382_400, new IntegerRules(300, 2_592_000)),
            system(COLLECTIVE_MAX_TTL_KEY, "TTL maximo de una meta colectiva",
                    "Tope en segundos del vencimiento de la reserva de una compra colectiva",
                    5_443_200, new IntegerRules(300, 7_776_000)),
            system(COIN_GRANT_MAX_AMOUNT_KEY, "Tope de monedas por ajuste",
                    "Maximo de monedas que una persona puede acreditar o descontar a cada alumno en un ajuste manual",
                    COIN_GRANT_MAX_AMOUNT_DEFAULT, new IntegerRules(1, COIN_GRANT_MAX_AMOUNT_DEFAULT)));

    /** One value per organization; a PLATFORM one would apply to all of them. */
    private static final String ORGANIZATION_SCOPE = "ORGANIZATION";
    /** Prefix of every key Accounting declares. */
    private static final String KEY_PREFIX = "t08.";
    /** Characters Backoffice accepts in a key. */
    private static final Pattern KEY_FORMAT = Pattern.compile("^[a-zA-Z0-9_.-]+$");
    /** Database limit of param_key. */
    private static final int MAX_KEY = 50;
    /** Limit of name. */
    private static final int MAX_NAME = 100;
    /** Limit of description. */
    private static final int MAX_DESCRIPTION = 500;
    /** Limit of entries per snapshot. */
    private static final int MAX_ENTRIES = 100;

    private ParameterCatalog() {
    }

    /**
     * Returns the complete declared list.
     * @return the parameters, in a stable order
     */
    public static List<ParameterCatalogEntry> declared() {
        return PARAMETERS;
    }

    /**
     * Rules of a declared key, the same Backoffice checks before saving a value.
     * @param key parameter key
     * @return its min and max, or empty when Accounting does not declare the key
     */
    public static Optional<IntegerRules> rulesOf(String key) {
        return PARAMETERS.stream()
                .filter(entry -> entry.paramKey().equals(key))
                .map(ParameterCatalogEntry::validationRules)
                .findFirst();
    }

    /**
     * Checks a list against the rules Backoffice enforces: key prefix and
     * format (PAR-/SYS- reserved), lengths, uniqueness, default in range, and
     * the ORGANIZATION scope that every Accounting parameter has.
     * @param entries list to check
     * @return one line per violation, empty when the list is valid
     */
    public static List<String> problemsOf(List<ParameterCatalogEntry> entries) {
        List<String> problems = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (entries.size() > MAX_ENTRIES) {
            problems.add("more than " + MAX_ENTRIES + " entries");
        }
        for (ParameterCatalogEntry entry : entries) {
            if (!seen.add(entry.paramKey())) {
                problems.add(entry.paramKey() + ": duplicated");
            }
            problems.addAll(problemsOf(entry));
        }
        return problems;
    }

    private static List<String> problemsOf(ParameterCatalogEntry entry) {
        List<String> problems = new ArrayList<>();
        String key = entry.paramKey();
        if (!key.startsWith(KEY_PREFIX)) {
            problems.add(key + ": must start with " + KEY_PREFIX + " (PAR- and SYS- are reserved)");
        }
        if (key.length() > MAX_KEY || !KEY_FORMAT.matcher(key).matches()) {
            problems.add(key + ": invalid format or longer than " + MAX_KEY);
        }
        if (entry.name().length() > MAX_NAME || entry.description().length() > MAX_DESCRIPTION) {
            problems.add(key + ": name or description too long");
        }
        if (!ORGANIZATION_SCOPE.equals(entry.scope())) {
            problems.add(key + ": scope must be " + ORGANIZATION_SCOPE + " (a PLATFORM value applies to every organization)");
        }
        if (!defaultInRange(entry)) {
            problems.add(key + ": default outside its own min/max");
        }
        return problems;
    }

    private static boolean defaultInRange(ParameterCatalogEntry entry) {
        if (entry.defaultValue() instanceof Number number && entry.validationRules() != null) {
            long value = number.longValue();
            return value >= entry.validationRules().min() && value <= entry.validationRules().max();
        }
        return true;
    }

    private static ParameterCatalogEntry system(String key, String name, String description, long defaultValue,
                                              IntegerRules rules) {
        return new ParameterCatalogEntry(key, name, description, "SYSTEM", ORGANIZATION_SCOPE, "INTEGER",
                defaultValue, rules,
                "READY");
    }
}
