package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyItemsSummary;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.repositories.AnalyticQueries;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * JPA implementation over student_accounts, coins_ledgers, lives_ledgers and inventory_items. Only reads
 * aggregates: it never loads an entity, so it cannot write or lock anything. The organization
 * totals are the same queries with the organization of the work instead of the cohort condition;
 * a cohort read also keeps to that organization when one is open, like the account lookups.
 */
@Repository
@RequiredArgsConstructor
public class JpaCourseEconomyRepository implements CourseEconomyRepository {
    private static final String COHORT = "cohort";
    private static final String ACCOUNT = "account";
    private static final String FROM = "from";
    private static final String TO = "to";
    private static final String EARNINGS = "earnings";
    private static final String DEBITS = "debits";
    private static final String LOSSES = "losses";
    private static final String UNDOS = "undos";
    private static final String REVERSAL = "reversal";
    private static final String ORGANIZATION = "organization";
    private static final String IN_ORGANIZATION = " and a.organizationId = :" + ORGANIZATION;
    private static final String COHORT_ACCOUNTS = " where e.accountId in (select a.id from StudentAccountEntity a"
            + " where a.courseCohortId = :cohort";
    private static final String ORGANIZATION_ACCOUNTS = " where e.accountId in (select a.id"
            + " from StudentAccountEntity a where a.organizationId = :" + ORGANIZATION + ")";
    private static final String SELECT = "select ";
    private static final String DAY = "cast(e.createdDatetime as LocalDate)";
    private static final String PER_DAY = " group by " + DAY + " order by " + DAY;
    // Columns of sumAccounts, in select order.
    private static final int ACCOUNTS_TOTAL = 0;
    private static final int ACCOUNTS_ACTIVE = 1;
    private static final int ACCOUNTS_BALANCE = 2;
    private static final int ACCOUNTS_RESERVED = 3;
    private static final int ACCOUNTS_ACTIVE_BALANCE = 4;
    private static final int ACCOUNTS_WITHOUT_LIVES = 5;
    private static final int ACCOUNTS_ACTIVE_LIVES = 6;
    private static final int ACCOUNTS_COHORTS = 7;
    private static final String ACCOUNTS_SUMS = "count(a),"
            + " sum(case when a.active = true then 1 else 0 end),"
            + " sum(a.totalBalance), sum(a.reservedBalance),"
            + " sum(case when a.active = true then a.totalBalance end),"
            + " sum(case when a.active = true and a.currentLives = 0 then 1 else 0 end),"
            + " sum(case when a.active = true then a.currentLives else 0 end)";
    private static final String ACCOUNTS_FROM = " from StudentAccountEntity a";

    /**
     * What was earned: the challenge credit, the two adjustments of a rectified result, signed, the
     * chest rewards (the minigame's and the store's), the legacy casino payout (#503, historical
     * rows only: the casino feature was removed) and the two manual grants, signed. An adjustment or
     * manual debit corrects what was earned, it is not spending.
     * Every type belongs here or in COIN_DEBITS: the two columns add up to the sum of every amount
     * (COINS_SUMS).
     */
    static final List<CoinMovementType> COIN_EARNINGS = List.of(CoinMovementType.CHALLENGE_CREDIT,
            CoinMovementType.CHALLENGE_BONUS_CREDIT, CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT,
            CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT, CoinMovementType.CHEST_REWARD_CREDIT, CoinMovementType.CHEST_COIN_PRIZE_CREDIT,
            CoinMovementType.CASINO_PAYOUT_CREDIT, CoinMovementType.MANUAL_GRANT_CREDIT,
            CoinMovementType.MANUAL_GRANT_DEBIT);

    /**
     * The six coins debits: purchases, a losing bid of an auction where losing bids pay, the two
     * collective-goal outcomes and the legacy casino buy-in (#503, historical rows only: the
     * casino feature was removed).
     */
    static final List<CoinMovementType> COIN_DEBITS = List.of(CoinMovementType.DIRECT_PURCHASE_DEBIT,
            CoinMovementType.AUCTION_WIN_DEBIT, CoinMovementType.AUCTION_LOSING_BID_DEBIT,
            CoinMovementType.COLLECTIVE_PURCHASE_DEBIT, CoinMovementType.COLLECTIVE_FORFEIT_DEBIT,
            CoinMovementType.CASINO_BUY_IN_DEBIT);

