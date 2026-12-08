package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditFailureReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConsumedReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeFailureReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeRequested;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditResult;

import java.util.Set;
import java.util.UUID;

/**
 * Arma las lineas de auditoria del inventario. Las escribe quien conoce el
 * productor (el actor) y el eventId del evento que las origina, con record.
 */
@SuppressWarnings("PMD.CommentSize")
final class InventoryAuditEvents {

    /** Un item comprado se acredito a la cuenta. */
    static final String CREDITED_ACTION = "ITEM_CREDITED";
    /** Una carga de un item reservado se gasto en un intento liquidado. */
    static final String CONSUMED_ACTION = "ITEM_CONSUMED";
    /** Motor listo en active_item un id que no estaba reservado para ese intento. */
    static final String NOT_RESERVED_ACTION = "ACTIVE_ITEM_NOT_RESERVED";
    /** Mercado pidio quitar el item de una compra que no se completo. */
    static final String REVOKED_ACTION = "ITEM_REVOKED";
    /** El job de vencimiento paso a CONSUMED un item por tiempo que nadie reservo. */
    static final String EXPIRED_ACTION = "ITEM_EXPIRED";

    /** Detalle con el eventId del evento, para unir la linea con el evento. */
    private static final String EVENT_ID = "eventId";
    /** Detalle con la instancia del item. */
    private static final String ITEM_INSTANCE_ID = "itemInstanceId";
    /** Detalle con el item del catalogo de Mercado. */
    private static final String CATALOG_ITEM_ID = "catalogItemId";

    private InventoryAuditEvents() {
    }

    /**
     * Una carga gastada por un intento liquidado, con lo que le queda al item.
     * @param producer productor del CHALLENGE_COMPLETED (el actor de la linea)
     * @param eventId eventId del CHALLENGE_COMPLETED
     * @param challengeId intento liquidado
     * @param item instancia ya resuelta
     * @return la linea, para record
     */
    static AuditEvent consumed(String producer, String eventId, String challengeId, InventoryItemEntity item) {
        return AuditEvent.of(CONSUMED_ACTION, AuditActor.service(producer), AuditResult.SUCCESS)
                .accountId(item.getAccountId())
                .reference(challengeId)
                .detail(EVENT_ID, eventId)
                .detail(ITEM_INSTANCE_ID, item.getId())
                .detail(CATALOG_ITEM_ID, item.getCatalogItemId())
                .detail("remainingUses", item.getRemainingUses())
                .detail("itemStatus", item.getStatus())
                .build();
    }

    /**
     * Un item por tiempo que paso a CONSUMED sin desafio porque su plazo termino.
     * @param accountId cuenta del alumno, activa o no
     * @param item instancia ya vencida
     * @param before estado que tenia antes (AVAILABLE o EQUIPPED)
     * @return la linea, para record
     */
    static AuditEvent expired(UUID accountId, InventoryItemEntity item, ItemStatus before) {
        return AuditEvent.of(EXPIRED_ACTION, AuditActor.system(), AuditResult.SUCCESS)
                .accountId(accountId)
                .reference(item.getId())
                .reason(ItemConsumedReason.EXPIRED.name())
                .detail(CATALOG_ITEM_ID, item.getCatalogItemId())
                .detail("statusBefore", before)
                .detail("expiresDatetime", item.getExpiresAt())
                .build();
    }

    /**
     * Una revocacion aplicada: el item paso a REVOKED, o la orden no tenia item y quedo anotada.
     * @param producer productor del ITEM_REVOKE_REQUESTED (el actor de la linea)
     * @param eventId eventId del ITEM_REVOKE_REQUESTED
     * @param accountId cuenta del alumno
     * @param request pedido de Mercado
     * @param item item revocado, o null cuando la orden no tenia item
     * @param revokedItems cuantos items se quitaron
     * @return la linea, para record
     */
    static AuditEvent revoked(String producer, String eventId, UUID accountId, ItemRevokeRequested request,
                              InventoryItemEntity item, int revokedItems) {
        AuditEvent.Builder line = AuditEvent.of(REVOKED_ACTION, AuditActor.service(producer), AuditResult.SUCCESS)
                .accountId(accountId)
                .reference(request.orderId())
                .detail(EVENT_ID, eventId)
                .detail("revokeReason", request.revokeReason())
                .detail("revokedItems", revokedItems);
        if (item != null) {
            line.detail(ITEM_INSTANCE_ID, item.getId()).detail(CATALOG_ITEM_ID, item.getCatalogItemId());
        }
        return line.build();
    }

