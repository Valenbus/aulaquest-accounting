package ar.edu.utn.frc.tup.archfixtures.ledger;

import org.springframework.data.repository.CrudRepository;

/** Un repositorio de Spring Data sobre un asiento: trae save y delete. */
public interface FixtureLedgerSpringDataRepository extends CrudRepository<FixtureLedgerEntryEntity, String> {
}
