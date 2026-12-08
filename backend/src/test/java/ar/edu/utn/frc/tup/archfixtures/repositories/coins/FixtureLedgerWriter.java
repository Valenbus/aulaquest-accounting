package ar.edu.utn.frc.tup.archfixtures.repositories.coins;

import jakarta.persistence.EntityManager;

/** Un repositorio de ledger que pisa un asiento con merge. */
public class FixtureLedgerWriter {

    private final EntityManager entityManager;

    public FixtureLedgerWriter(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    public Object overwrite(Object entry) {
        return entityManager.merge(entry);
    }
}
