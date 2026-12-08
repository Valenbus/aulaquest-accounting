package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.authz.ServiceTokenUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldParametersBootstrap;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldParametersCache;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldParametersRefresher;
import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The startup load reads each key's effective value for every organization with accounts. */
class HoldParametersBootstrapTest {
    private static final String ORGANIZATION = "7b1f9a2c-3d4e-4f50-8a6b-9c0d1e2f3a4b";
    private static final int KEYS = HoldParametersCache.KEYS.size();

    private HoldParametersRefresher refresher;
    private CoinHoldRepository holds;
    private HoldParametersBootstrap bootstrap;
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CoinHoldMetrics metrics = new CoinHoldMetrics(registry);

    @BeforeEach
    void setUp() {
        refresher = mock(HoldParametersRefresher.class);
        holds = mock(CoinHoldRepository.class);
        TracePropagation tracing = mock(TracePropagation.class);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return null;
        }).when(tracing).newTrace(anyString(), any());
        bootstrap = new HoldParametersBootstrap(refresher, holds, tracing, metrics);
    }

    @Test
    @DisplayName("Lee las tres claves efectivas de cada organizacion con cuentas")
    void readsTheEffectiveValuesOfEachOrganization() {
        when(holds.findOrganizationsWithAccounts()).thenReturn(List.of(ORGANIZATION));

        bootstrap.afterSingletonsInstantiated();

        verify(refresher, never()).refresh(isNull(), anyString());
        verify(refresher, times(KEYS)).refresh(eq(ORGANIZATION), anyString());
    }

    @Test
    @DisplayName("Si una organizacion falla, saltea sus claves restantes y refresca la siguiente")
    void aFailedOrganizationDoesNotStopTheFollowingOnes() {
        String failing = "22222222-2222-4222-8222-222222222222";
        String following = "33333333-3333-4333-8333-333333333333";
        when(holds.findOrganizationsWithAccounts()).thenReturn(List.of(failing, following));
        when(refresher.refresh(eq(failing), anyString())).thenThrow(new IllegalStateException("forbidden"));

        bootstrap.afterSingletonsInstantiated();

        verify(refresher, times(1)).refresh(eq(failing), anyString());
        verify(refresher, times(KEYS)).refresh(eq(following), anyString());
    }

    @Test
    @DisplayName("Si Backoffice no contesta, se saltean las claves restantes sin frenar el arranque")
    void aFailedReadSkipsTheRemainingKeysWithoutStoppingTheStartup() {
        when(holds.findOrganizationsWithAccounts()).thenReturn(List.of(ORGANIZATION));
        when(refresher.refresh(any(), anyString())).thenThrow(new IllegalStateException("down"));

        bootstrap.afterSingletonsInstantiated();

        verify(refresher, times(1)).refresh(any(), anyString());
    }

    @Test
    @DisplayName("Si no se pueden listar las organizaciones, no lee ningun valor")
    void withoutTheOrganizationsNothingIsRead() {
        when(holds.findOrganizationsWithAccounts()).thenThrow(new IllegalStateException("db down"));

        bootstrap.afterSingletonsInstantiated();

        verifyNoInteractions(refresher);
    }

    @Test
    @DisplayName("Si Backoffice no esta disponible, corta la corrida sin esperar a cada organizacion")
    void anUnavailableBackofficeStopsTheRun() {
        String first = "22222222-2222-4222-8222-222222222222";
        String second = "33333333-3333-4333-8333-333333333333";
        when(holds.findOrganizationsWithAccounts()).thenReturn(List.of(first, second));
        when(refresher.refresh(eq(first), anyString()))
                .thenThrow(failure(GatewayCallException.Reason.UNAVAILABLE));

        bootstrap.afterSingletonsInstantiated();

        verify(refresher, times(1)).refresh(eq(first), anyString());
        verify(refresher, never()).refresh(eq(second), anyString());
    }

    @Test
    @DisplayName("Un rechazo propio de una organizacion no corta la corrida")
    void aForbiddenOrganizationDoesNotStopTheRun() {
        String first = "22222222-2222-4222-8222-222222222222";
        String second = "33333333-3333-4333-8333-333333333333";
        when(holds.findOrganizationsWithAccounts()).thenReturn(List.of(first, second));
        when(refresher.refresh(eq(first), anyString()))
                .thenThrow(failure(GatewayCallException.Reason.FORBIDDEN));

        bootstrap.afterSingletonsInstantiated();

        verify(refresher, times(1)).refresh(eq(first), anyString());
        verify(refresher, times(KEYS)).refresh(eq(second), anyString());
        // JOB-01: each organization read is counted by how it ended.
        assertEquals(1.0, parametersReads("failed"));
        assertEquals(1.0, parametersReads("read"));
    }

    private double parametersReads(String result) {
        return registry.get(CoinHoldMetrics.PARAMETERS_REFRESH).tag("result", result).counter().count();
    }

    @Test
    @DisplayName("Si no se emite el token de una organizacion, se saltea solo esa y la siguiente se refresca")
    void aTokenThatCannotBeIssuedSkipsOnlyThatOrganization() {
        String first = "22222222-2222-4222-8222-222222222222";
        String second = "33333333-3333-4333-8333-333333333333";
        when(holds.findOrganizationsWithAccounts()).thenReturn(List.of(first, second));
        when(refresher.refresh(eq(first), anyString())).thenThrow(new GatewayCallException(
                new GatewayCallException.Details(GatewayCallException.Reason.UNAVAILABLE,
                        "Identity (token for Backoffice)", "POST token", null, "test"),
                new ServiceTokenUnavailableException()));

        bootstrap.afterSingletonsInstantiated();

        verify(refresher, times(1)).refresh(eq(first), anyString());
        verify(refresher, times(KEYS)).refresh(eq(second), anyString());
    }

    @Test
    @DisplayName("SCALE-07: la carga del arranque corta al agotar su tope y deja el resto a la corrida periodica")
    void theStartupLoadStopsAtItsBudget() {
        TracePropagation tracing = mock(TracePropagation.class);
        doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return null;
        }).when(tracing).newTrace(anyString(), any());
        AtomicLong nanos = new AtomicLong();
        HoldParametersBootstrap budgeted = new HoldParametersBootstrap(refresher, holds, tracing, metrics,
                Duration.ofSeconds(10), nanos::get);
        String second = "8c2a0b3d-4e5f-4061-9b7c-0d1e2f3a4b5c";
        when(holds.findOrganizationsWithAccounts()).thenReturn(List.of(ORGANIZATION, second));
        // Backoffice lento: la primera organizacion consume todo el tope.
        doAnswer(invocation -> {
            nanos.addAndGet(Duration.ofSeconds(3).toNanos());
            return null;
        }).when(refresher)
                .refresh(eq(ORGANIZATION), anyString());

        budgeted.afterSingletonsInstantiated();

        verify(refresher, times(KEYS)).refresh(eq(ORGANIZATION), anyString());
        verify(refresher, never()).refresh(eq(second), anyString());

        budgeted.refreshAll();

        verify(refresher, times(KEYS)).refresh(eq(second), anyString());
        // JOB-01: the startup run left one organization for later; the periodic one read both.
        assertEquals(1.0, parametersReads("deferred"));
        assertEquals(3.0, parametersReads("read"));
    }

    private static GatewayCallException failure(GatewayCallException.Reason reason) {
        return new GatewayCallException(new GatewayCallException.Details(reason, "Backoffice",
                "GET /api/backoffice/parameters/{key}/effective", null, "test"), null);
    }
}
