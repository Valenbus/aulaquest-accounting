package ar.edu.utn.frc.tup.p4.architecture;

import ar.edu.utn.frc.tup.archfixtures.outbound.FixtureDirectHttpCaller;
import ar.edu.utn.frc.tup.archfixtures.outbound.FixtureEurekaResolver;
import ar.edu.utn.frc.tup.archfixtures.outbound.FixtureUrlConnectionCaller;
import ar.edu.utn.frc.tup.archfixtures.p4.configs.FixtureHttpClientConfig;
import ar.edu.utn.frc.tup.archfixtures.services.impl.gateway.FixtureGatewayAdapter;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Nunca llamar directo a otro microservicio: si hace falta la respuesta, es
 * sincronico por el Gateway, nunca resolviendo por Eureka (CLAUDE.md, "Reglas
 * de arquitectura"). Toda llamada pasa por el puerto GatewayClient, que arma
 * su cliente HTTP en configs.GatewayClientConfig e implementa la llamada en
 * services/impl/gateway.
 */
@AnalyzeClasses(packages = ArchitectureRules.BASE_PACKAGE, importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class OutboundCallsArchTest {

    /** La unica clase de configs que arma un cliente HTTP: el RestClient del Gateway. */
    private static final DescribedPredicate<JavaClass> GATEWAY_CLIENT_CONFIG = ArchitectureRules.namedOrNestedIn(
            ArchitectureRules.BASE_PACKAGE + ".configs.GatewayClientConfig");

    @ArchTest
    static final ArchRule HTTP_CLIENTS_ONLY_IN_THE_GATEWAY_ADAPTER = noClasses()
            .that().resideOutsideOfPackages("..services.impl.gateway..").and(not(GATEWAY_CLIENT_CONFIG))
            .should().dependOnClassesThat(ArchitectureRules.namedOrNestedIn(
                    "org.springframework.web.client.RestClient",
                    "org.springframework.web.client.RestTemplate",
                    "org.springframework.web.reactive.function.client.WebClient",
                    "java.net.http.HttpClient",
                    "java.net.URLConnection",
                    "java.net.HttpURLConnection",
                    "java.net.Socket"))
            .because("every call to another service goes through the GatewayClient port, with the trace "
                    + "propagated and the failures as GatewayCallException (CLAUDE.md, Integracion con el API "
                    + "Gateway)");

    @ArchTest
    static final ArchRule NO_SERVICE_DISCOVERY_LOOKUPS = noClasses()
            .should().dependOnClassesThat(ArchitectureRules.namedOrNestedIn(
                    "org.springframework.cloud.client.discovery.DiscoveryClient",
                    "org.springframework.cloud.client.loadbalancer.LoadBalancerClient",
                    "org.springframework.cloud.client.loadbalancer.LoadBalanced",
                    "com.netflix.discovery.EurekaClient",
                    "com.netflix.discovery.DiscoveryClient"))
            .because("Accounting registers in Eureka but never resolves another service through it: "
                    + "the Gateway is the only door (fetch-registry=false)");

    @Test
    @DisplayName("Un cliente HTTP fuera del adaptador del Gateway no pasa; adentro, si")
    void rejectsADirectHttpCall() {
        ArchitectureAssertions.assertViolates(HTTP_CLIENTS_ONLY_IN_THE_GATEWAY_ADAPTER, FixtureDirectHttpCaller.class);
        ArchitectureAssertions.assertViolates(HTTP_CLIENTS_ONLY_IN_THE_GATEWAY_ADAPTER, FixtureUrlConnectionCaller.class);
        ArchitectureAssertions.assertAccepts(HTTP_CLIENTS_ONLY_IN_THE_GATEWAY_ADAPTER, FixtureGatewayAdapter.class);
    }

    @Test
    @DisplayName("Otra clase de configs con su propio cliente HTTP no pasa: la excepcion es solo GatewayClientConfig")
    void rejectsAnHttpClientInAnotherConfigClass() {
        ArchitectureAssertions.assertViolates(HTTP_CLIENTS_ONLY_IN_THE_GATEWAY_ADAPTER, FixtureHttpClientConfig.class);
    }

    @Test
    @DisplayName("Resolver un servicio por Eureka no pasa")
    void rejectsADiscoveryLookup() {
        ArchitectureAssertions.assertViolates(NO_SERVICE_DISCOVERY_LOOKUPS, FixtureEurekaResolver.class);
    }
}
