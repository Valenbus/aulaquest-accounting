package ar.edu.utn.frc.tup.p4.dtos.lives;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;

/**
 * Payload de LIFE_PURCHASE_CONFIRMED de Mercado (market.events). Ignora campos
 * nuevos: una compra ya cobrada no va al DLT porque Mercado sume uno.
 * @param studentId alumno externo
 * @param courseCohortId cohorte externa de la cuenta
 * @param orderId orden de compra de Mercado
 * @param quantity vidas compradas, no las que se acreditaran
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por componente: el javadoc supera 6 lineas
@JsonIgnoreProperties(ignoreUnknown = true)
public record LifePurchaseConfirmed(String studentId, @JsonProperty("course_id") String courseCohortId,
                                    String orderId, BigDecimal quantity) {
}
