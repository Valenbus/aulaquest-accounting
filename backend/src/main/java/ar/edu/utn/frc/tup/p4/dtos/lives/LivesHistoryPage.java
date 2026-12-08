package ar.edu.utn.frc.tup.p4.dtos.lives;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Respuesta HTTP de una pagina del historial de vidas (LiveLedgerEntryResponseDto
 * del modelo), con la misma envoltura que el historial de monedas.
 * @param content filas de la pagina, de la mas nueva a la mas vieja
 * @param page numero de pagina, desde cero
 * @param size tamano de pagina pedido
 * @param totalElements total de filas que cumplen los filtros
 * @param totalPages total de paginas para ese tamano
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle exige @param por componente: el javadoc supera 6 lineas
public record LivesHistoryPage(
        List<LivesLedgerEntryView> content,
        int page,
        int size,
        @JsonProperty("total_elements") long totalElements,
        @JsonProperty("total_pages") int totalPages) {

    /**
     * Arma una pagina con filas y total.
     * @param rows filas de la pagina
     * @param query consulta validada
     * @param total total de filas que cumplen los filtros
     * @return pagina lista para serializar
     */
    public static LivesHistoryPage of(List<LivesLedgerEntryView> rows, LivesHistoryQuery query, long total) {
        int totalPages = total == 0 ? 0 : (int) Math.ceil(total / (double) query.size());
        return new LivesHistoryPage(List.copyOf(rows), query.page(), query.size(), total, totalPages);
    }
}
