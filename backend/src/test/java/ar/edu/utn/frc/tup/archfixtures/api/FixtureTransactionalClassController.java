package ar.edu.utn.frc.tup.archfixtures.api;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Un controller transaccional entero, con la anotacion sobre la clase. */
@RestController
@Transactional
@RequestMapping("${app.api.private-path}/fixtures")
public class FixtureTransactionalClassController {

    @PostMapping
    public String create() {
        return "ok";
    }
}
