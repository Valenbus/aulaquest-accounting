package ar.edu.utn.frc.tup.p4.services.impl.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.ArchivedCohort;
import ar.edu.utn.frc.tup.p4.dtos.audit.CohortRetention;
import ar.edu.utn.frc.tup.p4.dtos.audit.RetentionParameters;
import ar.edu.utn.frc.tup.p4.dtos.audit.RetentionStage;
import ar.edu.utn.frc.tup.p4.exceptions.audit.InvalidRetentionParameterException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.repositories.audit.AuditRetentionPurger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditMetrics;
import ar.edu.utn.frc.tup.p4.services.audit.AuditRetentionSchedule;
import ar.edu.utn.frc.tup.p4.services.audit.AuditRetentionTables;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Retention job behavior: without a valid period nothing is deleted; with a valid period it purges
 * only expired cohorts in batches, records one audit line per purged cohort and counts deleted rows.
 */
class AuditRetentionJobTest {

    private static final String ORG = "11111111-1111-4111-8111-111111111111";
    private static final String OTHER_ORG = "22222222-2222-4222-8222-222222222222";
    private static final RetentionParameters PERIODS = new RetentionParameters(5);
    private static final LocalDateTime ARCHIVED = LocalDateTime.of(2020, 3, 1, 0, 0);
    private static final AuditRetentionTables.Table AUDIT_ENTRIES = AuditRetentionTables.COVERED.get(0);

    private final RetentionParametersClient parameters = mock(RetentionParametersClient.class);
    private final AuditRetentionSchedule schedule = mock(AuditRetentionSchedule.class);
    private final AuditRetentionPurger purger = mock(AuditRetentionPurger.class);
    private final AuditLogger auditLogger = mock(AuditLogger.class);
    private final MeterRegistry registry = new SimpleMeterRegistry();
    private final AuditRetentionJob job = new AuditRetentionJob(parameters, schedule, purger, auditLogger,
            new AuditMetrics(registry), 100);

    /** What Backoffice answers for each organization: its PAR-16 or the failure. */
    private final Map<String, Object> par16 = new java.util.HashMap<>();

    @BeforeEach
    void listsOneOrganization() {
        when(schedule.completedByOrganization()).thenReturn(Map.of(ORG, archived(ORG, "expired")));
        // fetch() reads the organization of the open context, like the real client.
        when(parameters.fetch()).thenAnswer(call -> {
            Object answer = par16.get(ar.edu.utn.frc.tup.p4.shared.OrganizationContext.require());
            if (answer instanceof RuntimeException failure) {
                throw failure;
            }
            if (answer == null) {
                throw new IllegalStateException("no PAR-16 stubbed for this organization");
            }
            return answer;
        });
    }

    @Test
    @DisplayName("If Backoffice does not answer, nothing is deleted and the run is skipped")
    void unreachableBackofficeDeletesNothing() {
        par16.put(ORG, new GatewayCallException(
                new Details(Reason.UNAVAILABLE, "Backoffice", "GET", 503, "check"), null));

        assertThat(job.run()).isZero();

        verifyNoInteractions(purger, auditLogger);
        assertThat(runs("skipped", "backoffice_unavailable")).isEqualTo(1);
    }

    @Test
    @DisplayName("If PAR-16 is invalid, nothing is deleted and the run is skipped")
    void invalidParametersDeleteNothing() {
        par16.put(ORG, new InvalidRetentionParameterException("bad", null));

        assertThat(job.run()).isZero();

        verifyNoInteractions(purger, auditLogger);
        assertThat(runs("skipped", "invalid_parameters")).isEqualTo(1);
    }

    @Test
    @DisplayName("Only expired cohorts are purged; retained cohorts are untouched")
    void onlyExpiredCohortsArePurged() {
        par16.put(ORG, PERIODS);
        List<ArchivedCohort> archived = archived(ORG, "kept", "expired");
        when(schedule.completedByOrganization()).thenReturn(Map.of(ORG, archived));
        when(schedule.stages(archived, PERIODS)).thenReturn(List.of(stage("kept", RetentionStage.KEPT),
                stage("expired", RetentionStage.EXPIRED)));

        job.run();

        verify(purger, never()).purgeBatch(any(), eq(ORG), eq("kept"), anyInt());
        for (AuditRetentionTables.Table table : AuditRetentionTables.COVERED) {
            verify(purger).purgeBatch(table, ORG, "expired", 100);
        }
        assertThat(runs("completed", "none")).isEqualTo(1);
    }

