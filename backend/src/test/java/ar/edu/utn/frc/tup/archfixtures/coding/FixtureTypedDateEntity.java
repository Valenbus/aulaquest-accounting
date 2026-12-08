package ar.edu.utn.frc.tup.archfixtures.coding;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

import java.time.LocalDateTime;

/** Una entidad con la fecha bien tipada. */
@Entity
public class FixtureTypedDateEntity {

    @Id
    private String id;

    private LocalDateTime createdDatetime;

    public String getId() {
        return id;
    }

    public LocalDateTime getCreatedDatetime() {
        return createdDatetime;
    }
}
