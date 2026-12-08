package ar.edu.utn.frc.tup.archfixtures.coding;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/** Una entidad que guarda la fecha como texto. */
@Entity
public class FixtureStringDateEntity {

    @Id
    private String id;

    private String createdDatetime;

    public String getId() {
        return id;
    }

    public String getCreatedDatetime() {
        return createdDatetime;
    }
}
