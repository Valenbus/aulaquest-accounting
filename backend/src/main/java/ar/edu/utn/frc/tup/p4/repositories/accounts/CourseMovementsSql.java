package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CoinsAmountFilter;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CoinsDirection;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsQuery;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.MovementGrouping;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.MovementResource;
import ar.edu.utn.frc.tup.p4.shared.TransactionPhase;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import jakarta.persistence.Query;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * SQL of the movements of a cohort, for {@link JpaCourseMovementsRepository}: the union of the two
 * ledgers and the item history, each row with the key of its transaction (tpi-accounting#456), the
 * page by entry, the page of whole transactions and their counts. Only literals and integers are
 * written into the text; every value of the request is a bound parameter.
 */
// Small static functions of one SQL, without state: the cohesion metric of GodClass does not apply.
@SuppressWarnings("PMD.GodClass")
final class CourseMovementsSql {
    private static final String COHORT = "cohort";
    private static final String ORGANIZATION = "organization";
    private static final String STUDENTS = "students";
    private static final String PEOPLE = "people";
    /** Who performed a coins or lives entry; an item movement has no person, so it never matches. */
    private static final String PERFORMED_BY = "e.performed_by_actor_id IN (:" + PEOPLE + ")";
    private static final String FROM = "from";
    private static final String TO = "to";
    private static final String UNION_ALL = " UNION ALL ";
    private static final String AND = " AND ";
    private static final String LISTED_ITEMS = "listedItems";
    private static final String MIN_AMOUNT = "minAmount";
    private static final String MAX_AMOUNT = "maxAmount";
    /** Prefix of the key of an entry that joins nothing: the entry id makes it a transaction alone. */
    private static final String STANDALONE_PREFIX = phaseName(TransactionPhase.STANDALONE) + ":";
    /** Guessed capacity of the SQL of one branch. */
    private static final int BRANCH_CAPACITY = 640;
    /** Item kinds of the student item history: reservations, releases and closures that spent nothing are not. */
    private static final List<String> LISTED_ITEM_MOVEMENTS = List.of(ItemTransitionType.ACQUIRED.name(),
            ItemTransitionType.REVOKED.name(), ItemTransitionType.CHARGE_RESTORED.name(),
            ItemTransitionType.RECTIFICATION_SPENT.name(), ItemTransitionType.RECTIFICATION_RESTORED.name());
    /** Phase of each coins movement, in SQL, from the enum: the one source of the phases. */
    private static final String COINS_PHASE = phaseCase("e.movement_type", CoinMovementType.values(),
            CoinMovementType::transactionPhase);
    /** Phase of each lives movement, in SQL. */
    private static final String LIVES_PHASE = phaseCase("e.movement_type", LifeMovementType.values(),
            LifeMovementType::transactionPhase);
    /** Phase of each item transition, in SQL. */
    private static final String ITEMS_PHASE = phaseCase("e.transition_type", ItemTransitionType.values(),
            ItemTransitionType::transactionPhase);
    /** An acquired or revoked item names its order; every other transition, its attempt. */
    private static final String ITEMS_REFERENCE = "CASE WHEN e.transition_type IN ('"
            + ItemTransitionType.ACQUIRED.name() + "', '" + ItemTransitionType.REVOKED.name()
            + "') THEN i.order_id ELSE e.challenge_id END";
    /** Key of the transaction of a row of the union; the same text as the front's transaction ref. */
    private static final String TRANSACTION_KEY = "CASE WHEN u.phase IS NULL OR u.reference IS NULL OR u.phase = '"
            + phaseName(TransactionPhase.STANDALONE) + "' THEN CONCAT('" + STANDALONE_PREFIX + "', u.id)"
            + " WHEN u.phase = '" + phaseName(TransactionPhase.FIX) + "' THEN CONCAT(u.phase, ':', LOWER(u.reference),"
            + " COALESCE(CONCAT(':', u.revision), ''))"
            + " ELSE CONCAT(u.phase, ':', LOWER(u.reference)) END";
    /** Order of the transactions of a page: newest first entry, then a fixed tie-break. */
    private static final String TRANSACTION_ORDER = "anchor DESC, account_id DESC, tx_key DESC";

    private CourseMovementsSql() {
    }

    /**
     * Page of entries, newest first.
     * @param query paging is applied by the caller
     * @return the SQL, or empty when no ledger can match
     */
    static String entryPage(CourseMovementsQuery query) {
        String union = union(query);
        return union.isEmpty() ? "" : "SELECT m.resource, m.id, m.student_id, m.tx_key FROM (" + keyed(union)
                + ") m ORDER BY m.created_datetime DESC, m.id DESC";
    }

    /**
     * Page of whole transactions: the transactions of the page, then every entry of each one, newest
     * transaction first and, inside it, newest entry first.
     * @param query the query, by transaction
     * @param offset first transaction of the page; the size and offset are integers, never text
     * @return the SQL
     */
    static String transactionPage(CourseMovementsQuery query, int offset) {
        String page = transactions(query) + " ORDER BY " + TRANSACTION_ORDER + " LIMIT " + query.size()
                + " OFFSET " + offset;
        return "SELECT m.resource, m.id, m.student_id, m.tx_key FROM (" + keyed(groupedUnion(query)) + ") m JOIN ("
                + page + ") p ON p.account_id = m.account_id AND p.tx_key = m.tx_key"
                + " ORDER BY p.anchor DESC, p.account_id DESC, p.tx_key DESC, m.created_datetime DESC, m.id DESC";
    }

    /**
     * Count of what a page of the query pages through: entries or transactions.
     * @param query the query
     * @return the SQL, or empty when, by entry, no ledger can match
     */
    static String count(CourseMovementsQuery query) {
        if (query.grouping() == MovementGrouping.TRANSACTION) {
            return "SELECT COUNT(*) FROM (" + transactions(query) + ") t";
        }
        String union = union(query);
        return union.isEmpty() ? "" : "SELECT COUNT(*) FROM (" + union + ") m";
    }

    /**
     * Whether a transaction key is the one of an entry that joins nothing.
     * @param key the transaction key of a row
     * @return true for a standalone entry
     */
    static boolean isStandalone(String key) {
        return key.startsWith(STANDALONE_PREFIX);
    }

    // One row per transaction with an entry that matches the filters, dated by its first entry,
    // which must be inside the window.
    private static String transactions(CourseMovementsQuery query) {
        StringBuilder sql = new StringBuilder(BRANCH_CAPACITY)
                .append("SELECT g.account_id AS account_id, g.tx_key AS tx_key, MIN(g.created_datetime) AS anchor FROM (")
                .append(keyed(groupedUnion(query)))
                .append(") g GROUP BY g.account_id, g.tx_key HAVING SUM(g.matches) > 0");
        CoinsAmountFilter coins = query.coins();
        if (coins.isActive()) {
            // D1: the net coins of the whole transaction; a transaction without coins has no amount.
            sql.append(" AND SUM(g.has_coins) > 0");
            appendAmountConditions(sql, "SUM(g.coins_amount)", coins);
        }
        if (query.from() != null) {
            sql.append(" AND MIN(g.created_datetime) >= :from");
        }
        if (query.to() != null) {
            sql.append(" AND MIN(g.created_datetime) < :to");
        }
        return sql.toString();
    }

    // The rows of the union plus the key of their transaction.
    private static String keyed(String union) {
        return "SELECT u.*, " + TRANSACTION_KEY + " AS tx_key FROM (" + union + ") u";
    }

    // By entry: one branch per ledger that can match, filtered by type and window; empty when no
    // ledger can.
    private static String union(CourseMovementsQuery query) {
        List<String> branches = new ArrayList<>();
        for (MovementResource resource : MovementResource.values()) {
            if (listedByEntry(resource, query)) {
                branches.add(branch(resource, query, false));
            }
        }
        return String.join(UNION_ALL, branches);
    }

    // By entry, a ledger is read when it can match; with a coins filter, only the coins ledger can.
    private static boolean listedByEntry(MovementResource resource, CourseMovementsQuery query) {
        return query.includes(resource) && (!query.coins().isActive() || resource == MovementResource.COINS);
    }

    // Whether the SQL of the query has the branch of the ledger: every one by transaction.
    private static boolean hasBranch(MovementResource resource, CourseMovementsQuery query) {
        return query.grouping() == MovementGrouping.TRANSACTION || listedByEntry(resource, query);
    }

    // The side and the bounds of a coins amount, appended as AND conditions.
    private static void appendAmountConditions(StringBuilder sql, String amount, CoinsAmountFilter coins) {
        if (coins.direction() == CoinsDirection.CREDIT) {
            sql.append(AND).append(amount).append(" > 0");
        } else if (coins.direction() == CoinsDirection.DEBIT) {
            sql.append(AND).append(amount).append(" < 0");
        }
        if (coins.minAmount() != null) {
            sql.append(" AND ABS(").append(amount).append(") >= :").append(MIN_AMOUNT);
        }
        if (coins.maxAmount() != null) {
            sql.append(" AND ABS(").append(amount).append(") <= :").append(MAX_AMOUNT);
        }
    }

    // By transaction: every ledger, every type and no window, because a transaction is listed
    // whole; each row says whether it matches the filters.
    private static String groupedUnion(CourseMovementsQuery query) {
        List<String> branches = new ArrayList<>();
        for (MovementResource resource : MovementResource.values()) {
            branches.add(branch(resource, query, true));
        }
        return String.join(UNION_ALL, branches);
    }

    private static String branch(MovementResource resource, CourseMovementsQuery query, boolean whole) {
        String typeColumn = resource == MovementResource.ITEMS ? "e.transition_type" : "e.movement_type";
        String typeCondition = typeColumn + " IN (:" + typeParameter(resource) + ")";
        boolean typed = query.filtersTypes(resource);
        boolean coins = resource == MovementResource.COINS;
        StringBuilder sql = new StringBuilder(BRANCH_CAPACITY)
                .append("SELECT '").append(resource.name()).append("' AS resource, e.id AS id,"
                        + " a.id AS account_id, a.student_id AS student_id, e.created_datetime AS created_datetime, ")
                .append(phaseOf(resource)).append(" AS phase, ")
                .append(referenceOf(resource)).append(" AS reference, e.result_revision AS revision, ")
                .append(coins ? "e.amount" : "0").append(" AS coins_amount, ")
                .append(coins ? "1" : "0").append(" AS has_coins, ")
                .append(matches(resource, query, typed, typeCondition)).append(" AS matches FROM ")
                .append(tableOf(resource)).append(" e JOIN student_accounts a ON a.id = e.account_id");
        if (resource == MovementResource.ITEMS) {
            sql.append(" JOIN inventory_items i ON i.id = e.item_id");
        }
        sql.append(" WHERE a.course_cohort_id = :cohort");
        if (OrganizationContext.current().isPresent()) {
            sql.append(" AND a.organization_id = :organization");
        }
        if (!query.studentIds().isEmpty()) {
            sql.append(" AND a.student_id IN (:students)");
        }
        if (!whole) {
            appendEntryFilters(sql, query, typed ? typeCondition : null, coins);
        }
        if (resource == MovementResource.ITEMS) {
            sql.append(AND + "(e.transition_type IN (:").append(LISTED_ITEMS)
                    .append(") OR (e.transition_type = 'RESOLVED' AND e.charge_spent = TRUE))");
        }
        return sql.toString();
    }

    // By entry, the filters go in the WHERE of each branch; by transaction, matches() and the
    // HAVING apply them to the whole transaction instead.
    private static void appendEntryFilters(StringBuilder sql, CourseMovementsQuery query, String typeCondition,
                                           boolean coins) {
        if (typeCondition != null) {
            sql.append(AND).append(typeCondition);
        }
        // Only the coins and lives branches get here with it: the query never includes items then.
        if (!query.requestedBy().isEmpty()) {
            sql.append(AND).append(PERFORMED_BY);
        }
        // Only the coins branch gets here with it: listedByEntry leaves the others out.
        if (coins && query.coins().isActive()) {
            appendAmountConditions(sql, "e.amount", query.coins());
        }
        if (query.from() != null) {
            sql.append(" AND e.created_datetime >= :from");
        }
        if (query.to() != null) {
            sql.append(" AND e.created_datetime < :to");
        }
    }

    // 1 when the row passes the resource, type and performer filters; by entry the WHERE already did it.
    private static String matches(MovementResource resource, CourseMovementsQuery query, boolean typed,
                                  String typeCondition) {
        if (!query.includes(resource)) {
            return "0";
        }
        List<String> conditions = new ArrayList<>();
        if (typed) {
            conditions.add(typeCondition);
        }
        if (!query.requestedBy().isEmpty()) {
            conditions.add(PERFORMED_BY);
        }
        return conditions.isEmpty() ? "1" : "(" + String.join(AND, conditions) + ")";
    }

    private static boolean namesPeople(MovementResource resource, CourseMovementsQuery query) {
        return query.includes(resource) && hasBranch(resource, query);
    }

    private static String tableOf(MovementResource resource) {
        return switch (resource) {
            case COINS -> "coins_ledgers";
            case LIVES -> "lives_ledgers";
            case ITEMS -> "inventory_item_transitions";
        };
    }

    private static String phaseOf(MovementResource resource) {
        return switch (resource) {
            case COINS -> COINS_PHASE;
            case LIVES -> LIVES_PHASE;
            case ITEMS -> ITEMS_PHASE;
        };
    }

    private static String referenceOf(MovementResource resource) {
        return resource == MovementResource.ITEMS ? ITEMS_REFERENCE : "e.source_reference_id";
    }

    private static String typeParameter(MovementResource resource) {
        return switch (resource) {
            case COINS -> "coinTypes";
            case LIVES -> "lifeTypes";
            case ITEMS -> "itemTypes";
        };
    }

    private static <T extends Enum<T>> String phaseCase(String column, T[] types,
                                                        Function<T, TransactionPhase> phase) {
        StringBuilder sql = new StringBuilder(BRANCH_CAPACITY).append("CASE ").append(column);
        for (T type : types) {
            sql.append(" WHEN '").append(type.name()).append("' THEN '").append(phaseName(phase.apply(type)))
                    .append('\'');
        }
        return sql.append(" END").toString();
    }

    private static String phaseName(TransactionPhase phase) {
        return phase.name().toLowerCase(Locale.ROOT);
    }

    /**
     * Binds the parameters the SQL of the query names.
     * @param nativeQuery the query built from this class
     * @param cohortId external cohort identity
     * @param query the query
     * @return the same query, bound
     */
    static Query bind(Query nativeQuery, String cohortId, CourseMovementsQuery query) {
        nativeQuery.setParameter(COHORT, cohortId);
        OrganizationContext.current().ifPresent(organization -> nativeQuery.setParameter(ORGANIZATION, organization));
        if (!query.studentIds().isEmpty()) {
            nativeQuery.setParameter(STUDENTS, query.studentIds());
        }
        // Named only by a coins or lives branch the SQL has and the query includes.
        if (!query.requestedBy().isEmpty() && (namesPeople(MovementResource.COINS, query)
                || namesPeople(MovementResource.LIVES, query))) {
            nativeQuery.setParameter(PEOPLE, query.requestedBy());
        }
        for (MovementResource resource : MovementResource.values()) {
            if (query.includes(resource) && query.filtersTypes(resource) && hasBranch(resource, query)) {
                nativeQuery.setParameter(typeParameter(resource), query.typesOf(resource));
            }
        }
        if (hasBranch(MovementResource.ITEMS, query)) {
            nativeQuery.setParameter(LISTED_ITEMS, LISTED_ITEM_MOVEMENTS);
        }
        if (query.coins().minAmount() != null) {
            nativeQuery.setParameter(MIN_AMOUNT, query.coins().minAmount());
        }
        if (query.coins().maxAmount() != null) {
            nativeQuery.setParameter(MAX_AMOUNT, query.coins().maxAmount());
        }
        // The JVM zone, not UTC: the same binding the rows are written with, so both reach the UTC
        // session alike (aNarrowWindowFindsTheEntryOfEachLedgerOnAnyJvmZone fails with ZoneOffset.UTC).
        if (query.from() != null) {
            nativeQuery.setParameter(FROM, LocalDateTime.ofInstant(query.from(), ZoneId.systemDefault()));
        }
        if (query.to() != null) {
            nativeQuery.setParameter(TO, LocalDateTime.ofInstant(query.to(), ZoneId.systemDefault()));
        }
        return nativeQuery;
    }
}
