package ar.edu.utn.frc.tup.p4.dtos.audit;

/** Etapa de la retencion de una cohorte archivada. */
public enum RetentionStage {
    /** Todavia no pasaron PAR-16 anios desde el archivado: no pasa nada. */
    KEPT,
    /** Vencida: sus lineas de auditoria se borran, sin preaviso. */
    EXPIRED
}
