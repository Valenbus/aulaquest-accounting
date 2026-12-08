package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.authz.ServiceTokenProvider;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatus;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.repositories.challenges.StaleReservationRepository;
import ar.edu.utn.frc.tup.p4.repositories.challenges.StaleReservationRepository.Candidate;
import ar.edu.utn.frc.tup.p4.services.challenges.EngineAttemptStatusClient;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.StaleReservationReleaser.Outcome;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.StaleReservationRule.Decision;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.RestGatewayClient;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.event.Level;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** The job with its collaborators faked: what it asks, what it releases and how it fails. */
class StaleReservationReleaseJobTest {

    private static final Instant OLD = Instant.now().minus(Duration.ofHours(10));
    private static final String ORG_A = "11111111-1111-4111-8111-111111111111";
    private static final String ORG_B = "22222222-2222-4222-8222-222222222222";
    private static final String GATEWAY = "http://gateway.test";

    private final StaleReservationRepository repository = mock(StaleReservationRepository.class);
    private final EngineAttemptStatusClient engine = mock(EngineAttemptStatusClient.class);
    private final StaleReservationReleaser releaser = mock(StaleReservationReleaser.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final StaleReservationMetrics metrics = new StaleReservationMetrics(registry);
    private StaleReservationReleaseJob job;

    private final Candidate first = candidate(ORG_A, "a-1");
    private final Candidate second = candidate(ORG_A, "a-2");
    private final Candidate other = candidate(ORG_B, "b-1");
    private static final String FIRST_ATTEMPT = "00000000-0000-4000-8000-00000000000a";
    private static final String OTHER_ATTEMPT = "00000000-0000-4000-8000-00000000000b";

    /** Provider that records the organization of each token and answers a fixed one. */
    static final class RecordingTokens implements ServiceTokenProvider {
        final List<UUID> organizations = new ArrayList<>();

        @Override
        public String token(String audience, Collection<String> scopes, UUID onBehalfOf, UUID organizationId) {
            organizations.add(organizationId);
            return "svc-token";
        }
    }

    @BeforeEach
    void setUp() {
        job = jobAsking(engine);
    }

    private StaleReservationReleaseJob jobAsking(EngineAttemptStatusClient engineClient) {
        return jobWithPages(engineClient, 500, 5);
    }

    private StaleReservationReleaseJob jobWithPages(EngineAttemptStatusClient engineClient, int perPage, int pages) {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return new StaleReservationReleaseJob(manager, repository, engineClient, releaser, metrics,
                new MockEnvironment()
                        .withProperty("app.challenges.stale-reservations.min-age", "PT24H")
                        .withProperty("app.challenges.stale-reservations.closed-margin", "PT1H")
                        .withProperty("app.challenges.stale-reservations.max-per-run", String.valueOf(perPage))
                        .withProperty("app.challenges.stale-reservations.max-pages-per-run", String.valueOf(pages)));
    }

    // The engine answers every id asked: closed for the ones in closedIds, open for the rest.
    private void engineClosing(Set<String> closedIds) {
        when(engine.statusOf(any())).thenAnswer(call -> {
            Map<String, EngineAttemptStatus> answers = new LinkedHashMap<>();
            for (String id : call.<Collection<String>>getArgument(0)) {
                answers.put(id, closedIds.contains(id) ? closed(id) : open(id));
            }
            return answers;
        });
    }

    private static Candidate candidate(String organizationId, String attempt) {
        return new Candidate(UUID.randomUUID(), attempt, organizationId);
    }

    private double count(String result) {
        return registry.get(StaleReservationMetrics.STALE_RESERVATIONS).tag("result", result).counter().count();
    }

    private static EngineAttemptStatus closed(String id) {
        return new EngineAttemptStatus(id, true, "COMPLETED", true, null, OLD, true);
    }

    private static EngineAttemptStatus open(String id) {
        return new EngineAttemptStatus(id, true, "STARTED", false, null, null, null);
    }

    private static GatewayCallException engineDown() {
        return new GatewayCallException(new GatewayCallException.Details(
                GatewayCallException.Reason.UNAVAILABLE, "Challenge engine", "POST /x", 503, "down"), null);
    }

    @Test
    @DisplayName("Sin candidatos no le pregunta nada a Motor")
    void withoutCandidatesItDoesNotAskTheEngine() {
        when(repository.findOlderThan(any(), anyInt(), anyInt())).thenReturn(List.of());

        job.run();

        verify(engine, never()).statusOf(any());
    }

    @Test
    @DisplayName("Libera solo lo que Motor confirma y cuenta released y kept por diferencia")
    void releasesOnlyWhatTheEngineConfirms() {
        double releasedBefore = count("released");
        double keptBefore = count("kept");
        when(repository.findOlderThan(any(), anyInt(), anyInt())).thenReturn(List.of(first, second));
        when(engine.statusOf(any())).thenReturn(Map.of("a-1", closed("a-1"), "a-2", open("a-2")));
        when(releaser.release(eq(first.accountId()), eq("a-1"), any())).thenReturn(Outcome.RELEASED);

        job.run();

        verify(releaser).release(first.accountId(), "a-1", Decision.RELEASE_CLOSED);
        verify(releaser, never()).release(eq(second.accountId()), any(), any());
        assertEquals(1, count("released") - releasedBefore);
        assertEquals(1, count("kept") - keptBefore);
    }

    @Test
    @DisplayName("Un intento que Motor no devolvio (lote invalido) no se libera")
    void anAttemptWithoutAnswerIsKept() {
        when(repository.findOlderThan(any(), anyInt(), anyInt())).thenReturn(List.of(first));
        when(engine.statusOf(any())).thenReturn(Map.of());

        job.run();

        verify(releaser, never()).release(any(), any(), any());
    }

    @Test
    @DisplayName("Le pregunta a Motor una vez por organizacion, cada vez solo por sus intentos y en su contexto")
    void asksTheEngineOncePerOrganizationInsideItsContext() {
        when(repository.findOlderThan(any(), anyInt(), anyInt())).thenReturn(List.of(other, first, second));
        Map<List<String>, String> askedWithin = new LinkedHashMap<>();
        when(engine.statusOf(any())).thenAnswer(call -> {
            List<String> ids = List.copyOf(call.<Collection<String>>getArgument(0));
            askedWithin.put(ids, OrganizationContext.current().orElse("none"));
            return Map.of();
        });

        job.run();

        assertEquals(Map.of(List.of("a-1", "a-2"), ORG_A, List.of("b-1"), ORG_B), askedWithin);
        assertEquals(List.of(List.of("a-1", "a-2"), List.of("b-1")), List.copyOf(askedWithin.keySet()),
                "el orden entre organizaciones es estable");
        assertTrue(OrganizationContext.current().isEmpty(), "el contexto queda cerrado al terminar");
    }

    @Test
    @DisplayName("Si Motor no responde para una organizacion, deja un WARN y la otra igual se libera")
    void anOrganizationWithoutAnswerDoesNotStopTheOthers() {
        double unansweredBefore = count("engine_unanswered");
        when(repository.findOlderThan(any(), anyInt(), anyInt())).thenReturn(List.of(first, second, other));
        when(engine.statusOf(any())).thenAnswer(call -> {
            if (OrganizationContext.current().filter(ORG_A::equals).isPresent()) {
                throw engineDown();
            }
            return Map.of("b-1", closed("b-1"));
        });
        when(releaser.release(eq(other.accountId()), eq("b-1"), any())).thenReturn(Outcome.RELEASED);

        try (LogCapture logs = LogCapture.start(StaleReservationReleaseJob.class, Level.WARN)) {
            job.run();

            assertEquals(1, logs.lines(Level.WARN).size(), "un WARN por la organizacion sin respuesta");
        }

        verify(releaser).release(other.accountId(), "b-1", Decision.RELEASE_CLOSED);
        verify(releaser, never()).release(eq(first.accountId()), any(), any());
        verify(releaser, never()).release(eq(second.accountId()), any(), any());
        assertEquals(1, count("engine_unanswered") - unansweredBefore, "una por organizacion, no por intento");
        // JOB-01: an engine that does not answer does not cut the run.
        assertEquals(1.0, runs("completed"));
    }

    @Test
    @DisplayName("Un error propio en una organizacion deja un ERROR, la cuenta como fallida y la otra igual se libera")
    void anErrorOfOurOwnInOneOrganizationDoesNotStopTheNext() {
        double failedBefore = count("organization_failed");
        double keptBefore = count("kept");
        when(repository.findOlderThan(any(), anyInt(), anyInt())).thenReturn(List.of(first, other));
        when(engine.statusOf(any())).thenAnswer(call -> {
            if (OrganizationContext.current().filter(ORG_A::equals).isPresent()) {
                throw new IllegalStateException("bug");
            }
            return Map.of("b-1", closed("b-1"));
        });
        when(releaser.release(eq(other.accountId()), eq("b-1"), any())).thenReturn(Outcome.RELEASED);

        try (LogCapture logs = LogCapture.start(StaleReservationReleaseJob.class, Level.WARN)) {
            job.run();

            assertEquals(0, logs.lines(Level.WARN).size(), "no se hace pasar por una caida de Motor");
            assertEquals(1, logs.lines(Level.ERROR).size(), "un ERROR por la organizacion que fallo");
        }

        verify(releaser).release(other.accountId(), "b-1", Decision.RELEASE_CLOSED);
        verify(releaser, never()).release(eq(first.accountId()), any(), any());
        assertEquals(1, count("organization_failed") - failedBefore);
        assertEquals(keptBefore, count("kept"), "una organizacion fallida no cuenta como intento kept");
    }

    @Test
    @DisplayName("Una organizacion que no es UUID falla sola y las otras siguen")
    void anOrganizationThatIsNotAUuidFailsAloneAndTheOthersGoOn() {
        double failedBefore = count("organization_failed");
        Candidate broken = candidate("not-a-uuid", "x-1");
        when(repository.findOlderThan(any(), anyInt(), anyInt())).thenReturn(List.of(broken, other));
        when(engine.statusOf(any())).thenReturn(Map.of("b-1", closed("b-1")));
        when(releaser.release(eq(other.accountId()), eq("b-1"), any())).thenReturn(Outcome.RELEASED);

        job.run();

        verify(engine, times(1)).statusOf(any());
        verify(releaser).release(other.accountId(), "b-1", Decision.RELEASE_CLOSED);
        assertEquals(1, count("organization_failed") - failedBefore);
    }

    @Test
    @DisplayName("Una organizacion null o vacia no corta la corrida: se aparta y cuenta como fallida")
    void aNullOrBlankOrganizationIsSetApartInsteadOfStoppingTheRun() {
        double failedBefore = count("organization_failed");
        when(repository.findOlderThan(any(), anyInt(), anyInt()))
                .thenReturn(List.of(candidate(null, "n-1"), candidate(" ", "n-2"), other));
        when(engine.statusOf(any())).thenReturn(Map.of("b-1", closed("b-1")));
        when(releaser.release(eq(other.accountId()), eq("b-1"), any())).thenReturn(Outcome.RELEASED);

        try (LogCapture logs = LogCapture.start(StaleReservationReleaseJob.class, Level.WARN)) {
            job.run();

            assertEquals(1, logs.lines(Level.ERROR).size(), "un ERROR con la cantidad");
        }

        verify(engine, times(1)).statusOf(any());
        verify(releaser).release(other.accountId(), "b-1", Decision.RELEASE_CLOSED);
        assertEquals(1, count("organization_failed") - failedBefore, "una por el grupo sin organizacion");
    }

    @Test
    @DisplayName("Si Motor no responde, no cuenta como organizacion fallida")
    void anEngineOutageIsNotAFailedOrganization() {
        double failedBefore = count("organization_failed");
        double unansweredBefore = count("engine_unanswered");
        when(repository.findOlderThan(any(), anyInt(), anyInt())).thenReturn(List.of(first));
        when(engine.statusOf(any())).thenThrow(engineDown());

        try (LogCapture logs = LogCapture.start(StaleReservationReleaseJob.class, Level.WARN)) {
            job.run();

            assertEquals(1, logs.lines(Level.WARN).size());
            assertEquals(0, logs.lines(Level.ERROR).size());
        }

        assertEquals(0, count("organization_failed") - failedBefore);
        assertEquals(1, count("engine_unanswered") - unansweredBefore);
    }

    @Test
    @DisplayName("Un error al listar los candidatos sigue cortando toda la corrida")
    void anErrorListingCandidatesStillStopsTheWholeRun() {
        when(repository.findOlderThan(any(), anyInt(), anyInt())).thenThrow(new IllegalStateException("db down"));

        try (LogCapture logs = LogCapture.start(StaleReservationReleaseJob.class, Level.WARN)) {
            job.run();

            // JOB-01: un error nuestro que corta la corrida sale como ERROR, con su stack.
            assertTrue(logs.lines(Level.WARN).isEmpty());
            assertEquals(1, logs.lines(Level.ERROR).size());
            assertTrue(logs.lines(Level.ERROR).get(0).message().contains("run stopped"));
        }

        verify(engine, never()).statusOf(any());
        verify(releaser, never()).release(any(), any(), any());
        assertEquals(1.0, runs("failed"));
    }

    private double runs(String result) {
        return registry.get(StaleReservationMetrics.RUNS).tag("result", result).counter().count();
    }

    @Test
    @DisplayName("Con el cliente real del Gateway, el job pide un token por organizacion sin un contexto de afuera")
    void withTheRealGatewayClientEachOrganizationGetsItsToken() {
        Candidate realFirst = candidate(ORG_A, FIRST_ATTEMPT);
        Candidate realOther = candidate(ORG_B, OTHER_ATTEMPT);
        RestClient.Builder builder = RestClient.builder().baseUrl(GATEWAY);
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RecordingTokens tokens = new RecordingTokens();
        EngineAttemptStatusClient realEngine = new GatewayEngineAttemptStatusClient(
                new RestGatewayClient(builder.build(), tokens), 100);
        server.expect(requestTo(GATEWAY + GatewayEngineAttemptStatusClient.PATH))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.attempt_ids[0]").value(FIRST_ATTEMPT))
                .andRespond(withSuccess("{\"attempts\":[{\"attempt_id\":\"" + FIRST_ATTEMPT + "\",\"found\":false}]}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(GATEWAY + GatewayEngineAttemptStatusClient.PATH))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.attempt_ids[0]").value(OTHER_ATTEMPT))
                .andRespond(withSuccess("{\"attempts\":[{\"attempt_id\":\"" + OTHER_ATTEMPT + "\",\"found\":true,"
                        + "\"status\":\"STARTED\",\"closed\":false}]}", MediaType.APPLICATION_JSON));
        when(repository.findOlderThan(any(), anyInt(), anyInt())).thenReturn(List.of(realFirst, realOther));
        when(releaser.release(eq(realFirst.accountId()), eq(FIRST_ATTEMPT), any())).thenReturn(Outcome.RELEASED);
        assertTrue(OrganizationContext.current().isEmpty(), "nadie abre el contexto desde afuera");

        jobAsking(realEngine).run();

        server.verify();
        assertEquals(List.of(UUID.fromString(ORG_A), UUID.fromString(ORG_B)), tokens.organizations);
        verify(releaser).release(realFirst.accountId(), FIRST_ATTEMPT, Decision.RELEASE_NOT_FOUND);
        verify(releaser, never()).release(eq(realOther.accountId()), any(), any());
    }

    @Test
    @DisplayName("Una falla en un intento no corta los demas")
    void aFailureDoesNotStopTheOthers() {
        double failedBefore = count("failed");
        double releasedBefore = count("released");
        when(repository.findOlderThan(any(), anyInt(), anyInt())).thenReturn(List.of(first, second));
        when(engine.statusOf(any())).thenReturn(Map.of("a-1", closed("a-1"), "a-2", closed("a-2")));
        when(releaser.release(eq(first.accountId()), eq("a-1"), any())).thenThrow(new IllegalStateException("boom"));
        when(releaser.release(eq(second.accountId()), eq("a-2"), any())).thenReturn(Outcome.RELEASED);

        job.run();

        verify(releaser).release(second.accountId(), "a-2", Decision.RELEASE_CLOSED);
        assertEquals(1, count("failed") - failedBefore);
        assertEquals(1, count("released") - releasedBefore);
    }

    @Test
    @DisplayName("Los intentos abiertos no tapan a los trabados: la segunda pagina salta lo que sigue en la lista")
    void theNextPageSkipsWhatStaysInTheList() {
        Candidate open1 = candidate(ORG_A, "a-1");
        Candidate open2 = candidate(ORG_A, "a-2");
        Candidate stuck = candidate(ORG_A, "a-3");
        when(repository.findOlderThan(any(), eq(2), eq(0))).thenReturn(List.of(open1, open2));
        when(repository.findOlderThan(any(), eq(2), eq(2))).thenReturn(List.of(stuck));
        engineClosing(Set.of("a-3"));
        when(releaser.release(eq(stuck.accountId()), eq("a-3"), any())).thenReturn(Outcome.RELEASED);

        jobWithPages(engine, 2, 3).run();

        verify(releaser).release(stuck.accountId(), "a-3", Decision.RELEASE_CLOSED);
        verify(repository, never()).findOlderThan(any(), anyInt(), eq(4));
    }

    @Test
    @DisplayName("Lo que se libero salio de la lista: el offset de la pagina siguiente lo descuenta")
    void theOffsetDiscountsWhatWasReleased() {
        Candidate done = candidate(ORG_A, "a-1");
        Candidate open = candidate(ORG_A, "a-2");
        when(repository.findOlderThan(any(), eq(2), eq(0))).thenReturn(List.of(done, open));
        when(repository.findOlderThan(any(), eq(2), eq(1))).thenReturn(List.of());
        engineClosing(Set.of("a-1"));
        when(releaser.release(eq(done.accountId()), eq("a-1"), any())).thenReturn(Outcome.RELEASED);

        jobWithPages(engine, 2, 3).run();

        verify(repository).findOlderThan(any(), eq(2), eq(1));
        verify(repository, never()).findOlderThan(any(), anyInt(), eq(2));
    }

    @Test
    @DisplayName("Con paginas siempre llenas se corta en el tope de paginas y deja un WARN")
    void itStopsAtTheLimitOfPages() {
        when(repository.findOlderThan(any(), eq(1), anyInt())).thenAnswer(
                call -> List.of(candidate(ORG_A, "a-" + call.getArgument(2, Integer.class))));
        engineClosing(Set.of());

        try (LogCapture logs = LogCapture.start(StaleReservationReleaseJob.class, Level.WARN)) {
            jobWithPages(engine, 1, 2).run();

            assertEquals(1, logs.lines(Level.WARN).size(), "un WARN: queda para la corrida siguiente");
        }

        verify(repository).findOlderThan(any(), eq(1), eq(0));
        verify(repository).findOlderThan(any(), eq(1), eq(1));
        verify(repository, never()).findOlderThan(any(), anyInt(), eq(2));
    }

    @Test
    @DisplayName("Una organizacion sin respuesta no se vuelve a preguntar en las paginas siguientes")
    void anOrganizationWithoutAnswerIsNotAskedAgainOnLaterPages() {
        when(repository.findOlderThan(any(), eq(2), eq(0)))
                .thenReturn(List.of(candidate(ORG_A, "a-1"), candidate(ORG_B, "b-1")));
        when(repository.findOlderThan(any(), eq(2), eq(2)))
                .thenReturn(List.of(candidate(ORG_A, "a-2"), candidate(ORG_B, "b-2")));
        when(repository.findOlderThan(any(), eq(2), eq(4))).thenReturn(List.of());
        List<String> askedFor = new ArrayList<>();
        when(engine.statusOf(any())).thenAnswer(call -> {
            askedFor.add(OrganizationContext.current().orElse("none"));
            if (OrganizationContext.current().filter(ORG_A::equals).isPresent()) {
                throw engineDown();
            }
            return Map.of();
        });

        jobWithPages(engine, 2, 3).run();

        assertEquals(List.of(ORG_A, ORG_B, ORG_B), askedFor, "A una sola vez, B en las dos paginas");
    }

    @Test
    @DisplayName("Con el flag apagado el job no existe; prendido, si")
    void theFlagTurnsTheJobOnAndOff() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withInitializer(context -> context.getBeanFactory()
                        .setConversionService(ApplicationConversionService.getSharedInstance()))
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
                .withBean(StaleReservationRepository.class, () -> repository)
                .withBean(EngineAttemptStatusClient.class, () -> engine)
                .withBean(StaleReservationReleaser.class, () -> releaser)
                .withBean(StaleReservationMetrics.class, () -> metrics)
                .withUserConfiguration(StaleReservationReleaseJob.class);

        runner.run(context -> assertTrue(context.getBeansOfType(StaleReservationReleaseJob.class).isEmpty()));
        runner.withPropertyValues("app.challenges.stale-reservations.enabled=false")
                .run(context -> assertTrue(context.getBeansOfType(StaleReservationReleaseJob.class).isEmpty()));
        runner.withPropertyValues("app.challenges.stale-reservations.enabled=true")
                .run(context -> assertEquals(1, context.getBeansOfType(StaleReservationReleaseJob.class).size()));
    }
}
