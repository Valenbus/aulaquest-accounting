package ar.edu.utn.frc.tup.p4.repositories.coins;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalanceResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalanceStatus;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalancesQuery;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.repositories.PageOffset;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.OptionalInt;

/**
 * Reads the coins of the accounts of a cohort with JPQL. The available balance is computed here,
 * never stored.
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
@Repository
@RequiredArgsConstructor
public class JpaCourseBalancesRepository implements CourseBalancesRepository {
    /** The accounts of the cohort in one state, in the organization of the request. */
    private static final String FROM = " from StudentAccountEntity a where a.courseCohortId = :cohort"
            + " and a.active = :active and a.organizationId = :organization";

    /** Transaction-scoped EntityManager proxy provided by Spring. */
    private final EntityManager entityManager;

    /** {@inheritDoc} */
    @Override
    public List<CourseBalanceResponse> findPage(String cohortId, CourseBalancesQuery query) {
        OptionalInt offset = PageOffset.of(query.page(), query.size());
        if (offset.isEmpty()) {
            return List.of();
        }
        return bind(entityManager.createQuery("select a" + FROM + students(query)
                + " order by a.studentId, a.id", StudentAccountEntity.class), cohortId, query)
                .setFirstResult(offset.getAsInt())
                .setMaxResults(query.size())
                .getResultList().stream().map(JpaCourseBalancesRepository::toResponse).toList();
    }

    /** {@inheritDoc} */
    @Override
    public long count(String cohortId, CourseBalancesQuery query) {
        return bind(entityManager.createQuery("select count(a)" + FROM + students(query), Long.class),
                cohortId, query).getSingleResult();
    }

    private static String students(CourseBalancesQuery query) {
        return query.studentIds().isEmpty() ? "" : " and a.studentId in :students";
    }

    private static <T> TypedQuery<T> bind(TypedQuery<T> typed, String cohortId, CourseBalancesQuery query) {
        typed.setParameter("cohort", cohortId);
        typed.setParameter("active", query.status() == CourseBalanceStatus.ACTIVE);
        typed.setParameter("organization", OrganizationContext.require());
        if (!query.studentIds().isEmpty()) {
            typed.setParameter("students", query.studentIds());
        }
        return typed;
    }

    private static CourseBalanceResponse toResponse(StudentAccountEntity account) {
        return new CourseBalanceResponse(account.getStudentId(),
                account.isActive() ? CourseBalanceStatus.ACTIVE : CourseBalanceStatus.INACTIVE,
                account.getTotalBalance(), account.getTotalBalance().subtract(account.getReservedBalance()),
                account.getReservedBalance());
    }
}
