package ar.edu.utn.frc.tup.p4.services.lives;

import ar.edu.utn.frc.tup.p4.dtos.lives.LifePurchaseConfirmed;

/**
 * Handler de LIFE_PURCHASE_CONFIRMED de Mercado. Registra el mensaje una vez y
 * acredita; un duplicado se descarta. Lo invoca el despacho comun de
 * market.events, por LifePurchaseConfirmedInboundHandler.
 */
public interface LifePurchaseConfirmedHandler {

    /**
     * Acredita la compra. Cuenta inexistente o inactiva: LIFE_PURCHASE_REJECTED,
     * sin reintentos. Otra excepcion revierte todo y el mensaje se reintenta.
     * @param eventId eventId del sobre
     * @param eventType eventType del sobre
     * @param sourceService producer del sobre
     * @param purchase payload de la compra
     */
    void handle(String eventId, String eventType, String sourceService, LifePurchaseConfirmed purchase);

    /**
     * Contesta TECHNICAL_FAILURE a una compra que agoto los reintentos, sin
     * marcar el eventId de entrada. Con la orden ya acreditada no contesta.
     * @param eventId eventId del sobre
     * @param eventType eventType del sobre
     * @param sourceService producer del sobre
     * @param purchase payload de la compra, ya validado
     */
    void rejectAfterRetries(String eventId, String eventType, String sourceService, LifePurchaseConfirmed purchase);
}
