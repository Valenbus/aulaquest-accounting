package ar.edu.utn.frc.tup.p4.support;

import org.testcontainers.utility.DockerImageName;

/**
 * La imagen de MySQL de todos los tests con Testcontainers: la misma version que
 * despliega la plataforma (.tpi/platform/db/mysql.yml). Un trigger, un indice
 * funcional o un CHECK que cambia entre versiones tiene que fallar en el build y
 * no al desplegar (#530, TEST-06). MySqlTestImageTest controla que no se separen.
 */
public final class MySqlTestImage {

    /** Imagen y version, tal como la escribe la plataforma. */
    public static final String NAME = "mysql:8.4";

    private MySqlTestImage() {
    }

    /**
     * La imagen lista para un MySQLContainer.
     * @return la imagen de MySQL de los tests
     */
    public static DockerImageName image() {
        return DockerImageName.parse(NAME);
    }
}
