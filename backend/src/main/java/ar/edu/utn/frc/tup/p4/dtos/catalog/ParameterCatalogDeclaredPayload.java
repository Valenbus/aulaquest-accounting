package ar.edu.utn.frc.tup.p4.dtos.catalog;

import java.util.List;

/**
 * Payload of PARAMETER_CATALOG_DECLARED: the complete snapshot of one owner.
 * @param ownerMicroservice owner code, also the Kafka record key
 * @param catalogVersion version of the list; only a greater one replaces it
 * @param parameters the complete list, empty means "I offer none"
 */
public record ParameterCatalogDeclaredPayload(String ownerMicroservice, long catalogVersion,
                                              List<ParameterCatalogEntry> parameters) {
}
