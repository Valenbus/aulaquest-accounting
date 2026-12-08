# Sequences Diagrams

## Ping

```plantuml
@startuml
[[!include ./diagrams/sequences.puml]]
@enduml
```

## Holds de monedas: compra directa

Reserva y confirmación del hold que pide Mercado, con el rechazo en una transacción nueva. Detalle en [la doc de holds](../coin-holds-reference.md).

```plantuml
@startuml
[[!include ./diagrams/coin-holds-direct-purchase.puml]]
@enduml
```

## Holds de monedas: vencimiento por TTL

El job libera los holds `PENDING` vencidos, cada uno en su propia transacción.

```plantuml
@startuml
[[!include ./diagrams/coin-holds-expiration.puml]]
@enduml
```

## Holds de monedas: baja de cuenta

La desmatriculación libera los holds pendientes dentro de la transacción de la baja.

```plantuml
@startuml
[[!include ./diagrams/coin-holds-deactivation.puml]]
@enduml
```

## Holds de monedas: comando repetido

Un comando con el mismo `eventId` reenvía la respuesta guardada sin volver a aplicar nada.

```plantuml
@startuml
[[!include ./diagrams/coin-holds-redelivery.puml]]
@enduml
```

## Holds de monedas: subasta

Oferta y mejora de cada postor, confirmación del ganador (`AUCTION_WIN_DEBIT`), liberación del perdedor (`AUCTION_LOST`) y cancelación, un comando por postor.

```plantuml
@startuml
[[!include ./diagrams/coin-holds-auction.puml]]
@enduml
```

## Holds de monedas: retiro de una oferta

`AUCTION_BID_WITHDRAWN` libera el hold, y una oferta posterior en la misma subasta se rechaza con `HOLD_ALREADY_EXISTS`: no hay reingreso. Accounting ya acepta `AUCTION_BID_WITHDRAWN` (DEC-032); Mercado todavía no lo manda (`tpi-market` `develop` `5b63d2ea`, 2026-10-22).

```plantuml
@startuml
[[!include ./diagrams/coin-holds-bid-withdrawn.puml]]
@enduml
```

## Holds de monedas: extensión del vencimiento

Mueve el vencimiento de los holds `PENDING` sin vencer de una subasta o una meta, todos o ninguno, con la respuesta en la key `course_id:order_id`.

```plantuml
@startuml
[[!include ./diagrams/coin-holds-expiry-extension.puml]]
@enduml
```

## Holds de monedas: cobro en lote de la meta colectiva

Cobra todos los aportes en una transacción o ninguno (`HOLD_SET_MISMATCH`). Un lote ya cobrado, pedido otra vez con otro `event_id`, recibe la confirmación original (HU134).

```plantuml
@startuml
[[!include ./diagrams/coin-holds-collective-charge.puml]]
@enduml
```

## Holds de monedas: devolución de la meta colectiva

Un `HOLD_RELEASE_REQUESTED` por aporte, con `COLLECTIVE_GOAL_NOT_REACHED`, `COLLECTIVE_CANCELLED` o `COLLECTIVE_LATE_CONTRIBUTION`, sin asiento.

```plantuml
@startuml
[[!include ./diagrams/coin-holds-collective-release.puml]]
@enduml
```
