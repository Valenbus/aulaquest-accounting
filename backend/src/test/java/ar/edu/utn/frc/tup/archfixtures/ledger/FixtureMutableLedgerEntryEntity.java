package ar.edu.utn.frc.tup.archfixtures.ledger;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;

/** Un asiento que se puede cambiar: sin @Immutable y con un setter. */
@Entity
public class FixtureMutableLedgerEntryEntity {

    @Id
    private String id;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }
}
