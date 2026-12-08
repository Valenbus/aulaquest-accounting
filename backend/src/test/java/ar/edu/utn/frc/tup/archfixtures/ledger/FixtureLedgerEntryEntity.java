package ar.edu.utn.frc.tup.archfixtures.ledger;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import org.hibernate.annotations.Immutable;

/** Un asiento como tiene que ser: inmutable y sin setters. */
@Entity
@Immutable
public class FixtureLedgerEntryEntity {

    @Id
    private String id;

    public String getId() {
        return id;
    }
}
