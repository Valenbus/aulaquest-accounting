package ar.edu.utn.frc.tup.archfixtures.api;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Un controller que abre la transaccion en vez de dejarsela al caso de uso. */
@RestController
@RequestMapping("${app.api.private-path}/fixtures")
public class FixtureTransactionalController {

    @PostMapping
    @Transactional
    public String create() {
        return "ok";
    }
}
