package ar.edu.utn.frc.tup.archfixtures.observability;

/** Un job que escribe en la consola en vez de loguear. */
public class FixtureConsolePrinter {

    public void run() {
        try {
            System.out.println("starting");
        } catch (IllegalStateException e) {
            e.printStackTrace();
        }
    }
}
