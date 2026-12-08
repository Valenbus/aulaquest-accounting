package ar.edu.utn.frc.tup.archfixtures.outbound;

import java.io.IOException;
import java.net.URI;
import java.net.URLConnection;

/** Un servicio que abre la conexion a otro micro a mano, con java.net. */
public class FixtureUrlConnectionCaller {

    public URLConnection open() throws IOException {
        return URI.create("http://courses-service/courses/1").toURL().openConnection();
    }
}
