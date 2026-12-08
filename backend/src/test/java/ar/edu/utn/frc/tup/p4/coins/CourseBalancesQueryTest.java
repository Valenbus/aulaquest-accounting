package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalanceStatus;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalancesQuery;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidHistoryQueryException;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CourseBalancesQueryTest {

    @Test
    void listsTheActiveAccountsByDefault() {
        CourseBalancesQuery query = CourseBalancesQuery.of(0, 100, null, null);

        assertEquals(CourseBalanceStatus.ACTIVE, query.status());
        assertEquals(Set.of(), query.studentIds());
    }

    @Test
    void readsTheStudentsAndTheStatus() {
        CourseBalancesQuery query = CourseBalancesQuery.of(1, 10, List.of(" a ", "b", "a"), "inactive");

        assertEquals(Set.of("a", "b"), query.studentIds());
        assertEquals(CourseBalanceStatus.INACTIVE, query.status());
    }

    @Test
    void refusesAnInvalidValueOrPage() {
        assertThrows(InvalidHistoryQueryException.class, () -> CourseBalancesQuery.of(0, 10, null, "CLOSED"));
        assertThrows(InvalidHistoryQueryException.class, () -> CourseBalancesQuery.of(0, 10, List.of(" "), null));
        assertThrows(InvalidHistoryQueryException.class, () -> CourseBalancesQuery.of(0, 101, null, null));
        assertThrows(InvalidHistoryQueryException.class, () -> CourseBalancesQuery.of(-1, 10, null, null));
        List<String> tooMany = Collections.nCopies(101, "x").stream()
                .map(value -> value + Math.random()).toList();
        assertThrows(InvalidHistoryQueryException.class, () -> CourseBalancesQuery.of(0, 10, tooMany, null));
    }
}