    @Test
    @DisplayName("Full batches repeat and one audit line records the total per table and cohort")
    void purgesInBatchesAndAuditsTheTotal() {
        par16.put(ORG, PERIODS);
        when(schedule.stages(archived(ORG, "expired"), PERIODS))
                .thenReturn(List.of(stage("expired", RetentionStage.EXPIRED)));
        when(purger.purgeBatch(AUDIT_ENTRIES, ORG, "expired", 100)).thenReturn(100, 100, 30);

        assertThat(job.run()).isEqualTo(230);

        ArgumentCaptor<AuditEvent> line = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditLogger).recordNow(line.capture());
        assertThat(line.getValue().getAction()).isEqualTo(AuditRetentionJob.ACTION);
        assertThat(line.getValue().getDetails()).containsEntry("courseCohortId", "expired")
                .containsEntry("rows", 230L).containsEntry("auditEntries", 230L);
        assertThat(line.getValue().getAccountId()).as("the line never belongs to a cohort").isNull();
        assertThat(line.getValue().getReason()).isNull();
        assertThat(registry.get(AuditMetrics.RETENTION_ROWS).tag("table", "audit_entries").counter().count())
                .isEqualTo(230);
    }

    @Test
    @DisplayName("An empty cohort leaves no audit line on a repeated run")
    void anAlreadyEmptyCohortLeavesNoLine() {
        par16.put(ORG, PERIODS);
        when(schedule.stages(archived(ORG, "expired"), PERIODS))
                .thenReturn(List.of(stage("expired", RetentionStage.EXPIRED)));

        assertThat(job.run()).isZero();

        verify(auditLogger, never()).recordNow(any());
    }

    @Test
    @DisplayName("A database failure in one cohort does not stop the others")
    void aDatabaseFailureInOneCohortDoesNotStopTheOthers() {
        par16.put(ORG, PERIODS);
        List<ArchivedCohort> archived = archived(ORG, "broken", "fine");
        when(schedule.completedByOrganization()).thenReturn(Map.of(ORG, archived));
        when(schedule.stages(archived, PERIODS)).thenReturn(List.of(stage("broken", RetentionStage.EXPIRED),
                stage("fine", RetentionStage.EXPIRED)));
        when(purger.purgeBatch(any(), eq(ORG), eq("broken"), anyInt()))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        when(purger.purgeBatch(AUDIT_ENTRIES, ORG, "fine", 100)).thenReturn(5);

        assertThat(job.run()).isEqualTo(5);

        verify(purger).purgeBatch(AUDIT_ENTRIES, ORG, "fine", 100);
        assertThat(runs("failed", "database")).isEqualTo(1);
    }

    @Test
    @DisplayName("A cohort read failure deletes nothing and marks the run as failed")
    void aFailingCohortReadDeletesNothing() {
        when(schedule.completedByOrganization()).thenThrow(new DataAccessResourceFailureException("db down"));

        assertThat(job.run()).isZero();

        verifyNoInteractions(purger, auditLogger);
        assertThat(runs("failed", "database")).isEqualTo(1);
    }

    @Test
    @DisplayName("A PAR-16 outside the supported date range is invalid")
    void aRetentionOutOfTheDateRangeIsAnInvalidParameter() {
        RetentionParameters huge = new RetentionParameters(Integer.MAX_VALUE);
        AuditRetentionSchedule realSchedule = new AuditRetentionSchedule(
                () -> List.of(new ArchivedCohort(ORG, "cohort", ARCHIVED)));
        AuditRetentionJob withRealSchedule = new AuditRetentionJob(parameters, realSchedule, purger, auditLogger,
                new AuditMetrics(registry), 100);
        par16.put(ORG, huge);

        assertThat(withRealSchedule.run()).isZero();

        verifyNoInteractions(purger, auditLogger);
        assertThat(runs("skipped", "invalid_parameters")).isEqualTo(1);
    }

    @Test
    @DisplayName("A failure in the third table still records the completed deletions as interrupted")
    void aFailureInTheMiddleStillAuditsWhatWasDeleted() {
        AuditRetentionTables.Table second = AuditRetentionTables.COVERED.get(1);
        AuditRetentionTables.Table third = AuditRetentionTables.COVERED.get(2);
        par16.put(ORG, PERIODS);
        when(schedule.stages(archived(ORG, "expired"), PERIODS))
                .thenReturn(List.of(stage("expired", RetentionStage.EXPIRED)));
        when(purger.purgeBatch(AUDIT_ENTRIES, ORG, "expired", 100)).thenReturn(100, 7);
        when(purger.purgeBatch(second, ORG, "expired", 100)).thenReturn(3);
        when(purger.purgeBatch(third, ORG, "expired", 100)).thenThrow(new DataAccessResourceFailureException("db down"));

        assertThat(job.run()).isEqualTo(110);

        ArgumentCaptor<AuditEvent> line = ArgumentCaptor.forClass(AuditEvent.class);
        verify(auditLogger).recordNow(line.capture());
        assertThat(line.getValue().getReason()).isEqualTo(AuditRetentionJob.INTERRUPTED);
        assertThat(line.getValue().getDetails()).containsEntry("auditEntries", 107L)
                .containsEntry("auditEntriesAudit", 3L).containsEntry("rows", 110L)
                .doesNotContainKey("challengeSettlementsAudit");
        verify(purger, never()).purgeBatch(AuditRetentionTables.COVERED.get(3), ORG, "expired", 100);
        assertThat(runs("failed", "database")).isEqualTo(1);
    }

    @Test
    @DisplayName("Metrics start at zero with one series per table and run outcome")
    void seriesStartAtZero() {
        assertThat(registry.find(AuditMetrics.RETENTION_ROWS).counters())
                .hasSize(AuditRetentionTables.COVERED.size());
        assertThat(registry.find(AuditMetrics.RETENTION_RUNS).counters())
                .hasSize(AuditMetrics.RetentionRun.values().length)
                .allSatisfy(counter -> assertThat(counter.count()).isZero());
    }

    @Test
    @DisplayName("A batch size below one is rejected")
    void aBatchSizeBelowOneIsRejected() {
        assertThatThrownBy(() -> new AuditRetentionJob(parameters, schedule, purger, auditLogger,
                new AuditMetrics(new SimpleMeterRegistry()), 0)).isInstanceOf(IllegalArgumentException.class);
        verify(purger, never()).purgeBatch(any(), anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("Each organization uses its own PAR-16 value")
    void eachOrganizationUsesItsOwnRetention() {
        RetentionParameters tenYears = new RetentionParameters(10);
        List<ArchivedCohort> archivedA = archived(ORG, "a-cohort");
        List<ArchivedCohort> archivedB = archived(OTHER_ORG, "b-cohort");
        when(schedule.completedByOrganization()).thenReturn(Map.of(ORG, archivedA, OTHER_ORG, archivedB));
        par16.put(ORG, PERIODS);
        par16.put(OTHER_ORG, tenYears);
        when(schedule.stages(archivedA, PERIODS)).thenReturn(List.of(stage("a-cohort", RetentionStage.EXPIRED)));
        when(schedule.stages(archivedB, tenYears))
                .thenReturn(List.of(otherStage("b-cohort", RetentionStage.KEPT)));

        job.run();

        verify(schedule).stages(archivedA, PERIODS);
        verify(schedule).stages(archivedB, tenYears);
        for (AuditRetentionTables.Table table : AuditRetentionTables.COVERED) {
            verify(purger).purgeBatch(table, ORG, "a-cohort", 100);
        }
        verify(purger, never()).purgeBatch(any(), eq(OTHER_ORG), anyString(), anyInt());
        assertThat(runs("completed", "none")).isEqualTo(1);
    }

    @Test
    @DisplayName("An organization without PAR-16 is skipped while other organizations continue")
    void anOrganizationWithoutRetentionDoesNotStopTheOthers() {
        List<ArchivedCohort> archivedA = archived(ORG, "a-cohort");
        List<ArchivedCohort> archivedB = archived(OTHER_ORG, "b-cohort");
        when(schedule.completedByOrganization()).thenReturn(Map.of(OTHER_ORG, archivedB, ORG, archivedA));
        par16.put(OTHER_ORG, new GatewayCallException(
                new Details(Reason.NOT_FOUND, "Backoffice", "GET", 404, "no PAR-16"), null));
        par16.put(ORG, PERIODS);
        when(schedule.stages(archivedA, PERIODS))
                .thenReturn(List.of(stage("a-cohort", RetentionStage.EXPIRED)));
        when(purger.purgeBatch(AUDIT_ENTRIES, ORG, "a-cohort", 100)).thenReturn(4);

        assertThat(job.run()).isEqualTo(4);

        verify(schedule, never()).stages(eq(archivedB), any());
        verify(purger, never()).purgeBatch(any(), eq(OTHER_ORG), anyString(), anyInt());
        assertThat(runs("skipped", "backoffice_unavailable")).isEqualTo(1);
        assertThat(runs("completed", "none")).isZero();
    }

    @Test
    @DisplayName("A malformed organization id fails only that organization; the next one is purged")
    void aMalformedOrganizationDoesNotStopTheOthers() {
        List<ArchivedCohort> archivedA = archived(ORG, "a-cohort");
        Map<String, List<ArchivedCohort>> byOrganization = new java.util.LinkedHashMap<>();
        byOrganization.put("not-a-uuid", archived("not-a-uuid", "x-cohort"));
        byOrganization.put(ORG, archivedA);
        when(schedule.completedByOrganization()).thenReturn(byOrganization);
        par16.put(ORG, PERIODS);
        when(schedule.stages(archivedA, PERIODS))
                .thenReturn(List.of(stage("a-cohort", RetentionStage.EXPIRED)));
        when(purger.purgeBatch(AUDIT_ENTRIES, ORG, "a-cohort", 100)).thenReturn(4);

        assertThat(job.run()).isEqualTo(4);

        verify(parameters, times(1)).fetch();
        verify(purger, never()).purgeBatch(any(), eq("not-a-uuid"), anyString(), anyInt());
        assertThat(runs("failed", "unexpected")).isEqualTo(1);
        assertThat(runs("completed", "none")).isZero();
        assertThat(ar.edu.utn.frc.tup.p4.shared.OrganizationContext.current()).isEmpty();
    }

    @Test
    @DisplayName("An unexpected failure while evaluating one organization does not stop the next one")
    void anUnexpectedFailureDoesNotStopTheOthers() {
        List<ArchivedCohort> archivedA = archived(ORG, "a-cohort");
        List<ArchivedCohort> archivedB = archived(OTHER_ORG, "b-cohort");
        Map<String, List<ArchivedCohort>> byOrganization = new java.util.LinkedHashMap<>();
        byOrganization.put(OTHER_ORG, archivedB);
        byOrganization.put(ORG, archivedA);
        when(schedule.completedByOrganization()).thenReturn(byOrganization);
        par16.put(OTHER_ORG, PERIODS);
        when(schedule.stages(archivedB, PERIODS)).thenThrow(new IllegalStateException("bug"));
        par16.put(ORG, PERIODS);
        when(schedule.stages(archivedA, PERIODS))
                .thenReturn(List.of(stage("a-cohort", RetentionStage.EXPIRED)));
        when(purger.purgeBatch(AUDIT_ENTRIES, ORG, "a-cohort", 100)).thenReturn(4);

        assertThat(job.run()).isEqualTo(4);

        verify(purger, never()).purgeBatch(any(), eq(OTHER_ORG), anyString(), anyInt());
        assertThat(runs("failed", "unexpected")).isEqualTo(1);
    }

    @Test
    @DisplayName("PAR-16 lookup, deletion and audit writes use the organization's context")
    void theRunOfAnOrganizationRunsInsideItsContext() {
        java.util.List<java.util.Optional<String>> seen = new java.util.ArrayList<>();
        when(schedule.completedByOrganization()).thenReturn(Map.of(ORG, archived(ORG, "a-cohort")));
        doAnswer(call -> {
            seen.add(ar.edu.utn.frc.tup.p4.shared.OrganizationContext.current());
            return PERIODS;
        }).when(parameters).fetch();
        when(schedule.stages(archived(ORG, "a-cohort"), PERIODS))
                .thenReturn(List.of(stage("a-cohort", RetentionStage.EXPIRED)));
        when(purger.purgeBatch(AUDIT_ENTRIES, ORG, "a-cohort", 100)).thenAnswer(call -> {
            seen.add(ar.edu.utn.frc.tup.p4.shared.OrganizationContext.current());
            return 1;
        }).thenReturn(0);
        doAnswer(call -> {
            seen.add(ar.edu.utn.frc.tup.p4.shared.OrganizationContext.current());
            return null;
        }).when(auditLogger).recordNow(any(AuditEvent.class));

        job.run();

        assertThat(seen).containsOnly(java.util.Optional.of(ORG)).hasSize(3);
        assertThat(ar.edu.utn.frc.tup.p4.shared.OrganizationContext.current()).isEmpty();
    }

    private static CohortRetention otherStage(String cohortId, RetentionStage stage) {
        return new CohortRetention(new ArchivedCohort(OTHER_ORG, cohortId, ARCHIVED), ARCHIVED.plusYears(10), stage);
    }

    private static List<ArchivedCohort> archived(String organizationId, String... cohortIds) {
        return java.util.Arrays.stream(cohortIds)
                .map(cohortId -> new ArchivedCohort(organizationId, cohortId, ARCHIVED))
                .toList();
    }

    private static CohortRetention stage(String cohortId, RetentionStage stage) {
        return new CohortRetention(new ArchivedCohort(ORG, cohortId, ARCHIVED), ARCHIVED.plusYears(5), stage);
    }

    private double runs(String result, String reason) {
        return registry.get(AuditMetrics.RETENTION_RUNS).tag("result", result).tag("reason", reason).counter().count();
    }
}