    // A reversal counts on the side of the entry it reverses: a reversed credit is negative and
    // lowers earned, a reversed debit is positive and lowers spent. The sum of both columns is
    // the sum of every amount, the same base as the coins reconciliation.
    private static final String COINS_SUMS = "sum(case when e.movementType in :earnings"
            + " or o.movementType in :earnings then e.amount end), sum(case when e.movementType in :debits"
            + " or o.movementType in :debits then -e.amount end)";
    private static final String COINS_FROM = " from CoinsLedgerEntryEntity e"
            + " left join CoinsLedgerEntryEntity o on o.id = e.reversionOfId";

    /** Entries that cost the student a life: the closure and a rectification to disapproved. */
    static final List<LifeMovementType> LIFE_LOSSES = List.of(LifeMovementType.CHALLENGE_DEDUCT,
            LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_DEBIT);

    /** Entries that undo a loss: a rectification back to approved (a reversal of a loss also does). */
    static final List<LifeMovementType> LIFE_LOSS_UNDOS = List.of(LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_CREDIT);

    /** Entries that never count as a loss: the credits and the adjustments of a recovery. */
    static final List<LifeMovementType> LIFE_NOT_LOSSES = List.of(LifeMovementType.CHALLENGE_RECOVERY_CREDIT,
            LifeMovementType.LIFE_PURCHASE_CREDIT, LifeMovementType.INITIAL_CREDIT,
            LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT, LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT);

    // Same rule as the lives reconciliation (JpaLivesLedgerRepository.reconciliationSums): a loss
    // counts 1 and is undone by 1, never by the quantity of the entry, which is 0 at the maximum or
    // with no lives left.
    private static final String LIVES_SUMS = "sum(case when e.movementType in :losses then 1 end),"
            + " sum(case when e.movementType in :undos then 1"
            + " when e.movementType = :reversal and o.movementType in :losses then 1 end)";
    private static final String LIVES_FROM = " from LivesLedgerEntryEntity e"
            + " left join LivesLedgerEntryEntity o on o.id = e.reversionOfId and o.accountId = e.accountId";

    /** Transaction-scoped EntityManager proxy provided by Spring. */
    private final EntityManager entityManager;
    /** Time cap of the reads of the teachers' panel (SCALE-04, #528). */
    private final AnalyticQueries analyticQueries;

    /** {@inheritDoc} */
    @Override
    public CohortAccountTotals sumAccounts(String cohortId) {
        TypedQuery<Object[]> query = entityManager.createQuery(SELECT + ACCOUNTS_SUMS + ACCOUNTS_FROM
                        + " where a.courseCohortId = :cohort" + cohortOrganization(), Object[].class)
                .setParameter(COHORT, cohortId);
        return accountTotals(inCohortOrganization(analyticQueries.bounded(query)).getSingleResult());
    }

    /** {@inheritDoc} */
    @Override
    public EconomyItemsSummary countItems(String cohortId) {
        TypedQuery<Object[]> query = entityManager.createQuery("select i.status, count(i)"
                        + " from InventoryItemEntity i where i.accountId in (select a.id from StudentAccountEntity a"
                        + " where a.courseCohortId = :cohort and a.active = true" + cohortOrganization() + ")"
                        + " group by i.status", Object[].class)
                .setParameter(COHORT, cohortId);
        Map<ItemStatus, Long> byStatus = new EnumMap<>(ItemStatus.class);
        inCohortOrganization(analyticQueries.bounded(query)).getResultList()
                .forEach(row -> byStatus.put((ItemStatus) row[0], count(row[1])));
        return new EconomyItemsSummary(byStatus.getOrDefault(ItemStatus.AVAILABLE, 0L),
                byStatus.getOrDefault(ItemStatus.EQUIPPED, 0L), byStatus.getOrDefault(ItemStatus.RESERVED, 0L),
                byStatus.getOrDefault(ItemStatus.CONSUMED, 0L), byStatus.getOrDefault(ItemStatus.REVOKED, 0L));
    }

