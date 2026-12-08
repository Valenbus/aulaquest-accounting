package ar.edu.utn.frc.tup.p4.support;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The invariants every flow that writes money or lives must leave behind (docs/test-plans/00-README.md,
 * "Invariantes"). They are checked against the database, so they hold whatever path wrote the rows.
 * <p>{@link StudentAccountFixtures} writes the balance and the lives straight on the account, without a
 * ledger entry, so the counters of a fixture account never equal the sum of its ledger. The ledger checks
 * therefore compare what changed since a {@link #snapshot}: every unit the counters moved must be in a
 * ledger entry written after it. The rest (holds, items, organization) are checked as they are.
 * <p>Usage: {@code Snapshot before = AccountInvariants.snapshot(jdbc, accountId);} before the flow, and
 * {@code AccountInvariants.assertHoldSince(jdbc, before);} at the end. Every failing invariant is listed
 * in the same message.
 */
public final class AccountInvariants {

    private static final String LOSS_DEBITS = "('CHALLENGE_DEDUCT', 'CHALLENGE_LOSS_ADJUSTMENT_DEBIT')";
    private static final String COINS_EVENTS = "('BALANCE_CREDITED', 'BALANCE_DEBITED', 'MOVEMENT_REVERSED')";
    private static final String LIVES_EVENTS = "('LIFE_CREDITED', 'LIFE_DEBITED', 'LIFE_MOVEMENT_REVERSED')";

    private AccountInvariants() {
    }

    /**
     * What the account and its ledgers hold right now, to compare against at the end of the flow.
     * @param counters the account counters
     * @param coinsSum sum of the amounts of its coins ledger
     * @param livesSum sum of the quantities of its lives ledger
     * @param netLosses losses minus undone losses, by the rule of the lives reconciliation
     * @param coinsRows entries of its coins ledger
     * @param livesRows entries of its lives ledger
     * @param lastOutboxId highest outbox id at the time, so later rows can be told apart
     */
    public record Snapshot(UUID accountId, Counters counters, BigDecimal coinsSum, long livesSum, long netLosses,
                           long coinsRows, long livesRows, long lastOutboxId) {
    }

    /** The stored counters of an account. */
    public record Counters(BigDecimal totalBalance, BigDecimal reservedBalance, int currentLives,
                           int reservedLives, int totalLivesLost) {
    }

    /**
     * Reads the account and its ledgers as they are now.
     * @param jdbc template on the test database
     * @param accountId account to watch
     * @return the snapshot to pass to {@link #assertHoldSince}
     */
    public static Snapshot snapshot(JdbcTemplate jdbc, UUID accountId) {
        String id = accountId.toString();
        return new Snapshot(accountId, counters(jdbc, id),
                jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM coins_ledgers WHERE account_id = ?",
                        BigDecimal.class, id),
                number(jdbc, "SELECT COALESCE(SUM(quantity), 0) FROM lives_ledgers WHERE account_id = ?", id),
                netLosses(jdbc, id),
                number(jdbc, "SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", id),
                number(jdbc, "SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ?", id),
                number(jdbc, "SELECT COALESCE(MAX(id), 0) FROM outbox_events"));
    }

    /**
     * Asserts every invariant of the account, the ledger ones against what changed since {@code before}.
     * @param jdbc template on the test database
     * @param before snapshot taken before the flow
     */
    public static void assertHoldSince(JdbcTemplate jdbc, Snapshot before) {
        String id = before.accountId().toString();
        Counters now = counters(jdbc, id);
        Counters was = before.counters();
        List<String> broken = new ArrayList<>();

        // 1. Every coin the balance moved is in an entry of the coins ledger.
        BigDecimal ledgerCoins = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM coins_ledgers WHERE account_id = ?", BigDecimal.class, id)
                .subtract(before.coinsSum());
        check(broken, now.totalBalance().subtract(was.totalBalance()).compareTo(ledgerCoins) == 0,
                "total_balance moved " + now.totalBalance().subtract(was.totalBalance()) + " but the coins ledger "
                        + ledgerCoins);
        // 2. Every life the account moved is in an entry of the lives ledger.
        long ledgerLives = number(jdbc, "SELECT COALESCE(SUM(quantity), 0) FROM lives_ledgers WHERE account_id = ?",
                id) - before.livesSum();
        check(broken, now.currentLives() - was.currentLives() == ledgerLives,
                "current_lives moved " + (now.currentLives() - was.currentLives()) + " but the lives ledger "
                        + ledgerLives);
        // 2b. total_lives_lost moves exactly by the losses of the ledger (a loss counts 1, never its quantity).
        long losses = netLosses(jdbc, id) - before.netLosses();
        check(broken, now.totalLivesLost() - was.totalLivesLost() == losses,
                "total_lives_lost moved " + (now.totalLivesLost() - was.totalLivesLost())
                        + " but the ledger has " + losses + " net losses");
        // 3. The reservations are exactly the PENDING holds.
        BigDecimal pendingCoins = jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM coin_holds"
                + " WHERE account_id = ? AND status = 'PENDING'", BigDecimal.class, id);
        check(broken, now.reservedBalance().compareTo(pendingCoins) == 0,
                "reserved_balance " + now.reservedBalance() + " but the PENDING coin holds add " + pendingCoins);
        long pendingLives = number(jdbc, "SELECT COALESCE(SUM(quantity), 0) FROM life_holds"
                + " WHERE account_id = ? AND status = 'PENDING'", id);
        check(broken, now.reservedLives() == pendingLives,
                "reserved_lives " + now.reservedLives() + " but the PENDING life holds add " + pendingLives);
        // 4. Bounds of the counters.
        check(broken, now.reservedBalance().compareTo(now.totalBalance()) <= 0 || now.reservedBalance().signum() == 0,
                "reserved_balance " + now.reservedBalance() + " above total_balance " + now.totalBalance());
        check(broken, now.reservedBalance().signum() >= 0 && now.currentLives() >= 0 && now.reservedLives() >= 0
                && now.totalLivesLost() >= 0, "a counter that is never negative is negative: " + now);
        // 5. No ledger row changed its amount, balance, type or original after its INSERT: the row still equals
        //    the copy its trigger left in the mirror. A safety net, not a full proof (other columns are not compared).
        check(broken, number(jdbc, "SELECT COUNT(*) FROM coins_ledgers l JOIN coins_ledgers_audit a ON a.id = l.id"
                + " WHERE l.account_id = ? AND (a.amount <> l.amount OR a.balance_after <> l.balance_after"
                + " OR a.movement_type <> l.movement_type OR NOT (a.reversion_of_id <=> l.reversion_of_id))", id) == 0,
                "a coins ledger row differs from its INSERT copy: it was updated");
        check(broken, number(jdbc, "SELECT COUNT(*) FROM lives_ledgers l JOIN lives_ledgers_audit a ON a.id = l.id"
                + " WHERE l.account_id = ? AND (a.quantity <> l.quantity OR a.lives_after <> l.lives_after"
                + " OR a.movement_type <> l.movement_type OR NOT (a.reversion_of_id <=> l.reversion_of_id))", id) == 0,
                "a lives ledger row differs from its INSERT copy: it was updated");
        // 6. Every new ledger entry published its event in the same transaction (one outbox row each).
        String key = partitionKey(jdbc, id);
        long newCoins = number(jdbc, "SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", id)
                - before.coinsRows();
        long coinsEvents = number(jdbc, "SELECT COUNT(*) FROM outbox_events WHERE id > ? AND partition_key = ?"
                + " AND event_type IN " + COINS_EVENTS, before.lastOutboxId(), key);
        check(broken, newCoins == coinsEvents,
                newCoins + " new coins entries but " + coinsEvents + " coins events in the outbox");
        long newLives = number(jdbc, "SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ?", id)
                - before.livesRows();
        long livesEvents = number(jdbc, "SELECT COUNT(*) FROM outbox_events WHERE id > ? AND partition_key = ?"
                + " AND event_type IN " + LIVES_EVENTS, before.lastOutboxId(), key);
        check(broken, newLives == livesEvents,
                newLives + " new lives entries but " + livesEvents + " lives events in the outbox");
        // 7. Items: the challenge columns follow the state, and only the last charge consumes.
        check(broken, number(jdbc, "SELECT COUNT(*) FROM inventory_items WHERE account_id = ? AND ("
                + " (status = 'RESERVED') <> (reserved_challenge_id IS NOT NULL)"
                + " OR (status = 'CONSUMED') <> (consumed_challenge_id IS NOT NULL)"
                + " OR (status = 'CONSUMED' AND remaining_uses <> 0) OR remaining_uses < 0)", id) == 0,
                "an item whose challenge columns or charges do not match its state");
        // 8. What the flow published belongs to the organization of the account.
        check(broken, number(jdbc, "SELECT COUNT(*) FROM outbox_events o JOIN student_accounts s ON s.id = ?"
                + " WHERE o.id > ? AND o.partition_key = ? AND NOT (o.organization_id <=> s.organization_id)",
                id, before.lastOutboxId(), key) == 0,
                "an outbox row of the account carries another organization");

        assertTrue(broken.isEmpty(), "invariants of account " + id + " broken:\n - " + String.join("\n - ", broken));
    }

    private static Counters counters(JdbcTemplate jdbc, String id) {
        Map<String, Object> row = jdbc.queryForMap("SELECT total_balance, reserved_balance, current_lives,"
                + " reserved_lives, total_lives_lost FROM student_accounts WHERE id = ?", id);
        return new Counters((BigDecimal) row.get("total_balance"), (BigDecimal) row.get("reserved_balance"),
                ((Number) row.get("current_lives")).intValue(), ((Number) row.get("reserved_lives")).intValue(),
                ((Number) row.get("total_lives_lost")).intValue());
    }

    /** Losses (closure or adjustment to disapproved) minus undone ones, as the lives reconciliation counts them. */
    private static long netLosses(JdbcTemplate jdbc, String id) {
        return number(jdbc, "SELECT COALESCE(SUM(CASE WHEN e.movement_type IN " + LOSS_DEBITS + " THEN 1"
                + " WHEN e.movement_type = 'CHALLENGE_LOSS_ADJUSTMENT_CREDIT' THEN -1"
                + " WHEN e.movement_type = 'LIFE_REVERSAL' AND o.movement_type IN " + LOSS_DEBITS + " THEN -1"
                + " ELSE 0 END), 0) FROM lives_ledgers e LEFT JOIN lives_ledgers o"
                + " ON o.id = e.reversion_of_id AND o.account_id = e.account_id WHERE e.account_id = ?", id);
    }

    private static String partitionKey(JdbcTemplate jdbc, String id) {
        return jdbc.queryForObject("SELECT CONCAT(student_id, ':', course_cohort_id) FROM student_accounts"
                + " WHERE id = ?", String.class, id);
    }

    private static long number(JdbcTemplate jdbc, String sql, Object... args) {
        Number value = jdbc.queryForObject(sql, Number.class, args);
        return value == null ? 0 : value.longValue();
    }

    private static void check(List<String> broken, boolean holds, String what) {
        if (!holds) {
            broken.add(what);
        }
    }
}
