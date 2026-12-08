package ar.edu.utn.frc.tup.archfixtures.outbound;

import org.springframework.web.client.RestClient;

/** Un servicio que llama a otro micro con su propio cliente HTTP. */
public class FixtureDirectHttpCaller {

    public String fetchCourse() {
        return RestClient.create("http://courses-service").get().uri("/courses/1").retrieve().body(String.class);
    }
}
