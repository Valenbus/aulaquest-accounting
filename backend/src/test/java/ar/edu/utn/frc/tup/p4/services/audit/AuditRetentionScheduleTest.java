package ar.edu.utn.frc.tup.p4.services.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.ArchivedCohort;
import ar.edu.utn.frc.tup.p4.dtos.audit.CohortRetention;
import ar.edu.utn.frc.tup.p4.dtos.audit.RetentionParameters;
import ar.edu.utn.frc.tup.p4.dtos.audit.RetentionStage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;

/**
 * Retention schedule behavior: cohorts expire PAR-16 years after archive completion; there is no
 * warning period, and the exact expiry instant counts as expired.
 */
class AuditRetentionScheduleTest {

    private static final String ORG_A = "11111111-1111-4111-8111-111111111111";
    private static final String ORG_B = "22222222-2222-4222-8222-222222222222";
    private static final RetentionParameters FIVE_YEARS = new RetentionParameters(5);
    private static final LocalDateTime ARCHIVED = LocalDateTime.of(2026, 12, 20, 3, 0);
    private static final ArchivedCohort COHORT = new ArchivedCohort(ORG_A, "cohort-2026", ARCHIVED);

    @Test
    @DisplayName("Expiry is the archive completion time plus PAR-16 years")
    void expiryComesFromTheRetentionYears() {
        CohortRetention retention = AuditRetentionSchedule.stageOf(COHORT, FIVE_YEARS, ARCHIVED);

        assertThat(retention.expiresAt()).isEqualTo(LocalDateTime.of(2031, 12, 20, 3, 0));
        assertThat(retention.stage()).isEqualTo(RetentionStage.KEPT);
    }

    @Test
    @DisplayName("A cohort is retained until the exact expiry instant")
    void expiryStartsAtItsExactInstant() {
        LocalDateTime expiresAt = LocalDateTime.of(2031, 12, 20, 3, 0);

        assertThat(stageAt(expiresAt.minusNanos(1))).isEqualTo(RetentionStage.KEPT);
        assertThat(stageAt(expiresAt)).isEqualTo(RetentionStage.EXPIRED);
        assertThat(stageAt(expiresAt.plusYears(3))).isEqualTo(RetentionStage.EXPIRED);
    }

    @Test
    @DisplayName("A leap-day archive expires on February 28 in a non-leap year")
    void leapDayArchiveExpiresOnTheLastDayOfFebruary() {
        ArchivedCohort leap = new ArchivedCohort(ORG_A, "cohort-leap", LocalDateTime.of(2028, 2, 29, 12, 0));

        assertThat(AuditRetentionSchedule.stageOf(leap, new RetentionParameters(1), leap.archivedAt()).expiresAt())
                .isEqualTo(LocalDateTime.of(2029, 2, 28, 12, 0));
    }

    @Test
    @DisplayName("Stages use the UTC clock and preserve the supplied cohort order")
    void stagesUsesTheClockAndKeepsTheReaderOrder() {
        ArchivedCohort old = new ArchivedCohort(ORG_A, "cohort-old", LocalDateTime.of(2020, 3, 1, 0, 0));
        ArchivedCohort recent = new ArchivedCohort(ORG_A, "cohort-recent", LocalDateTime.of(2025, 7, 1, 0, 0));
        Clock clock = Clock.fixed(Instant.parse("2026-10-22T12:00:00Z"), ZoneOffset.UTC);
        AuditRetentionSchedule schedule = new AuditRetentionSchedule(() -> List.of(old, recent), clock);

        assertThat(schedule.stages(List.of(old, recent), FIVE_YEARS))
                .extracting(retention -> retention.cohort().courseCohortId(), CohortRetention::stage)
                .containsExactly(
                        tuple("cohort-old", RetentionStage.EXPIRED),
                        tuple("cohort-recent", RetentionStage.KEPT));
    }

    @Test
    @DisplayName("Completed archives are grouped by organization from one reader snapshot")
    void completedArchivesAreGroupedFromOneReaderSnapshot() {
        ArchivedCohort a1 = new ArchivedCohort(ORG_A, "cohort-a1", LocalDateTime.of(2020, 3, 1, 0, 0));
        ArchivedCohort b1 = new ArchivedCohort(ORG_B, "cohort-b1", LocalDateTime.of(2020, 3, 2, 0, 0));
        ArchivedCohort a2 = new ArchivedCohort(ORG_A, "cohort-a2", LocalDateTime.of(2020, 3, 3, 0, 0));
        Clock clock = Clock.fixed(Instant.parse("2026-10-22T12:00:00Z"), ZoneOffset.UTC);
        AtomicInteger reads = new AtomicInteger();
        AuditRetentionSchedule schedule = new AuditRetentionSchedule(() -> {
            reads.incrementAndGet();
            return List.of(a1, b1, a2);
        }, clock);

        Map<String, List<ArchivedCohort>> grouped = schedule.completedByOrganization();

        assertThat(grouped.keySet()).containsExactly(ORG_A, ORG_B);
        assertThat(grouped.get(ORG_A)).containsExactly(a1, a2);
        assertThat(grouped.get(ORG_B)).containsExactly(b1);
        assertThat(reads).hasValue(1);
        assertThatThrownBy(() -> grouped.get(ORG_A).add(a2)).as("immutable lists")
                .isInstanceOf(UnsupportedOperationException.class);
    }

    private static RetentionStage stageAt(LocalDateTime now) {
        return AuditRetentionSchedule.stageOf(COHORT, FIVE_YEARS, now).stage();
    }
}
