package ar.edu.utn.frc.tup.archfixtures.outbound;

import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;

import java.util.List;

/** Un servicio que busca a otro micro en Eureka en vez de ir por el Gateway. */
public class FixtureEurekaResolver {

    private final DiscoveryClient discoveryClient;

    public FixtureEurekaResolver(DiscoveryClient discoveryClient) {
        this.discoveryClient = discoveryClient;
    }

    public List<ServiceInstance> courses() {
        return discoveryClient.getInstances("courses-service");
    }
}
