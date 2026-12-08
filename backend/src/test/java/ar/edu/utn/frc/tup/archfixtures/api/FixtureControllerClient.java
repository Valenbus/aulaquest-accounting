package ar.edu.utn.frc.tup.archfixtures.api;

import ar.edu.utn.frc.tup.p4.controllers.PublicHealthController;

/** Un servicio que llama a un controller en vez de al caso de uso. */
public class FixtureControllerClient {

    private final PublicHealthController controller;

    public FixtureControllerClient(PublicHealthController controller) {
        this.controller = controller;
    }

    public PublicHealthController controller() {
        return controller;
    }
}
