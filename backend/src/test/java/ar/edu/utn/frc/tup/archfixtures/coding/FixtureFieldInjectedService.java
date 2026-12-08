package ar.edu.utn.frc.tup.archfixtures.coding;

import org.springframework.beans.factory.annotation.Autowired;

/** Un servicio que recibe su dependencia por campo. */
public class FixtureFieldInjectedService {

    @Autowired
    private Runnable collaborator;

    public void run() {
        collaborator.run();
    }
}
