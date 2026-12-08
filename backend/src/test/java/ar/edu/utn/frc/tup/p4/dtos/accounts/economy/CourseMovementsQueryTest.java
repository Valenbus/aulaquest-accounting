package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Pure unit tests for the query parsing and resource-inclusion rules of the course movements feed. */
class CourseMovementsQueryTest {

    private static final String UUID_A = "123e4567-e89b-12d3-a456-426614174000";

    private static CourseMovementsQuery base() {
        return CourseMovementsQuery.of(0, 20, null, null, null, null, null);
    }

    private static String firstField(Throwable error) {
        return ((BusinessException) error).getFieldErrors().get(0).field();
    }

    @Test
    void ofWithNoFiltersIncludesEveryResourceAndGroupsByEntry() {
        CourseMovementsQuery query = base();

        for (MovementResource resource : MovementResource.values()) {
            assertThat(query.includes(resource)).isTrue();
        }
        assertThat(query.grouping()).isEqualTo(MovementGrouping.ENTRY);
        assertThat(query.from()).isNull();
        assertThat(query.to()).isNull();
    }

    @Test
    void ofParsesResourcesCaseInsensitivelyAndTrimsWhitespace() {
        CourseMovementsQuery query = CourseMovementsQuery.of(0, 20, null, null,
                List.of(" coins ", "Lives"), null, null);

        assertThat(query.resources()).containsExactlyInAnyOrder(MovementResource.COINS, MovementResource.LIVES);
        assertThat(query.includes(MovementResource.ITEMS)).isFalse();
    }

    @Test
    void ofRoutesEachMovementTypeToItsOwnResourceBucket() {
        CourseMovementsQuery query = CourseMovementsQuery.of(0, 20, null, null, null,
                List.of("challenge_credit", "LIFE_REVERSAL", "Expired"), null);

        assertThat(query.coinTypes()).containsExactly(CoinMovementType.CHALLENGE_CREDIT);
        assertThat(query.lifeTypes()).containsExactly(LifeMovementType.LIFE_REVERSAL);
        assertThat(query.itemTypes()).containsExactly(ItemTransitionType.EXPIRED);
    }

    @Test
    void ofRejectsUnknownMovementType() {
        assertThatThrownBy(() -> CourseMovementsQuery.of(0, 20, null, null, null, List.of("NOPE"), null))
                .isInstanceOf(InvalidHistoryQueryException.class)
                .satisfies(e -> assertThat(firstField(e)).isEqualTo("movement_type"));
    }

    @Test
    void ofRejectsBlankOrNullResourceEntries() {
        assertThatThrownBy(() -> CourseMovementsQuery.of(0, 20, null, null, List.of(" "), null, null))
                .isInstanceOf(InvalidHistoryQueryException.class);
        List<String> withNull = Arrays.asList((String) null);
        assertThatThrownBy(() -> CourseMovementsQuery.of(0, 20, null, null, withNull, null, null))
                .isInstanceOf(InvalidHistoryQueryException.class);
    }

    @Test
    void ofRejectsUnknownResource() {
        assertThatThrownBy(() -> CourseMovementsQuery.of(0, 20, null, null, List.of("gems"), null, null))
                .isInstanceOf(InvalidHistoryQueryException.class)
                .hasMessageContaining("resource");
    }

    @Test
    void ofTrimsAndDeduplicatesStudentIds() {
        CourseMovementsQuery query = CourseMovementsQuery.of(0, 20, null, null, null, null,
                List.of(" s2 ", "s1", "s2"));

        assertThat(query.studentIds()).containsExactlyInAnyOrder("s1", "s2");
    }

    @Test
    void ofRejectsBlankStudentIdAndIdsLongerThanTheIdentifierLength() {
        assertThatThrownBy(() -> CourseMovementsQuery.of(0, 20, null, null, null, null, List.of("  ")))
                .isInstanceOf(InvalidHistoryQueryException.class);
        List<String> tooLong = List.of("x".repeat(37));
        assertThatThrownBy(() -> CourseMovementsQuery.of(0, 20, null, null, null, null, tooLong))
                .isInstanceOf(InvalidHistoryQueryException.class);
        // exactly 36 characters is still valid
        assertThat(CourseMovementsQuery.of(0, 20, null, null, null, null, List.of("x".repeat(36))).studentIds())
                .hasSize(1);
    }

