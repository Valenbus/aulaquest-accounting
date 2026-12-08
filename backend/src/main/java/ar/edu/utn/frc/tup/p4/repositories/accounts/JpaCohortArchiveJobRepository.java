package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CohortArchiveWork;
import ar.edu.utn.frc.tup.p4.entity.accounts.CohortArchiveJobEntity;
import ar.edu.utn.frc.tup.p4.entity.accounts.CohortArchiveStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/** Locks one cohort control row; concurrent first inserts collide and require a fresh transaction retry. */
@Repository
@RequiredArgsConstructor
public class JpaCohortArchiveJobRepository implements CohortArchiveJobRepository {
    private static final String ACTIVE_JOB_OF_COHORT = "select j from CohortArchiveJobEntity j "
            + "where j.courseCohortId = :cohort and j.active = true";

    private final EntityManager entityManager;

    @Override
    public CohortArchiveJobEntity lockOrCreate(String courseCohortId) {
        Optional<CohortArchiveJobEntity> existing = lock(courseCohortId);
        if (existing.isPresent()) {
            return existing.get();
        }
        // A job is born in the organization of the message or the request that opens it.
        CohortArchiveJobEntity created = CohortArchiveJobEntity.open(OrganizationContext.require(), courseCohortId);
        entityManager.persist(created);
        entityManager.flush();
        entityManager.lock(created, LockModeType.PESSIMISTIC_WRITE);
        return created;
    }

    @Override
    public Optional<CohortArchiveJobEntity> lock(String courseCohortId) {
        CohortArchiveJobEntity job = inOrganization(entityManager.createQuery(ACTIVE_JOB_OF_COHORT + organizationPredicate(),
                        CohortArchiveJobEntity.class)
                .setParameter("cohort", courseCohortId))
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultStream().findFirst().orElse(null);
        if (job != null) {
            entityManager.refresh(job, LockModeType.PESSIMISTIC_WRITE);
        }
        return Optional.ofNullable(job);
    }

    @Override
    public Optional<CohortArchiveWork> pendingWork(String courseCohortId) {
        CohortArchiveJobEntity job = inOrganization(entityManager.createQuery(ACTIVE_JOB_OF_COHORT + organizationPredicate(),
                        CohortArchiveJobEntity.class)
                .setParameter("cohort", courseCohortId)).getResultStream().findFirst().orElse(null);
        if (job == null || job.getStatus() != CohortArchiveStatus.PENDING) {
            return Optional.empty();
        }
        return Optional.of(job.pendingWork());
    }

    @Override
    public boolean isArchived(String courseCohortId) {
        return inOrganization(entityManager.createQuery(ACTIVE_JOB_OF_COHORT + organizationPredicate(),
                        CohortArchiveJobEntity.class)
                .setParameter("cohort", courseCohortId)).getResultStream().findFirst()
                .filter(job -> job.getStatus() != CohortArchiveStatus.OPEN)
                .isPresent();
    }

    @Override
    public List<CohortArchiveWork> pendingWork() {
        return entityManager.createQuery("select j from CohortArchiveJobEntity j "
                        + "where j.status = :status and j.active = true order by j.courseCohortId",
                        CohortArchiveJobEntity.class)
                .setParameter("status", CohortArchiveStatus.PENDING).getResultList().stream()
                .map(CohortArchiveJobEntity::pendingWork).toList();
    }

    @Override
    public void flush() {
        entityManager.flush();
    }

    // The pending list of the recovery job is global: each job carries its own organization.
    private static String organizationPredicate() {
        return OrganizationContext.current().isPresent() ? " and j.organizationId = :organization" : "";
    }

    private static <T> TypedQuery<T> inOrganization(TypedQuery<T> query) {
        OrganizationContext.current().ifPresent(organization -> query.setParameter("organization", organization));
        return query;
    }
}
