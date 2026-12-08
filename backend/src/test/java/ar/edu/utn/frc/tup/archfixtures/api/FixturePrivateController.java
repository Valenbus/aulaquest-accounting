package ar.edu.utn.frc.tup.archfixtures.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Un controller como tiene que ser: ruta de la configuracion y sin persistencia. */
@RestController
@RequestMapping("${app.api.private-path}/fixtures")
public class FixturePrivateController {

    @GetMapping
    public String list() {
        return "ok";
    }
}