    @Test
    void ofAcceptsExactlyMaxStudentsButRejectsOneMore() {
        List<String> max = IntStream.range(0, CourseMovementsQuery.MAX_STUDENTS)
                .mapToObj(i -> "s" + i).collect(Collectors.toList());
        assertThat(CourseMovementsQuery.of(0, 20, null, null, null, null, max).studentIds())
                .hasSize(CourseMovementsQuery.MAX_STUDENTS);

        List<String> tooMany = IntStream.rangeClosed(0, CourseMovementsQuery.MAX_STUDENTS)
                .mapToObj(i -> "s" + i).collect(Collectors.toList());
        assertThatThrownBy(() -> CourseMovementsQuery.of(0, 20, null, null, null, null, tooMany))
                .isInstanceOf(InvalidHistoryQueryException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getErrorCode())
                        .isEqualTo(ApiErrorCode.INVALID_QUERY));
    }

    @Test
    void ofConvertsZonedBoundsToInstantsAndRejectsInvertedOrEmptyWindow() {
        ZonedDateTime from = ZonedDateTime.parse("2026-01-01T00:00:00-03:00");
        ZonedDateTime to = ZonedDateTime.parse("2026-01-02T00:00:00-03:00");

        CourseMovementsQuery query = CourseMovementsQuery.of(0, 20, from, to, null, null, null);
        assertThat(query.from()).isEqualTo(from.toInstant());
        assertThat(query.to()).isEqualTo(to.toInstant());

        assertThatThrownBy(() -> CourseMovementsQuery.of(0, 20, to, from, null, null, null))
                .isInstanceOf(InvalidHistoryQueryException.class);
        assertThatThrownBy(() -> CourseMovementsQuery.of(0, 20, from, from, null, null, null))
                .isInstanceOf(InvalidHistoryQueryException.class);
    }

    @Test
    void ofDelegatesPagingValidationToLedgerHistoryQuery() {
        assertThatThrownBy(() -> CourseMovementsQuery.of(-1, 20, null, null, null, null, null))
                .isInstanceOf(InvalidHistoryQueryException.class);
        assertThatThrownBy(() -> CourseMovementsQuery.of(0, 0, null, null, null, null, null))
                .isInstanceOf(InvalidHistoryQueryException.class);
        assertThatThrownBy(() -> CourseMovementsQuery.of(0, 101, null, null, null, null, null))
                .isInstanceOf(InvalidHistoryQueryException.class);
    }

    @Test
    void groupedByAcceptsTransactionCaseInsensitivelyAndDefaultsOtherwise() {
        assertThat(base().groupedBy(null).grouping()).isEqualTo(MovementGrouping.ENTRY);
        assertThat(base().groupedBy("  ").grouping()).isEqualTo(MovementGrouping.ENTRY);
        assertThat(base().groupedBy(" Transaction ").grouping()).isEqualTo(MovementGrouping.TRANSACTION);
    }

    @Test
    void groupedByRejectsUnknownGrouping() {
        assertThatThrownBy(() -> base().groupedBy("entry"))
                .isInstanceOf(InvalidHistoryQueryException.class)
                .satisfies(e -> assertThat(firstField(e)).isEqualTo("group"));
    }

    @Test
    void performedByCanonicalizesUuidsAndDeduplicates() {
        CourseMovementsQuery query = base().performedBy(List.of(UUID_A.toUpperCase(), " " + UUID_A + " "));

        assertThat(query.requestedBy()).containsExactly(UUID_A);
    }

    @Test
    void performedByRejectsMalformedUuid() {
        assertThatThrownBy(() -> base().performedBy(List.of("not-a-uuid")))
                .isInstanceOf(InvalidHistoryQueryException.class)
                .satisfies(e -> assertThat(firstField(e)).isEqualTo("requested_by"));
    }

    @Test
    void performedByRejectsMoreThanMaxPeople() {
        List<String> uuids = IntStream.rangeClosed(0, CourseMovementsQuery.MAX_STUDENTS)
                .mapToObj(i -> new UUID(0L, i).toString()).collect(Collectors.toList());

        assertThatThrownBy(() -> base().performedBy(uuids)).isInstanceOf(InvalidHistoryQueryException.class);
    }

    @Test
    void performedByExcludesItemsBecauseItemMovementsHaveNoRequester() {
        CourseMovementsQuery query = base().performedBy(List.of(UUID_A));

        assertThat(query.includes(MovementResource.ITEMS)).isFalse();
        assertThat(query.includes(MovementResource.COINS)).isTrue();
        assertThat(query.includes(MovementResource.LIVES)).isTrue();
    }

    @Test
    void movementTypeFilterOnlyIncludesResourcesThatOwnAnAskedType() {
        CourseMovementsQuery query = CourseMovementsQuery.of(0, 20, null, null, null,
                List.of("MANUAL_GRANT_CREDIT"), null);

        assertThat(query.includes(MovementResource.COINS)).isTrue();
        assertThat(query.includes(MovementResource.LIVES)).isFalse();
        assertThat(query.includes(MovementResource.ITEMS)).isFalse();
        assertThat(query.typesOf(MovementResource.COINS)).containsExactly("MANUAL_GRANT_CREDIT");
        assertThat(query.typesOf(MovementResource.LIVES)).isEmpty();
    }

    @Test
    void explicitResourceListExcludesResourcesNotRequestedEvenIfTheyOwnTheType() {
        CourseMovementsQuery query = CourseMovementsQuery.of(0, 20, null, null, List.of("lives"),
                List.of("MANUAL_GRANT_CREDIT"), null);

        // COINS owns the type but was not requested; LIVES was requested but owns no asked type.
        assertThat(query.includes(MovementResource.COINS)).isFalse();
        assertThat(query.includes(MovementResource.LIVES)).isFalse();
    }

    @Test
    void collectionsAreImmutable() {
        CourseMovementsQuery query = base();

        assertThatThrownBy(() -> query.studentIds().add("x")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> query.resources().add(MovementResource.COINS))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
