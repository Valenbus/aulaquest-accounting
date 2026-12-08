package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.ArchivedCohort;
import java.util.List;

/**
 * Las cohortes archivadas y sin participantes (decision del 2026-10-23), que
 * son las unicas que la retencion de auditoria puede alcanzar. Una cohorte sin
 * archivar, con el archivado en curso o con alguna cuenta activa no vence
 * nunca.
 */
public interface ArchivedCohortReader {

    /**
     * Cohortes con el archivado COMPLETED y ninguna cuenta activa.
     * @return una por cohorte, de la archivada hace mas tiempo a la mas reciente
     */
    List<ArchivedCohort> completed();
}