    /** {@inheritDoc} */
    @Override
    public PlatformAccountTotals sumAllAccounts() {
        Object[] row = analyticQueries.bounded(entityManager.createQuery(SELECT + ACCOUNTS_SUMS
                        + ", count(distinct a.courseCohortId)" + ACCOUNTS_FROM + " where a.organizationId = :"
                        + ORGANIZATION, Object[].class))
                .setParameter(ORGANIZATION, OrganizationContext.require()).getSingleResult();
        return new PlatformAccountTotals(count(row[ACCOUNTS_COHORTS]), accountTotals(row));
    }

    /** {@inheritDoc} */
    @Override
    public CohortLedgerTotals sumLedgers(String cohortId, Instant from, Instant to) {
        return ledgerTotals(cohortScope(cohortId), from, to);
    }

    /** {@inheritDoc} */
    @Override
    public CohortLedgerTotals sumAccountLedgers(UUID accountId, Instant from, Instant to) {
        return ledgerTotals(accountScope(accountId), from, to);
    }

    /** {@inheritDoc} */
    @Override
    public Optional<StudentEconomyAccount> findStudentAccount(String cohortId, String studentId) {
        TypedQuery<StudentEconomyAccount> query = entityManager.createQuery("select new "
                        + StudentEconomyAccount.class.getName() + "(a.id, a.active, a.totalBalance, "
                        + "a.reservedBalance, a.currentLives) from StudentAccountEntity a"
                        + " where a.courseCohortId = :cohort and a.studentId = :student" + cohortOrganization(),
                StudentEconomyAccount.class)
                .setParameter(COHORT, cohortId)
                .setParameter("student", studentId);
        // A list, not a stream: the stream needs an open transaction to keep its result set alive.
        return inCohortOrganization(query).setMaxResults(1).getResultList().stream().findFirst();
    }

    /** {@inheritDoc} */
    @Override
    public CohortLedgerTotals sumAllLedgers(Instant from, Instant to) {
        return ledgerTotals(cohortScope(null), from, to);
    }

    /** {@inheritDoc} */
    @Override
    public List<CohortLedgerTotals> sumLedgersPerDay(String cohortId, Instant from, Instant to) {
        List<Object[]> coins = coinsQuery(DAY + ", ", PER_DAY, cohortScope(cohortId), from, to).getResultList();
        List<Object[]> lives = livesQuery(DAY + ", ", PER_DAY, cohortScope(cohortId), from, to).getResultList();
        Map<LocalDate, DaySums> days = new TreeMap<>();
        coins.forEach(row -> {
            DaySums sums = days.computeIfAbsent((LocalDate) row[0], day -> new DaySums());
            sums.earned = amount(row[1]);
            sums.spent = amount(row[2]);
        });
        lives.forEach(row -> days.computeIfAbsent((LocalDate) row[0], day -> new DaySums()).lost =
                count(row[1]) - count(row[2]));
        List<CohortLedgerTotals> result = new ArrayList<>(days.size());
        days.forEach((day, sums) -> result.add(new CohortLedgerTotals(day, sums.earned, sums.spent, sums.lost)));
        return result;
    }

    private static CohortAccountTotals accountTotals(Object... row) {
        return new CohortAccountTotals(count(row[ACCOUNTS_TOTAL]), count(row[ACCOUNTS_ACTIVE]),
                amount(row[ACCOUNTS_BALANCE]), amount(row[ACCOUNTS_RESERVED]), amount(row[ACCOUNTS_ACTIVE_BALANCE]),
                count(row[ACCOUNTS_WITHOUT_LIVES]), count(row[ACCOUNTS_ACTIVE_LIVES]));
    }

    // A null cohort sums every ledger entry of the organization of the work.
    private CohortLedgerTotals ledgerTotals(LedgerScope scope, Instant from, Instant to) {
        Object[] coins = coinsQuery("", "", scope, from, to).getSingleResult();
        Object[] lives = livesQuery("", "", scope, from, to).getSingleResult();
        return new CohortLedgerTotals(null, amount(coins[0]), amount(coins[1]),
                count(lives[0]) - count(lives[1]));
    }

