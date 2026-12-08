package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Set;

/**
 * One concept the front may offer.
 * @param code value of concept in the request
 * @param label text to show
 * @param operations operations it may go with
 * @param requiresReason whether the person has to write the reason
 */
public record CoinGrantConceptResponse(
        CoinGrantConcept code,
        String label,
        Set<CoinGrantOperation> operations,
        @JsonProperty("requires_reason") boolean requiresReason) {

    /**
     * Builds the answer of a concept.
     * @param concept the concept
     * @return what the front needs of it
     */
    public static CoinGrantConceptResponse of(CoinGrantConcept concept) {
        return new CoinGrantConceptResponse(concept, concept.label(), concept.operations(), concept.requiresReason());
    }
}
