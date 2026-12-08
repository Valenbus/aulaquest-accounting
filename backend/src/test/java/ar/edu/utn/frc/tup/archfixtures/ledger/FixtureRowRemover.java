package ar.edu.utn.frc.tup.archfixtures.ledger;

import jakarta.persistence.EntityManager;

/** Una clase que borra una fila fisicamente con JPA. */
public class FixtureRowRemover {

    private final EntityManager entityManager;

    public FixtureRowRemover(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    public void erase(Object row) {
        entityManager.remove(row);
    }
}
