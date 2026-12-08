package ar.edu.utn.frc.tup.p4.repositories.lives;

import ar.edu.utn.frc.tup.p4.dtos.lives.LivesLedgerEntryView;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.repositories.PageOffset;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Implementacion JPA del ledger de vidas, limitada a la tabla lives_ledgers.
 * Al ser un {@code @Repository}, Spring traduce las excepciones de persistencia
 * (por ejemplo una violacion de restriccion) a DataAccessException.
 */
@Repository
@RequiredArgsConstructor
public class JpaLivesLedgerRepository implements LivesLedgerRepository {

    /** Tamano maximo de pagina del historial, el mismo que monedas e inventario. */
    public static final int MAX_PAGE_SIZE = 100;

    /** Base JPQL for a ledger entry. */
    private static final String SELECT_ENTRY = "select e from LivesLedgerEntryEntity e";

    /** Filtro de cuenta, compartido por todas las consultas del historial. */
    private static final String ACCOUNT_FILTER = " where e.accountId = :accountId";

    /** Nombre del parametro de cuenta de ACCOUNT_FILTER. */
    private static final String ACCOUNT_PARAM = "accountId";

    /** Start of every count query over the entries. */
    private static final String COUNT_ENTRIES = "select count(e) from LivesLedgerEntryEntity e";

    /** Columna de reconciliationSums: la cuenta. */
    private static final int SUM_ACCOUNT = 0;
    /** Columna de reconciliationSums: la suma de todos los asientos. */
    private static final int SUM_LIVES = 1;
    /** Columna de reconciliationSums: las vidas deducidas por desafio. */
    private static final int SUM_DEDUCTED = 2;
    /** Columna de reconciliationSums: las deducciones revertidas. */
    private static final int SUM_REVERTED = 3;
    /** Columna de reconciliationSums: cuantos INITIAL_CREDIT tiene. */
    private static final int SUM_INITIAL = 4;

    /** Asientos que le cuestan una vida al alumno: cierre y rectificacion. */
    private static final List<LifeMovementType> LOSS_DEBITS = List.of(LifeMovementType.CHALLENGE_DEDUCT,
            LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_DEBIT);

    /** Capacidad inicial del texto del filtro de historial. */
    private static final int FILTER_CAPACITY = 128;

    /** Proxy del EntityManager ligado a la transaccion, provisto por Spring. */
    private final EntityManager entityManager;

