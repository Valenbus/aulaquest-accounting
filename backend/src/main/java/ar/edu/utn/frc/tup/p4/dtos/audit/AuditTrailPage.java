package ar.edu.utn.frc.tup.p4.dtos.audit;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * Respuesta HTTP de una pagina de auditoria de una cuenta, con la misma
 * envoltura que los historiales de monedas y de vidas.
 * @param content lineas de la pagina, de la mas nueva a la mas vieja
 * @param page numero de pagina, desde cero
 * @param size tamano de pagina pedido
 * @param totalElements total de lineas que cumplen los filtros
 * @param totalPages total de paginas para ese tamano
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por componente: el javadoc supera 6 lineas
public record AuditTrailPage(
        List<AuditTrailEntryView> content,
        int page,
        int size,
        @JsonProperty("total_elements") long totalElements,
        @JsonProperty("total_pages") int totalPages) {

    /**
     * Arma una pagina con lineas y total.
     * @param rows lineas de la pagina
     * @param query consulta validada
     * @param total total de lineas que cumplen los filtros
     * @return pagina lista para serializar
     */
    public static AuditTrailPage of(List<AuditTrailEntryView> rows, AuditTrailQuery query, long total) {
        int totalPages = total == 0 ? 0 : (int) Math.ceil(total / (double) query.size());
        return new AuditTrailPage(List.copyOf(rows), query.page(), query.size(), total, totalPages);
    }
}
