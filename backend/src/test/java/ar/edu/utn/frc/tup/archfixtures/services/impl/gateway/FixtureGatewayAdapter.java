package ar.edu.utn.frc.tup.archfixtures.services.impl.gateway;

import org.springframework.web.client.RestClient;

/** El adaptador del Gateway, el unico lugar donde vive el cliente HTTP. */
public class FixtureGatewayAdapter {

    private final RestClient restClient;

    public FixtureGatewayAdapter(RestClient restClient) {
        this.restClient = restClient;
    }

    public String get(String path) {
        return restClient.get().uri(path).retrieve().body(String.class);
    }
}
