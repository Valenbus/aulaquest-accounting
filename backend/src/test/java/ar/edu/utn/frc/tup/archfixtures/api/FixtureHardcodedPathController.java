package ar.edu.utn.frc.tup.archfixtures.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Un controller con la ruta base escrita a mano. */
@RestController
@RequestMapping("/api/accounting/fixtures")
public class FixtureHardcodedPathController {

    @GetMapping
    public String list() {
        return "ok";
    }
}
