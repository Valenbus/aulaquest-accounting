package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Details;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException.Reason;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.catalog.ParameterCatalog;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldsProperties;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldParameterUpdate;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldParametersCache;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldParametersRefresher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Reads the effective t08.holds.* value of one organization from Backoffice and applies it. */
class HoldParametersRefresherTest {
    private static final String KEY = ParameterCatalog.DIRECT_PURCHASE_TTL_KEY;
    private static final String ORGANIZATION = "7b1f9a2c-3d4e-4f50-8a6b-9c0d1e2f3a4b";
    private static final String ORGANIZATION_PATH =
            "/api/backoffice/parameters/{key}/effective?organization_id={organizationId}";

    private GatewayClient gateway;
    private AuditLogger audit;
    private HoldParametersCache cache;
    private HoldParametersRefresher refresher;

    @BeforeEach
    void setUp() {
        gateway = mock(GatewayClient.class);
        audit = mock(AuditLogger.class);
        cache = new HoldParametersCache(new HoldsProperties(300L, 1_382_400L, 5_443_200L));
        refresher = new HoldParametersRefresher(cache, gateway, new MappersConfig().objectMapper(), audit);
    }

    @Test
    @DisplayName("El valor efectivo se pide con organization_id, se aplica y deja una linea de auditoria")
    void theEffectiveValueIsReadAppliedAndAudited() {
        answerOrganization(body(600));

        assertEquals(Optional.of(HoldParameterUpdate.UPDATED), refresher.refresh(ORGANIZATION, KEY));

        assertEquals(600L, cache.forOrganization(ORGANIZATION).directPurchaseTtlSeconds());
        assertEquals(300L, cache.directPurchaseTtlSeconds());
        AuditEvent line = auditLine();
        assertEquals("HOLD_PARAMETER_UPDATE", line.getAction());
        assertEquals(AuditResult.SUCCESS, line.getResult());
        assertEquals(KEY, line.getReference());
        assertEquals(600L, line.getDetails().get("inForce"));
    }

    @Test
    @DisplayName("Sin organizacion no se pide nada a Backoffice")
    void withoutOrganizationTheReadIsRejected() {
        assertThrows(NullPointerException.class, () -> refresher.refresh(null, KEY));

        verifyNoInteractions(gateway);
    }

    @Test
    @DisplayName("El valor de una organizacion se pide con organization_id y se audita en ella")
    void anOrganizationValueIsReadWithItsIdAndAuditedInIt() {
        answerOrganization(organizationBody(900));
        AtomicReference<String> auditedIn = new AtomicReference<>();
        doAnswer(invocation -> {
            auditedIn.set(OrganizationContext.current().orElse(null));
            return null;
        }).when(audit).recordNow(any());

        refresher.refresh(ORGANIZATION, KEY);

        assertEquals(900L, cache.forOrganization(ORGANIZATION).directPurchaseTtlSeconds());
        assertEquals(300L, cache.directPurchaseTtlSeconds());
        assertEquals(ORGANIZATION, auditedIn.get());
        assertEquals(Optional.empty(), OrganizationContext.current());
    }

    @Test
    @DisplayName("El mismo valor no deja linea de auditoria")
    void theSameValueIsNotAudited() {
        answerOrganization(body(300));

        assertEquals(Optional.of(HoldParameterUpdate.UNCHANGED), refresher.refresh(ORGANIZATION, KEY));

        verify(audit, never()).recordNow(any());
    }

    @Test
    @DisplayName("Un valor fuera de rango queda auditado como REJECTED con el valor que sigue vigente")
    void anOutOfRangeValueIsAuditedAsRejected() {
        answerOrganization(body(10));

        assertEquals(Optional.of(HoldParameterUpdate.REJECTED), refresher.refresh(ORGANIZATION, KEY));

        AuditEvent line = auditLine();
        assertEquals(AuditResult.REJECTED, line.getResult());
        assertEquals("OUT_OF_RANGE", line.getReason());
        assertEquals(300L, line.getDetails().get("inForce"));
    }

    @Test
    @DisplayName("Un 404 (la clave no tiene definicion en Backoffice) deja el valor vigente")
    void aMissingDefinitionKeepsTheValue() {
        when(gateway.get(ServiceTarget.BACKOFFICE_PARAMETERS, ORGANIZATION_PATH, String.class, KEY, ORGANIZATION))
                .thenThrow(failure(Reason.NOT_FOUND, 404));

        assertEquals(Optional.empty(), refresher.refresh(ORGANIZATION, KEY));

        assertEquals(300L, cache.forOrganization(ORGANIZATION).directPurchaseTtlSeconds());
        verify(audit, never()).recordNow(any());
    }

    @Test
    @DisplayName("El scope PLATFORM se guarda solo para la organizacion que Backoffice resolvio")
    void aPlatformScopedAnswerDoesNotReplaceTheFactoryFallback() {
        answerOrganization(body(900));

        assertEquals(Optional.of(HoldParameterUpdate.UPDATED), refresher.refresh(ORGANIZATION, KEY));

        assertEquals(900L, cache.forOrganization(ORGANIZATION).directPurchaseTtlSeconds());
        assertEquals(300L, cache.forOrganization("44444444-4444-4444-8444-444444444444")
                .directPurchaseTtlSeconds());
        assertEquals(300L, cache.directPurchaseTtlSeconds());
    }