    private TypedQuery<Object[]> coinsQuery(String day, String grouping, LedgerScope scope, Instant from,
                                            Instant to) {
        String query = SELECT + day + COINS_SUMS + COINS_FROM + scope.where() + window(from, to) + grouping;
        TypedQuery<Object[]> typed = analyticQueries.bounded(entityManager.createQuery(query, Object[].class))
                .setParameter(EARNINGS, COIN_EARNINGS)
                .setParameter(DEBITS, COIN_DEBITS);
        scope.binder().accept(typed);
        if (from != null) {
            typed.setParameter(FROM, from);
        }
        if (to != null) {
            typed.setParameter(TO, to);
        }
        return typed;
    }

    // LivesLedgerEntryEntity is a LocalDateTime of the JVM clock (LocalDateTime.now()): the window is
    // translated to that clock and bound the same way the entity is written, so both go through the
    // same session time zone (UTC, MysqlConnectionConfig) and the days match the coins ledger.
    private TypedQuery<Object[]> livesQuery(String day, String grouping, LedgerScope scope, Instant from,
                                            Instant to) {
        String query = SELECT + day + LIVES_SUMS + LIVES_FROM + scope.where() + window(from, to) + grouping;
        TypedQuery<Object[]> typed = analyticQueries.bounded(entityManager.createQuery(query, Object[].class))
                .setParameter(LOSSES, LIFE_LOSSES)
                .setParameter(UNDOS, LIFE_LOSS_UNDOS)
                .setParameter(REVERSAL, LifeMovementType.LIFE_REVERSAL);
        scope.binder().accept(typed);
        if (from != null) {
            typed.setParameter(FROM, LocalDateTime.ofInstant(from, ZoneId.systemDefault()));
        }
        if (to != null) {
            typed.setParameter(TO, LocalDateTime.ofInstant(to, ZoneId.systemDefault()));
        }
        return typed;
    }

    // The window conditions start with "and", after the where of the scope. Without a cohort the
    // scope is the organization of the work, which must be open: there is no platform-wide total.
    private static LedgerScope cohortScope(String cohortId) {
        if (cohortId == null) {
            return new LedgerScope(ORGANIZATION_ACCOUNTS,
                    query -> query.setParameter(ORGANIZATION, OrganizationContext.require()));
        }
        return new LedgerScope(COHORT_ACCOUNTS + cohortOrganization() + ")", query -> {
            query.setParameter(COHORT, cohortId);
            inCohortOrganization(query);
        });
    }

    // One account: the caller found it by student and cohort, inside the organization of the work.
    private static LedgerScope accountScope(UUID accountId) {
        return new LedgerScope(" where e.accountId = :" + ACCOUNT, query -> query.setParameter(ACCOUNT, accountId));
    }

    /**
     * Which entries a ledger sum reads: the WHERE that opens the conditions and the binding of its
     * parameters.
     * @param where the WHERE clause, without the window
     * @param binder binds the parameters the WHERE names
     */
    private record LedgerScope(String where, Consumer<TypedQuery<Object[]>> binder) {
    }

    private static String cohortOrganization() {
        return OrganizationContext.current().isPresent() ? IN_ORGANIZATION : "";
    }

    private static <T> TypedQuery<T> inCohortOrganization(TypedQuery<T> query) {
        OrganizationContext.current().ifPresent(organization -> query.setParameter(ORGANIZATION, organization));
        return query;
    }

    private static String window(Instant from, Instant to) {
        return (from == null ? "" : " and e.createdDatetime >= :from")
                + (to == null ? "" : " and e.createdDatetime < :to");
    }

    private static long count(Object value) {
        return value == null ? 0 : ((Number) value).longValue();
    }

    private static BigDecimal amount(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        return value instanceof BigDecimal decimal ? decimal : new BigDecimal(value.toString());
    }

    /** Mutable sums of one day while the two ledgers are merged. */
    private static final class DaySums {
        private BigDecimal earned = BigDecimal.ZERO;
        private BigDecimal spent = BigDecimal.ZERO;
        private long lost;
    }
}