    /**
     * Una revocacion que no se pudo aplicar porque el item esta en uso. Hay que conciliarla a
     * mano: el alumno conserva un item de una compra que no se completo.
     * @param producer productor del ITEM_REVOKE_REQUESTED (el actor de la linea)
     * @param eventId eventId del ITEM_REVOKE_REQUESTED
     * @param accountId cuenta del alumno
     * @param request pedido de Mercado
     * @param item item que sigue en uso
     * @param reason por que no se pudo revocar
     * @return la linea, para record
     */
    static AuditEvent revokeRejected(String producer, String eventId, UUID accountId,
                                     ItemRevokeRequested request, InventoryItemEntity item,
                                     ItemRevokeFailureReason reason) {
        return AuditEvent.of(REVOKED_ACTION, AuditActor.service(producer), AuditResult.REJECTED)
                .accountId(accountId)
                .reference(request.orderId())
                .reason(reason.name())
                .detail(EVENT_ID, eventId)
                .detail("revokeReason", request.revokeReason())
                .detail(ITEM_INSTANCE_ID, item.getId())
                .detail(CATALOG_ITEM_ID, item.getCatalogItemId())
                .detail("itemStatus", item.getStatus())
                .build();
    }

    // Una linea por cada id que Motor listo y no estaba reservado (error de Motor).
    static void recordNotReserved(AuditLogger auditLogger, AuditActor actor, String eventId, UUID accountId,
                                  String challengeId, Set<UUID> listedIds, Set<UUID> reservedIds) {
        for (UUID id : listedIds) {
            if (!reservedIds.contains(id)) {
                auditLogger.record(AuditEvent.of(NOT_RESERVED_ACTION, actor, AuditResult.SUCCESS)
                        .accountId(accountId)
                        .reference(challengeId)
                        .detail(EVENT_ID, eventId)
                        .detail(ITEM_INSTANCE_ID, id)
                        .build());
            }
        }
    }

    /**
     * Como termino la acreditacion de un item que Mercado confirmo.
     * @param producer productor del ITEM_CONFIRMED (el actor de la linea)
     * @param eventId eventId del ITEM_CONFIRMED
     * @param result la instancia y como termino la acreditacion
     * @return la linea, para record
     */
    static AuditEvent credit(String producer, String eventId, ItemCreditResult result) {
        InventoryItemEntity item = result.item();
        AuditEvent.Builder line = switch (result.outcome()) {
            case CREDITED -> AuditEvent.of(CREDITED_ACTION, AuditActor.service(producer), AuditResult.SUCCESS);
            case DUPLICATE -> AuditEvent.of(CREDITED_ACTION, AuditActor.service(producer), AuditResult.DUPLICATE);
        };
        return line.accountId(item.getAccountId())
                .reference(item.getOrderId())
                .detail(EVENT_ID, eventId)
                .detail(ITEM_INSTANCE_ID, item.getId())
                .detail(CATALOG_ITEM_ID, item.getCatalogItemId())
                .build();
    }

    /**
     * Un ITEM_CONFIRMED que no se pudo acreditar y se le aviso a Mercado. Va sin cuenta: en
     * dos de los motivos no existe o no se pudo leer.
     * @param producer productor del ITEM_CONFIRMED (el actor de la linea)
     * @param eventId eventId del ITEM_CONFIRMED
     * @param confirmed payload recibido
     * @param reason motivo del fallo
     * @return la linea, para record
     */
    static AuditEvent creditFailed(String producer, String eventId, ItemConfirmed confirmed,
                                   ItemCreditFailureReason reason) {
        return AuditEvent.of(CREDITED_ACTION, AuditActor.service(producer), AuditResult.REJECTED)
                .reason(reason.name())
                .reference(confirmed.orderId())
                .detail(EVENT_ID, eventId)
                .detail(CATALOG_ITEM_ID, confirmed.catalogItemId())
                .build();
    }
}
