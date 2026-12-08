package ar.edu.utn.frc.tup.p4.dtos.lives;

/**
 * Payload de LIFE_PURCHASE_REJECTED (accounting.events). Propuesta de Accounting,
 * pendiente de confirmar con Mercado y Tema 11.
 * @param correlationId eventId del LIFE_PURCHASE_CONFIRMED rechazado
 * @param orderId orden de compra de Mercado
 * @param studentId alumno externo
 * @param courseId cohorte externa
 * @param quantity vidas compradas, tal como llegaron
 * @param reason motivo del rechazo
 * @param message detalle legible del rechazo
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por componente: el javadoc supera 6 lineas
public record LifePurchaseRejected(String correlationId, String orderId, String studentId, String courseId,
                                   int quantity, LifePurchaseRejectionReason reason, String message) {
}
