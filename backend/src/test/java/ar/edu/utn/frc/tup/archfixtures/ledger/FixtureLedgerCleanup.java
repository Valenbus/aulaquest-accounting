package ar.edu.utn.frc.tup.archfixtures.ledger;

/** Una limpieza que no es la del outbox y borra con un repositorio de Spring Data. */
public class FixtureLedgerCleanup {

    private final FixtureLedgerSpringDataRepository repository;

    public FixtureLedgerCleanup(FixtureLedgerSpringDataRepository repository) {
        this.repository = repository;
    }

    public void purge() {
        repository.deleteAll();
    }
}