    @Test
    @DisplayName("Una falla del Gateway se propaga, para que el evento se reintente")
    void aGatewayFailureIsPropagated() {
        GatewayCallException unavailable = failure(Reason.UNAVAILABLE, 503);
        when(gateway.get(ServiceTarget.BACKOFFICE_PARAMETERS, ORGANIZATION_PATH, String.class, KEY, ORGANIZATION))
                .thenThrow(unavailable);

        assertSame(unavailable, assertThrows(GatewayCallException.class,
                () -> refresher.refresh(ORGANIZATION, KEY)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"not json", "{\"key\":\"t08.holds.other\",\"value\":600}",
        "{\"key\":\"t08.holds.direct_purchase_ttl_seconds\",\"value\":\"600\"}",
        "{\"key\":\"t08.holds.direct_purchase_ttl_seconds\",\"value\":600.5}"})
    @DisplayName("Una respuesta que no es un entero de esa clave deja el valor vigente")
    void anUnusableAnswerKeepsTheValue(String answer) {
        answerOrganization(answer);

        assertEquals(Optional.empty(), refresher.refresh(ORGANIZATION, KEY));

        assertEquals(300L, cache.forOrganization(ORGANIZATION).directPurchaseTtlSeconds());
    }

    @Test
    @DisplayName("Una respuesta de otra organizacion no se aplica")
    void anAnswerOfAnotherOrganizationIsIgnored() {
        answerOrganization("{\"key\":\"" + KEY + "\",\"value\":900,"
                + "\"organization_id\":\"11111111-1111-4111-8111-111111111111\"}");

        assertEquals(Optional.empty(), refresher.refresh(ORGANIZATION, KEY));

        assertEquals(300L, cache.forOrganization(ORGANIZATION).directPurchaseTtlSeconds());
    }

    @Test
    @DisplayName("Una respuesta sin organization_id se aplica a la organizacion pedida")
    void anAnswerWithoutOrganizationIsAppliedToTheRequestedOne() {
        answerOrganization("{\"key\":\"" + KEY + "\",\"value\":900,\"organization_id\":null}");

        assertEquals(Optional.of(HoldParameterUpdate.UPDATED), refresher.refresh(ORGANIZATION, KEY));

        assertEquals(900L, cache.forOrganization(ORGANIZATION).directPurchaseTtlSeconds());
        assertEquals(300L, cache.directPurchaseTtlSeconds());
    }

    @Test
    @DisplayName("El valor propio de la organizacion se aplica aunque traiga su organization_id")
    void anAnswerOfTheSameOrganizationIsApplied() {
        answerOrganization("{\"key\":\"" + KEY + "\",\"value\":900,\"organization_id\":\""
                + ORGANIZATION.toUpperCase() + "\"}");

        assertEquals(Optional.of(HoldParameterUpdate.UPDATED), refresher.refresh(ORGANIZATION, KEY));
    }

    @Test
    @DisplayName("El mismo valor rechazado se audita una sola vez, no en cada corrida")
    void theSameRejectedValueIsAuditedOnce() {
        answerOrganization(body(10));

        refresher.refresh(ORGANIZATION, KEY);
        refresher.refresh(ORGANIZATION, KEY);

        verify(audit, times(1)).recordNow(any());
    }

    @Test
    @DisplayName("Despues de un valor valido, un rechazo vuelve a auditarse")
    void aRejectionIsAuditedAgainAfterAValidValue() {
        when(gateway.get(ServiceTarget.BACKOFFICE_PARAMETERS, ORGANIZATION_PATH, String.class, KEY, ORGANIZATION))
                .thenReturn(body(10), body(600), body(10));

        refresher.refresh(ORGANIZATION, KEY);
        refresher.refresh(ORGANIZATION, KEY);
        refresher.refresh(ORGANIZATION, KEY);

        verify(audit, times(3)).recordNow(any());
        assertEquals(600L, cache.forOrganization(ORGANIZATION).directPurchaseTtlSeconds());
    }

    private void answerOrganization(String answer) {
        when(gateway.get(ServiceTarget.BACKOFFICE_PARAMETERS, ORGANIZATION_PATH, String.class, KEY, ORGANIZATION))
                .thenReturn(answer);
    }

    private static String body(long value) {
        return "{\"key\":\"" + KEY + "\",\"value\":" + value + ",\"organization_id\":\""
                + ORGANIZATION + "\",\"scope\":\"PLATFORM\"}";
    }

    private static String organizationBody(long value) {
        return "{\"key\":\"" + KEY + "\",\"value\":" + value + ",\"organization_id\":\""
                + ORGANIZATION + "\"}";
    }

    private AuditEvent auditLine() {
        ArgumentCaptor<AuditEvent> line = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).recordNow(line.capture());
        return line.getValue();
    }

    private static GatewayCallException failure(Reason reason, int status) {
        return new GatewayCallException(new Details(reason, "Backoffice", "GET " + ORGANIZATION_PATH, status,
                "hint"), null);
    }
}
