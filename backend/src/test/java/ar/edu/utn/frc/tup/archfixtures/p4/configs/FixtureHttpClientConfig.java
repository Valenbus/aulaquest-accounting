package ar.edu.utn.frc.tup.archfixtures.p4.configs;

import org.springframework.web.client.RestClient;

/**
 * Una clase de configuracion, en un paquete que termina en p4.configs, que arma
 * su propio cliente HTTP hacia otro micro. Antes la regla dejaba pasar todo el
 * paquete configs; ahora solo GatewayClientConfig.
 */
public class FixtureHttpClientConfig {

    public RestClient coursesClient() {
        return RestClient.create("http://courses-service");
    }
}
