package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.configs.GatewayIdentityFilter;
import ar.edu.utn.frc.tup.p4.configs.SecurityConfig;
import ar.edu.utn.frc.tup.p4.controllers.accounts.CourseEconomyController;
import ar.edu.utn.frc.tup.p4.controllers.accounts.PlatformEconomyController;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseEconomyTimelineResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementEntry;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.CourseMovementsQuery;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyAccountsSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyCohortsSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyCoinsSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyGranularity;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyItemsSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyLivesSummary;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyStatus;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyTimelinePoint;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.EconomyWindow;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.MovementGrouping;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.MovementResource;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementEntryResponse;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.dtos.accounts.economy.PlatformEconomySummaryResponse;
import ar.edu.utn.frc.tup.p4.exceptions.GlobalExceptionHandler;
import ar.edu.utn.frc.tup.p4.services.accounts.CourseEconomyService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The economy routes over HTTP (tpi-accounting#373 and #374): the snake_case body the dashboard reads and
 * the 400 of an invalid query, with the shared ErrorApi body. Roles are in EndpointPermissionMatrixTest.
 */
@SpringBootTest(classes = CourseEconomyControllerTest.Web.class, properties = "app.accounts.queries-enabled=true")
@AutoConfigureMockMvc
class CourseEconomyControllerTest {
    static final String SUMMARY = "/api/accounting/courses/{courseId}/economy/summary";
    static final String TIMELINE = "/api/accounting/courses/{courseId}/economy/timeline";
    static final String PLATFORM_SUMMARY = "/api/accounting/economy/summary";
    static final String MOVEMENTS = "/api/accounting/courses/{courseId}/economy/movements";
    private static final String COURSE = "course-1";
    private static final String USER = "00000000-0000-4000-8000-0000000000a1";
    private static final Instant NOW = Instant.parse("2026-10-23T12:00:00Z");
    private static final Instant FROM = Instant.parse("2026-10-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-11-01T00:00:00Z");

    @Autowired
    private MockMvc mvc;
    @MockitoBean
    private CourseEconomyService economy;

    @Test
    void theSummaryTravelsInSnakeCase() throws Exception {
        when(economy.summary(COURSE, new EconomyWindow(FROM, TO))).thenReturn(new CourseEconomySummaryResponse(
                COURSE, NOW, FROM, TO, EconomyStatus.AVAILABLE, new EconomyAccountsSummary(40, 38),
                new EconomyCoinsSummary(new BigDecimal("12000.00"), new BigDecimal("7300.00"),
                        new BigDecimal("4700.00"), new BigDecimal("250.00"), new BigDecimal("117.00")),
                new EconomyLivesSummary(64, 3, new BigDecimal("2.39")), new EconomyItemsSummary(30, 12, 2, 9, 1)));

        mvc.perform(admin(get(SUMMARY, COURSE).param("from", "2026-10-01T00:00:00Z")
                        .param("to", "2026-11-01T00:00:00Z")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.course_id").value(COURSE))
                .andExpect(jsonPath("$.generated_at").value("2026-10-23T12:00:00Z"))
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.accounts.active").value(38))
                .andExpect(jsonPath("$.coins.in_circulation").value(4700.00))
                .andExpect(jsonPath("$.coins.average_per_student").value(117.00))
                .andExpect(jsonPath("$.lives.lost_total").value(64))
                .andExpect(jsonPath("$.lives.students_without_lives").value(3))
                .andExpect(jsonPath("$.items.available").value(30))
                .andExpect(jsonPath("$.items.equipped").value(12))
                .andExpect(jsonPath("$.items.consumed").value(9))
                .andExpect(jsonPath("$.items.revoked").value(1))
                .andExpect(jsonPath("$.coins.inCirculation").doesNotExist());
    }

    @Test
    void theMovementsTravelInSnakeCaseWithTheEntryOfTheStudentHistory() throws Exception {
        UUID reversal = UUID.randomUUID();
        UUID original = UUID.randomUUID();
        CourseMovementEntry coins = new CourseMovementEntry(MovementResource.COINS, "student-1",
                new LedgerEntryView(reversal, new BigDecimal("-150.00"), new BigDecimal("1180.00"),
                        CoinMovementType.COINS_REVERSAL, "attempt-1", "Entrega duplicada", NOW, original, null),
                null, null, ActorRole.PROFESSOR, null, "undo:attempt-1");
        CourseMovementEntry item = new CourseMovementEntry(MovementResource.ITEMS, "student-2", null, null,
                new ItemMovementEntryResponse(UUID.randomUUID(), UUID.randomUUID(), "Escudo", "SHIELD",
                        ItemTransitionType.RESOLVED, 0, 2, "attempt-2", "order-1", NOW), null, null, null);
        when(economy.movements(eq(COURSE), any())).thenReturn(new CourseMovementsPage(List.of(coins, item), 0, 20,
                2, 1));

        mvc.perform(admin(get(MOVEMENTS, COURSE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].resource").value("COINS"))
                .andExpect(jsonPath("$.content[0].student_id").value("student-1"))
                .andExpect(jsonPath("$.content[0].coins.balance_after").value(1180.00))
                .andExpect(jsonPath("$.content[0].coins.reversion_of_id").value(original.toString()))
                .andExpect(jsonPath("$.content[0].requested_by_role").value("PROFESSOR"))
                .andExpect(jsonPath("$.content[0].transaction_ref").value("undo:attempt-1"))
                .andExpect(jsonPath("$.content[0].lives").doesNotExist())
                .andExpect(jsonPath("$.content[1].item.remaining_uses_after").value(0))
                .andExpect(jsonPath("$.content[1].item.item_name").value("Escudo"))
                .andExpect(jsonPath("$.total_elements").value(2))
                .andExpect(jsonPath("$.total_pages").value(1))
                .andExpect(jsonPath("$.content[0].studentId").doesNotExist())
                .andExpect(jsonPath("$.totalElements").doesNotExist());
    }

    @Test
    void theMovementFiltersAreRepeatableAndCaseInsensitive() throws Exception {
        when(economy.movements(eq(COURSE), any())).thenReturn(new CourseMovementsPage(List.of(), 2, 50, 0, 0));

        mvc.perform(admin(get(MOVEMENTS, COURSE).param("page", "2").param("size", "50")
                        .param("resource", "coins").param("movement_type", "coins_reversal")
                        .param("movement_type", "LIFE_REVERSAL").param("movement_type", "RESOLVED")
                        .param("student_id", "student-1").param("student_id", "student-2")))
                .andExpect(status().isOk());

        ArgumentCaptor<CourseMovementsQuery> query = ArgumentCaptor.forClass(CourseMovementsQuery.class);
        verify(economy).movements(eq(COURSE), query.capture());
        assertEquals(2, query.getValue().page());
        assertEquals(50, query.getValue().size());
        assertEquals(Set.of(MovementResource.COINS), query.getValue().resources());
        assertEquals(Set.of(CoinMovementType.COINS_REVERSAL), query.getValue().coinTypes());
        assertEquals(Set.of(LifeMovementType.LIFE_REVERSAL), query.getValue().lifeTypes());
        assertEquals(Set.of(ItemTransitionType.RESOLVED), query.getValue().itemTypes());
        assertEquals(Set.of("student-1", "student-2"), query.getValue().studentIds());
    }

    @Test
    void groupTransactionPagesByWholeTransactionsAndWithoutItTheyArePagedByEntry() throws Exception {
        when(economy.movements(eq(COURSE), any())).thenReturn(new CourseMovementsPage(List.of(), 0, 20, 0, 0));

        mvc.perform(admin(get(MOVEMENTS, COURSE).param("group", "Transaction"))).andExpect(status().isOk());
        mvc.perform(admin(get(MOVEMENTS, COURSE))).andExpect(status().isOk());

        ArgumentCaptor<CourseMovementsQuery> query = ArgumentCaptor.forClass(CourseMovementsQuery.class);
        verify(economy, times(2)).movements(eq(COURSE), query.capture());
        assertEquals(MovementGrouping.TRANSACTION, query.getAllValues().get(0).grouping());
        assertEquals(MovementGrouping.ENTRY, query.getAllValues().get(1).grouping());
    }

    @Test
    void anUnknownGroupIs400WithTheParameter() throws Exception {
        mvc.perform(admin(get(MOVEMENTS, COURSE).param("group", "student")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.errors[0].field").value("group"));

        verifyNoInteractions(economy);
    }

    @Test
    void anUnknownMovementTypeIs400WithTheParameter() throws Exception {
        mvc.perform(admin(get(MOVEMENTS, COURSE).param("movement_type", "PURCHASE")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.errors[0].field").value("movement_type"));

        verifyNoInteractions(economy);
    }

    @Test
    void anUnknownResourceIs400WithTheParameter() throws Exception {
        mvc.perform(admin(get(MOVEMENTS, COURSE).param("resource", "XP")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("resource"));

        verifyNoInteractions(economy);
    }

    @Test
    void aMovementsPageOverTheMaximumIs400() throws Exception {
        mvc.perform(admin(get(MOVEMENTS, COURSE).param("size", "101")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("size"));

        verifyNoInteractions(economy);
    }

    @Test
    void theTimelineReadsTheGranularityCaseInsensitivelyAndTravelsInSnakeCase() throws Exception {
        when(economy.timeline(eq(COURSE), eq(EconomyGranularity.MONTH), any())).thenReturn(
                new CourseEconomyTimelineResponse(COURSE, NOW, EconomyGranularity.MONTH, null, null,
                        EconomyStatus.AVAILABLE, List.of(new EconomyTimelinePoint("2026-10",
                        new BigDecimal("900.00"), new BigDecimal("600.00"), 7))));

        mvc.perform(admin(get(TIMELINE, COURSE).param("granularity", "month")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points[0].period").value("2026-10"))
                .andExpect(jsonPath("$.points[0].coins_earned").value(900.00))
                .andExpect(jsonPath("$.points[0].coins_spent").value(600.00))
                .andExpect(jsonPath("$.points[0].lives_lost").value(7));

        verify(economy).timeline(COURSE, EconomyGranularity.MONTH, new EconomyWindow(null, null));
    }

    @Test
    void anUnknownGranularityIs400WithTheParameter() throws Exception {
        mvc.perform(admin(get(TIMELINE, COURSE).param("granularity", "year")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.errors[0].field").value("granularity"));

        verifyNoInteractions(economy);
    }

    @Test
    void aDateWithoutZoneIs400() throws Exception {
        mvc.perform(admin(get(SUMMARY, COURSE).param("from", "2026-10-01T00:00:00")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.errors[0].field").value("from"));

        verifyNoInteractions(economy);
    }

    @Test
    void anInvertedWindowIs400() throws Exception {
        mvc.perform(admin(get(SUMMARY, COURSE).param("from", "2026-11-01T00:00:00Z")
                        .param("to", "2026-10-01T00:00:00Z")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.errors[0].field").value("from"));

        verifyNoInteractions(economy);
    }

    @Test
    void thePlatformSummaryTravelsInSnakeCaseWithoutAnyIdentity() throws Exception {
        when(economy.platformSummary(new EconomyWindow(FROM, null))).thenReturn(new PlatformEconomySummaryResponse(
                NOW, FROM, null, EconomyStatus.AVAILABLE, new EconomyCohortsSummary(12),
                new EconomyAccountsSummary(400, 380),
                new EconomyCoinsSummary(new BigDecimal("120000.00"), new BigDecimal("73000.00"),
                        new BigDecimal("47000.00"), new BigDecimal("2500.00"), new BigDecimal("117.00")),
                new EconomyLivesSummary(640, 30, new BigDecimal("2.39"))));

        mvc.perform(admin(get(PLATFORM_SUMMARY).param("from", "2026-10-01T00:00:00Z")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.generated_at").value("2026-10-23T12:00:00Z"))
                .andExpect(jsonPath("$.cohorts.with_accounts").value(12))
                .andExpect(jsonPath("$.accounts.total").value(400))
                .andExpect(jsonPath("$.coins.in_circulation").value(47000.00))
                .andExpect(jsonPath("$.lives.lost_total").value(640))
                .andExpect(jsonPath("$.course_id").doesNotExist())
                .andExpect(jsonPath("$.cohorts.withAccounts").doesNotExist());
    }

    @Test
    void anInvertedPlatformWindowIs400() throws Exception {
        mvc.perform(admin(get(PLATFORM_SUMMARY).param("from", "2026-11-01T00:00:00Z")
                        .param("to", "2026-10-01T00:00:00Z")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.errors[0].field").value("from"));

        verifyNoInteractions(economy);
    }

    static MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder builder) {
        return builder.header("X-Principal-Type", "user").header("X-User-Id", USER).header("X-User-Roles", "ADMIN");
    }

    /** The economy controller with the real security chain and error handling. */
    @Configuration
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class, FlywayAutoConfiguration.class,
            DataJpaRepositoriesAutoConfiguration.class})
    @Import({CourseEconomyController.class, PlatformEconomyController.class, SecurityConfig.class,
            GatewayIdentityFilter.class,
            GlobalExceptionHandler.class})
    static class Web {
    }
}
