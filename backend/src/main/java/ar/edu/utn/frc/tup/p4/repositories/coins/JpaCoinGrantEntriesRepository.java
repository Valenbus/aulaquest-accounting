package ar.edu.utn.frc.tup.p4.repositories.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantConcept;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesQuery;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOperation;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.repositories.AnalyticQueries;
import ar.edu.utn.frc.tup.p4.repositories.PageOffset;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;

/**
 * Reads the manual grants with JPQL. The void state comes from the reversal entry that points at
 * the grant ({@code reversion_of_id}); the grant itself is never updated.
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
@Repository
@RequiredArgsConstructor
public class JpaCoinGrantEntriesRepository implements CoinGrantEntriesRepository {
    /** The grants with their account and, if any, the reversal that voided them. */
    private static final String FROM = " from CoinsLedgerEntryEntity e"
            + " join StudentAccountEntity a on a.id = e.accountId"
            + " left join CoinsLedgerEntryEntity r on r.reversionOfId = e.id and r.accountId = e.accountId"
            + " where a.organizationId = :organization and e.movementType in :types";
    /** Guessed capacity of the filters of one query. */
    private static final int FILTERS_CAPACITY = 256;
    /** Both kinds of manual grant. */
    private static final Set<CoinMovementType> MANUAL = EnumSet.of(CoinMovementType.MANUAL_GRANT_CREDIT,
            CoinMovementType.MANUAL_GRANT_DEBIT);

    /** Transaction-scoped EntityManager proxy provided by Spring. */
    private final EntityManager entityManager;
    /** Time cap of the organization listing (SCALE-04, #528). */
    private final AnalyticQueries analyticQueries;

    /** {@inheritDoc} */
    @Override
    public List<CoinGrantEntryResponse> findPage(String organizationId, CoinGrantEntriesQuery query) {
        OptionalInt offset = PageOffset.of(query.page(), query.size());
        if (offset.isEmpty()) {
            return List.of();
        }
        List<Object[]> rows = bind(analyticQueries.bounded(entityManager.createQuery("select e, a.courseCohortId,"
                + " a.studentId, r" + FROM + filters(query) + " order by e.createdDatetime desc, e.id desc",
                Object[].class)), organizationId, query)
                .setFirstResult(offset.getAsInt())
                .setMaxResults(query.size())
                .getResultList();
        return rows.stream().map(JpaCoinGrantEntriesRepository::toResponse).toList();
    }

    /** {@inheritDoc} */
    @Override
    public long count(String organizationId, CoinGrantEntriesQuery query) {
        return bind(analyticQueries.bounded(entityManager.createQuery("select count(e)" + FROM + filters(query),
                Long.class)), organizationId, query).getSingleResult();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<CoinGrantEntryResponse> findInCohort(String organizationId, String courseId, UUID ledgerEntryId) {
        return entityManager.createQuery("select e, a.courseCohortId, a.studentId, r" + FROM
                        + " and e.id = :entry and a.courseCohortId = :course", Object[].class)
                .setParameter("organization", organizationId)
                .setParameter("types", MANUAL)
                .setParameter("entry", ledgerEntryId)
                .setParameter("course", courseId)
                .getResultList().stream().findFirst().map(JpaCoinGrantEntriesRepository::toResponse);
    }

    private static String filters(CoinGrantEntriesQuery query) {
        StringBuilder jpql = new StringBuilder(FILTERS_CAPACITY);
        if (query.courseId() != null) {
            jpql.append(" and a.courseCohortId = :course");
        }
        if (query.studentId() != null) {
            jpql.append(" and a.studentId = :student");
        }
        if (query.requestedBy() != null) {
            jpql.append(" and e.performedByActorId = :requestedBy");
        }
        if (query.voided() != null) {
            jpql.append(query.voided() ? " and r.id is not null" : " and r.id is null");
        }
        if (query.from() != null) {
            jpql.append(" and e.createdDatetime >= :from");
        }
        if (query.to() != null) {
            jpql.append(" and e.createdDatetime < :to");
        }
        return jpql.toString();
    }

    private static <T> TypedQuery<T> bind(TypedQuery<T> typed, String organizationId, CoinGrantEntriesQuery query) {
        typed.setParameter("organization", organizationId);
        typed.setParameter("types", query.operation() == null ? MANUAL : Set.of(typeOf(query.operation())));
        if (query.courseId() != null) {
            typed.setParameter("course", query.courseId());
        }
        if (query.studentId() != null) {
            typed.setParameter("student", query.studentId());
        }
        if (query.requestedBy() != null) {
            typed.setParameter("requestedBy", UUID.fromString(query.requestedBy()));
        }
        if (query.from() != null) {
            typed.setParameter("from", query.from());
        }
        if (query.to() != null) {
            typed.setParameter("to", query.to());
        }
        return typed;
    }

    private static CoinMovementType typeOf(CoinGrantOperation operation) {
        return operation == CoinGrantOperation.CREDIT ? CoinMovementType.MANUAL_GRANT_CREDIT
                : CoinMovementType.MANUAL_GRANT_DEBIT;
    }

    // A row is the grant, its cohort, its student and the reversal, in the order of the select.
    private static CoinGrantEntryResponse toResponse(Object... row) {
        CoinsLedgerEntryEntity e = (CoinsLedgerEntryEntity) row[0];
        String courseId = (String) row[1];
        String studentId = (String) row[2];
        CoinsLedgerEntryEntity reversal = (CoinsLedgerEntryEntity) row[row.length - 1];
        CoinGrantOperation operation = e.getMovementType() == CoinMovementType.MANUAL_GRANT_CREDIT
                ? CoinGrantOperation.CREDIT : CoinGrantOperation.DEBIT;
        CoinGrantConcept concept = conceptOf(e.getDescription(), operation);
        boolean voided = reversal != null;
        return new CoinGrantEntryResponse(e.getId(), e.getSourceReferenceId(), courseId, studentId, operation,
                e.getAmount(), concept, e.getDescription(),
                concept == CoinGrantConcept.OTHER ? e.getDescription() : null,
                e.getPerformedByActorId(), e.getPerformedByActorRole(), e.getCreatedDatetime(), voided,
                voided ? reversal.getCreatedDatetime() : null, voided ? reversal.getPerformedByActorId() : null,
                voided ? reversal.getId() : null);
    }

    // The ledger keeps one text: the label of the concept, or what the person wrote with OTHER. A
    // text equal to the label of a concept of the operation reads as that concept.
    private static CoinGrantConcept conceptOf(String description, CoinGrantOperation operation) {
        for (CoinGrantConcept concept : CoinGrantConcept.values()) {
            if (!concept.requiresReason() && concept.admits(operation) && concept.label().equals(description)) {
                return concept;
            }
        }
        return CoinGrantConcept.OTHER;
    }
}
