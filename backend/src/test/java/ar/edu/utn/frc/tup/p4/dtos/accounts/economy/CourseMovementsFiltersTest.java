package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The filters of the cohort movements added so the front can ask the server for one page
 * (docs/plan-paginacion-servidor.md, P2): {@code match}, {@code direction}, {@code min_amount}
 * and {@code max_amount}. Without them the query is the one of always.
 */
class CourseMovementsFiltersTest {

    @Test
    void withoutTheNewParametersTheQueryMatchesBothFiltersAndHasNoCoinsFilter() {
        CourseMovementsQuery query = base().matching(null).withCoins(CoinsAmountFilter.of(null, " ", ""));

        assertThat(query.match()).isEqualTo(MovementMatch.ALL);
        assertThat(query.coins()).isSameAs(CoinsAmountFilter.NONE);
        assertThat(query.coins().isActive()).isFalse();
    }

    @Test
    void withMatchAllAResourceAndATypeOfAnotherLedgerListNothing() {
        CourseMovementsQuery query = CourseMovementsQuery.of(0, 20, null, null, List.of("LIVES"),
                List.of("COINS_REVERSAL"), null);

        for (MovementResource resource : MovementResource.values()) {
            assertThat(query.includes(resource)).isFalse();
        }
    }

    @Test
    void withMatchAnyTheResourceAskedForListsEveryKindAndTheTypeItsOwnLedger() {
        CourseMovementsQuery query = CourseMovementsQuery.of(0, 20, null, null, List.of("LIVES"),
                List.of("COINS_REVERSAL"), null).matching(" Any ");

        assertThat(query.includes(MovementResource.LIVES)).isTrue();
        assertThat(query.filtersTypes(MovementResource.LIVES)).isFalse();
        assertThat(query.includes(MovementResource.COINS)).isTrue();
        assertThat(query.filtersTypes(MovementResource.COINS)).isTrue();
        assertThat(query.includes(MovementResource.ITEMS)).isFalse();
    }

    @Test
    void withMatchAnyAResourceThatAlsoHasTypesListsEveryKindOfIt() {
        CourseMovementsQuery query = CourseMovementsQuery.of(0, 20, null, null, List.of("COINS"),
                List.of("COINS_REVERSAL", "CHALLENGE_DEDUCT"), null).matching("any");

        assertThat(query.filtersTypes(MovementResource.COINS)).isFalse();
        assertThat(query.includes(MovementResource.LIVES)).isTrue();
        assertThat(query.filtersTypes(MovementResource.LIVES)).isTrue();
    }

    @Test
    void anUnknownMatchIsABadRequestNamingTheParameter() {
        assertThatThrownBy(() -> base().matching("some"))
                .isInstanceOf(InvalidHistoryQueryException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getFieldErrors().get(0).field())
                        .isEqualTo("match"));
    }

    @Test
    void theCoinsFilterReadsTheDirectionAnyCaseAndTheBoundsAsDecimals() {
        CoinsAmountFilter filter = CoinsAmountFilter.of(" Debit ", "10", "50.5");

        assertThat(filter.direction()).isEqualTo(CoinsDirection.DEBIT);
        assertThat(filter.minAmount()).isEqualByComparingTo("10");
        assertThat(filter.maxAmount()).isEqualByComparingTo(new BigDecimal("50.5"));
        assertThat(filter.isActive()).isTrue();
    }

    @Test
    void anInvalidCoinsFilterIsABadRequestNamingTheParameter() {
        assertField(() -> CoinsAmountFilter.of("both", null, null), "direction");
        assertField(() -> CoinsAmountFilter.of(null, "ten", null), "min_amount");
        assertField(() -> CoinsAmountFilter.of(null, null, "-1"), "max_amount");
        assertField(() -> CoinsAmountFilter.of(null, "1e20", null), "min_amount");
        assertField(() -> CoinsAmountFilter.of(null, "50", "10"), "min_amount");
    }

    private static void assertField(Runnable parse, String field) {
        assertThatThrownBy(parse::run)
                .isInstanceOf(InvalidHistoryQueryException.class)
                .satisfies(error -> assertThat(((BusinessException) error).getFieldErrors().get(0).field())
                        .isEqualTo(field));
    }

    private static CourseMovementsQuery base() {
        return CourseMovementsQuery.of(0, 20, null, null, null, null, null);
    }
}