    /** {@inheritDoc} */
    @Override
    public void insert(LivesLedgerEntryEntity entry) {
        requireWriteTransaction("Inserting a lives ledger entry");
        entityManager.persist(entry);
        entityManager.flush();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<LivesLedgerEntryEntity> findReversalOfForUpdate(UUID originalId) {
        requireWriteTransaction("Looking up a lives reversal with a lock");
        if (originalId == null) {
            throw new InvalidDataAccessApiUsageException("Original entry id is required to look up its reversal");
        }
        return entityManager.createQuery("select e from LivesLedgerEntryEntity e where e.reversionOfId = :original",
                        LivesLedgerEntryEntity.class)
                .setParameter("original", originalId)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultStream().findFirst();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<LivesLedgerEntryEntity> findByIdAndAccountId(UUID entryId, UUID accountId) {
        requireAccount(accountId);
        return entityManager.createQuery(SELECT_ENTRY
                        + " where e.id = :entryId and e.accountId = :accountId", LivesLedgerEntryEntity.class)
                .setParameter("entryId", entryId)
                .setParameter(ACCOUNT_PARAM, accountId)
                .getResultList()
                .stream()
                .findFirst();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<LivesLedgerEntryEntity> findAttemptEntry(UUID accountId, String challengeId) {
        requireAccount(accountId);
        return entityManager.createQuery(SELECT_ENTRY + ACCOUNT_FILTER
                        + " and e.sourceReferenceId = :challengeId and e.movementType in :types",
                        LivesLedgerEntryEntity.class)
                .setParameter(ACCOUNT_PARAM, accountId)
                .setParameter("challengeId", challengeId)
                .setParameter("types", List.of(LifeMovementType.CHALLENGE_DEDUCT,
                        LifeMovementType.CHALLENGE_RECOVERY_CREDIT))
                .getResultStream().findFirst();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<LivesLedgerEntryEntity> findLatestLossEntry(UUID accountId, String challengeId) {
        return findLatest(accountId, challengeId, List.of(LifeMovementType.CHALLENGE_DEDUCT,
                LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_DEBIT, LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_CREDIT));
    }

    /** {@inheritDoc} */
    @Override
    public Optional<LivesLedgerEntryEntity> findLatestRecoveryEntry(UUID accountId, String challengeId) {
        return findLatest(accountId, challengeId, List.of(LifeMovementType.CHALLENGE_RECOVERY_CREDIT,
                LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT,
                LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT));
    }

    private Optional<LivesLedgerEntryEntity> findLatest(UUID accountId, String challengeId,
                                                        List<LifeMovementType> types) {
        requireAccount(accountId);
        return entityManager.createQuery(SELECT_ENTRY + ACCOUNT_FILTER
                        + " and e.sourceReferenceId = :challengeId and e.movementType in :types"
                        + " order by e.createdDatetime desc, e.id desc", LivesLedgerEntryEntity.class)
                .setParameter(ACCOUNT_PARAM, accountId)
                .setParameter("challengeId", challengeId)
                .setParameter("types", types)
                .setMaxResults(1)
                .getResultStream().findFirst();
    }

    /** {@inheritDoc} */
    @Override
    public boolean existsReversalForAttempt(UUID accountId, String challengeId) {
        requireAccount(accountId);
        Long count = entityManager.createQuery(COUNT_ENTRIES + ACCOUNT_FILTER
                        + " and e.sourceReferenceId = :challengeId and e.movementType = :reversal", Long.class)
                .setParameter(ACCOUNT_PARAM, accountId)
                .setParameter("challengeId", challengeId)
                .setParameter("reversal", LifeMovementType.LIFE_REVERSAL)
                .getSingleResult();
        return count > 0;
    }

    /** {@inheritDoc} */
    @Override
    public Optional<LivesLedgerEntryEntity> findReversalEntryForAttempt(UUID accountId, String challengeId) {
        return findLatest(accountId, challengeId, List.of(LifeMovementType.LIFE_REVERSAL));
    }

    /** {@inheritDoc} */
    @Override
    public List<LivesLedgerEntryEntity> findAllByAccountAndReference(UUID accountId, String sourceReferenceId) {
        requireAccount(accountId);
        return entityManager.createQuery(SELECT_ENTRY + ACCOUNT_FILTER
                        + " and e.sourceReferenceId = :reference order by e.createdDatetime asc, e.id asc",
                        LivesLedgerEntryEntity.class)
                .setParameter(ACCOUNT_PARAM, accountId)
                .setParameter("reference", sourceReferenceId)
                .getResultList();
    }

    /** {@inheritDoc} */
    @Override
    public boolean existsInitialCredit(UUID accountId) {
        requireAccount(accountId);
        Long count = entityManager.createQuery(COUNT_ENTRIES
                        + ACCOUNT_FILTER + " and e.movementType = :movementType", Long.class)
                .setParameter(ACCOUNT_PARAM, accountId)
                .setParameter("movementType", LifeMovementType.INITIAL_CREDIT)
                .getSingleResult();
        return count > 0;
    }

    /** {@inheritDoc} */
    @Override
    public Map<UUID, LivesLedgerSums> reconciliationSums(Collection<UUID> accountIds) {
        if (accountIds.isEmpty()) {
            return Map.of();
        }
        // Las reglas de sumQuantity, sumNetLivesLost y existsInitialCredit en una
        // consulta. Una perdida cuenta 1 (el cierre o un ajuste a desaprobado) y se
        // deshace con 1: un ajuste a aprobado o una reversion que revierte una perdida de
        // la cuenta. Siempre se cuenta la perdida, no lo que devolvio el asiento: en el
        // maximo o en cero vidas el asiento vale cero.
        List<Object[]> rows = entityManager.createQuery("select e.accountId, coalesce(sum(e.quantity), 0),"
                        + " coalesce(sum(case when e.movementType in :lossDebits then 1 else 0 end), 0),"
                        + " coalesce(sum(case when e.movementType = :lossCredit then 1"
                        + " when e.movementType = :reversal and original.movementType in :lossDebits"
                        + " then 1 else 0 end), 0),"
                        + " coalesce(sum(case when e.movementType = :initial then 1 else 0 end), 0)"
                        + " from LivesLedgerEntryEntity e left join LivesLedgerEntryEntity original"
                        + " on original.id = e.reversionOfId and original.accountId = e.accountId"
                        + " where e.accountId in :accountIds group by e.accountId", Object[].class)
                .setParameter("lossDebits", LOSS_DEBITS)
                .setParameter("lossCredit", LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_CREDIT)
                .setParameter("reversal", LifeMovementType.LIFE_REVERSAL)
                .setParameter("initial", LifeMovementType.INITIAL_CREDIT)
                .setParameter("accountIds", accountIds)
                .getResultList();
        return rows.stream().collect(Collectors.toMap(row -> (UUID) row[SUM_ACCOUNT],
                JpaLivesLedgerRepository::toSums));
    }

    private static LivesLedgerSums toSums(Object... row) {
        long deducted = ((Number) row[SUM_DEDUCTED]).longValue();
        long reverted = ((Number) row[SUM_REVERTED]).longValue();
        return new LivesLedgerSums(((Number) row[SUM_LIVES]).longValue(), deducted - reverted,
                ((Number) row[SUM_INITIAL]).longValue() > 0);
    }

    /** {@inheritDoc} */
    @Override
    public boolean existsPurchaseCredit(String orderId) {
        Long count = entityManager.createQuery(COUNT_ENTRIES
                        + " where e.movementType = :movementType and e.sourceReferenceId = :orderId", Long.class)
                .setParameter("movementType", LifeMovementType.LIFE_PURCHASE_CREDIT)
                .setParameter("orderId", orderId)
                .getSingleResult();
        return count > 0;
    }

    /** {@inheritDoc} */
    @Override
    public List<LivesLedgerEntryView> findAccountPage(UUID accountId, ZonedDateTime from, ZonedDateTime to,
                                                      int page, int size) {
        requireAccount(accountId);
        if (page < 0 || size <= 0 || size > MAX_PAGE_SIZE) {
            throw new InvalidDataAccessApiUsageException(
                    "Page must be zero or positive and size between 1 and " + MAX_PAGE_SIZE);
        }
        // A page past any possible row is an empty page, as in every other history (B14).
        OptionalInt offset = PageOffset.of(page, size);
        if (offset.isEmpty()) {
            return List.of();
        }
        // La reversion se une sin filtro de fechas (si cae fuera de la ventana, la fila
        // original igual muestra reversedByEntryId), pero si acotada a la misma cuenta.
        String query = "select e, reversal.id from LivesLedgerEntryEntity e"
                + " left join LivesLedgerEntryEntity reversal"
                + " on reversal.reversionOfId = e.id and reversal.accountId = e.accountId"
                + windowFilter(from, to)
                + " order by e.createdDatetime desc, e.id desc";
        return bindFilter(entityManager.createQuery(query, Object[].class), accountId, from, to)
                .setFirstResult(offset.getAsInt())
                .setMaxResults(size)
                .getResultList()
                .stream()
                .map(row -> toView((LivesLedgerEntryEntity) row[0], (UUID) row[1]))
                .toList();
    }

    /** {@inheritDoc} */
    @Override
    public long countAccountEntries(UUID accountId, ZonedDateTime from, ZonedDateTime to) {
        requireAccount(accountId);
        String query = COUNT_ENTRIES + windowFilter(from, to);
        return bindFilter(entityManager.createQuery(query, Long.class), accountId, from, to).getSingleResult();
    }

    /** {@inheritDoc} */
    @Override
    public long sumQuantity(UUID accountId) {
        requireAccount(accountId);
        return entityManager.createQuery("select coalesce(sum(e.quantity), 0) from LivesLedgerEntryEntity e"
                        + ACCOUNT_FILTER, Long.class)
                .setParameter(ACCOUNT_PARAM, accountId)
                .getSingleResult();
    }

    /** {@inheritDoc} */
    @Override
    public long sumNetLivesLost(UUID accountId) {
        requireAccount(accountId);
        long lost = entityManager.createQuery(COUNT_ENTRIES + ACCOUNT_FILTER
                        + " and e.movementType in :lossDebits", Long.class)
                .setParameter(ACCOUNT_PARAM, accountId)
                .setParameter("lossDebits", LOSS_DEBITS)
                .getSingleResult();
        // Un ajuste a aprobado deshace una perdida. Tambien lo hace cada reversion de una
        // perdida: el original se busca en el propio ledger y cuenta, nunca en holds, y
        // vale la perdida entera aunque el asiento se trunque.
        long returned = entityManager.createQuery(COUNT_ENTRIES + ACCOUNT_FILTER
                        + " and e.movementType = :lossCredit", Long.class)
                .setParameter(ACCOUNT_PARAM, accountId)
                .setParameter("lossCredit", LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_CREDIT)
                .getSingleResult();
        long reverted = entityManager.createQuery("select count(e)"
                        + " from LivesLedgerEntryEntity e join LivesLedgerEntryEntity original"
                        + " on original.id = e.reversionOfId and original.accountId = e.accountId"
                        + ACCOUNT_FILTER + " and e.movementType = :reversal and original.movementType in :lossDebits",
                        Long.class)
                .setParameter(ACCOUNT_PARAM, accountId)
                .setParameter("reversal", LifeMovementType.LIFE_REVERSAL)
                .setParameter("lossDebits", LOSS_DEBITS)
                .getSingleResult();
        return lost - returned - reverted;
    }

    private static void requireWriteTransaction(String operation) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalTransactionStateException(operation + " requires an active write transaction");
        }
    }

    private static void requireAccount(UUID accountId) {
        if (accountId == null) {
            throw new InvalidDataAccessApiUsageException("Account id is required to read a lives ledger");
        }
    }

    private static LivesLedgerEntryView toView(LivesLedgerEntryEntity entry, UUID reversedByEntryId) {
        return new LivesLedgerEntryView(entry.getId(), entry.getQuantity(), entry.getLivesAfter(),
                entry.getMovementType(), entry.getSourceReferenceId(), entry.getDescription(),
                toUtc(entry.getCreatedDatetime()), entry.getReversionOfId(), reversedByEntryId);
    }

    // Hora de la JVM hacia el mismo instante en UTC.
    private static ZonedDateTime toUtc(LocalDateTime jvmLocal) {
        return jvmLocal.atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneOffset.UTC);
    }

    // Cualquier zona hacia la hora de la JVM, la que compara Hibernate.
    private static LocalDateTime toJvmLocal(ZonedDateTime instant) {
        return instant.withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
    }

    private static String windowFilter(ZonedDateTime from, ZonedDateTime to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new InvalidDataAccessApiUsageException("The history window start must not be after its end");
        }
        StringBuilder filter = new StringBuilder(FILTER_CAPACITY).append(ACCOUNT_FILTER);
        if (from != null) {
            filter.append(" and e.createdDatetime >= :from");
        }
        if (to != null) {
            filter.append(" and e.createdDatetime < :to");
        }
        return filter.toString();
    }

    private static <T> TypedQuery<T> bindFilter(TypedQuery<T> query, UUID accountId,
                                                ZonedDateTime from, ZonedDateTime to) {
        query.setParameter(ACCOUNT_PARAM, accountId);
        if (from != null) {
            query.setParameter("from", toJvmLocal(from));
        }
        if (to != null) {
            query.setParameter("to", toJvmLocal(to));
        }
        return query;
    }
}
