package ar.edu.utn.frc.tup.p4.services.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.ArchivedCohort;
import ar.edu.utn.frc.tup.p4.dtos.audit.CohortRetention;
import ar.edu.utn.frc.tup.p4.dtos.audit.RetentionParameters;
import ar.edu.utn.frc.tup.p4.dtos.audit.RetentionStage;
import ar.edu.utn.frc.tup.p4.repositories.audit.ArchivedCohortReader;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Calculates the retention stage of each archived cohort (B2): expired
 * after PAR-16 years from archive completion, otherwise retained. There is
 * no warning period (decision of 2026-10-23). It only calculates; it never
 * deletes. Expiry begins at the exact instant of the UTC database timestamps.
 */
@Component
@ConditionalOnProperty(name = "app.audit.retention.enabled", havingValue = "true")
public class AuditRetentionSchedule {

    /** Cohorts whose archive has completed. */
    private final ArchivedCohortReader cohorts;

    /** Source of the current time. */
    private final Clock clock;

    /**
     * Uses the system UTC clock.
     * @param archivedCohorts cohorts whose archive has completed
     */
    @Autowired
    public AuditRetentionSchedule(ArchivedCohortReader archivedCohorts) {
        this(archivedCohorts, Clock.systemUTC());
    }

    /**
     * Uses an alternate clock, primarily for tests.
     * @param archivedCohorts cohorts whose archive has completed
     * @param timeSource source of the current time
     */
    AuditRetentionSchedule(ArchivedCohortReader archivedCohorts, Clock timeSource) {
        this.cohorts = archivedCohorts;
        this.clock = timeSource;
    }

    /**
     * Reads completed archives once and groups the snapshot by organization.
     * @return immutable cohort lists in the order returned by the reader
     */
    public Map<String, List<ArchivedCohort>> completedByOrganization() {
        return Collections.unmodifiableMap(cohorts.completed().stream()
                .collect(Collectors.groupingBy(ArchivedCohort::organizationId, LinkedHashMap::new,
                        Collectors.collectingAndThen(Collectors.toList(), List::copyOf))));
    }

    /**
     * Calculates the stage of one organization's archived cohorts.
     * @param archivedCohorts that organization's cohorts, from completedByOrganization
     * @param parameters current PAR-16 for that organization
     * @return one result per cohort, in reader order
     */
    public List<CohortRetention> stages(List<ArchivedCohort> archivedCohorts, RetentionParameters parameters) {
        LocalDateTime now = LocalDateTime.now(clock);
        return archivedCohorts.stream().map(cohort -> stageOf(cohort, parameters, now)).toList();
    }

    /**
     * Calculates a cohort's stage at a specific instant.
     * @param cohort cohort and archive completion time
     * @param parameters PAR-16 for the cohort's organization
     * @param now reference instant in UTC
     * @return expiry instant and stage
     */
    static CohortRetention stageOf(ArchivedCohort cohort, RetentionParameters parameters, LocalDateTime now) {
        LocalDateTime expiresAt = cohort.archivedAt().plusYears(parameters.retentionYears());
        RetentionStage stage = now.isBefore(expiresAt) ? RetentionStage.KEPT : RetentionStage.EXPIRED;
        return new CohortRetention(cohort, expiresAt, stage);
    }
}
