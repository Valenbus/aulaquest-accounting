# 10 — Mensajería transversal: sobre, despacho, DLT, idempotencia, outbox, traza

Comportamientos comunes a **todos** los handlers. Conviene un test parametrizado por
(tópico, `event_type`) en vez de repetirlos en cada flujo.

## Cobertura existente

`InboundEventsListenerIntegrationTest`, `InboundConcurrencyIntegrationTest`, `KafkaDeadLetterTest`,
`MalformedInboundFailuresTest`, `KafkaSnakeCaseWireTest`, `KafkaSharedConsumerConfigTest`,
`KafkaListenerTuningTest`, `KafkaTopicCheck*`, `KafkaEventPublisher*`, `KafkaTraceRecordInterceptorTest`,
`OutboxRelay*`, `OutboxCleanupJobTest`, `OutboxHealth*`, `OutboxTimestampTimeZoneMySqlIntegrationTest`,
`ProcessedEvent*`, `AsyncApiContractTest`, `KafkaContractDefaultsTest`.

## Matriz de entrada (parametrizar por cada `event_type` atendido)

Tipos: `HOLD_*` (5), `COLLECTIVE_PURCHASE_CONFIRM_REQUESTED`, `ITEM_EQUIP/UNEQUIP_REQUESTED`,
`ITEM_REVOKE_REQUESTED`, `ITEM_CONFIRMED`, `LIFE_PURCHASE_CONFIRMED`, `CHALLENGE_COMPLETED`,
`CHALLENGE_ABORTED`, `CHALLENGE_REVERSED`, `CHALLENGE_RESULT_RECTIFIED`, `STUDENT_ENROLLED`,
`STUDENT_UNENROLLED`, `COURSE_COHORT_ARCHIVED`.

| ID | Nivel | Mensaje | Esperado | Prio | Estado |
|---|---|---|---|---|---|
| MSG-01 | INT-K | Válido | Procesado; `processed_events` con `(organization_id, event_id)` y `source_service`=producer; offset confirmado después del commit | P0 | ✅ `publishedEventIsConsumed`, `anApprovedClosurePublishedToTheBrokerIsSettledOnce` |
| MSG-02 | INT-K | JSON inválido | `<tópico>.DLT` sin reintentos | P0 | ✅ `InboundWireKafkaMySqlIntegrationTest` |
| MSG-03 | INT-K | Sin `event_id` / no UUID | DLT sin reintentos | P0 | ✅ `anEnvelopeWithoutAValidEventIdGoesToTheDltWithoutRetries` |
| MSG-04 | INT-K | `event_version` ausente / `2` / `"1"` | DLT | P1 | ✅ `InboundWireKafkaMySqlIntegrationTest` |
| MSG-05 | INT-K | Sobre en camelCase (`eventId`, `eventType`) | DLT (sin `event_type`), también en `courses.events` | P0 | ✅ `InboundWireKafkaMySqlIntegrationTest` |
| MSG-06 | INT-K | `event_type` ajeno bien formado | Ignorado y confirmado; sin `processed_events`; sin DLT | P0 | ✅ |
| MSG-07 | INT-K | Con 7.º campo `organization_id` y campos extra desconocidos | Procesado (tolerancia) | P1 | ✅ `InboundWireKafkaMySqlIntegrationTest` |
| MSG-08 | INT-K | Header `organization_id` y campo del sobre distintos / no UUID | DLT sin reintentos, antes del handler y de la idempotencia | P0 | ✅ `InboundOrganizationKafkaMySqlIntegrationTest` |
| MSG-09 | INT-K | Sin organización | DLT (desde #405 no hay ventana de legado) | P1 | ✅ `InboundWireKafkaMySqlIntegrationTest` |
| MSG-10 | INT-K | Mismo `event_id` en otra organización | Se procesa (idempotencia por par) | P1 | ✅ `InboundOrganizationKafkaMySqlIntegrationTest` |
| MSG-11 | INT-K | Fallo técnico transitorio (DB caída 1 vez) | Reintento a los 2000 ms y éxito; 1 sola aplicación | P0 | ✅ `aTechnicalFailureIsRetriedAndTheSettlementHappensOnce` |
| MSG-12 | INT-K | Fallo técnico persistente | 3 intentos y DLT; nada escrito | P0 | ✅ |
| MSG-13 | INT-K | `traceparent` válido / inválido / ausente | Válido continúa la traza (MDC `traceId`); inválido se ignora, **nunca** DLT | P1 | ✅ |
| MSG-14 | INT-K | Comando duplicado | Republica la respuesta guardada **con el mismo `event_id`** vía `OutboxEventPort.resend`, aunque la limpieza haya borrado la fila | P0 | ✅ `redeliveredCommandRearmsThePublishedReplyWithTheSameEventIdAndChangesNothingElse`, `redeliveredCommandReinsertsAPurgedReplyWithTheSameEventIdAndPayload` |
| MSG-15 | INT | `CommandReplyProcessor` invocado dentro de una transacción abierta | Falla de entrada | P2 | ✅ |
| MSG-16 | INT-K | Dos mensajes del mismo alumno en particiones (misma key) | Orden preservado | P2 | ✅ `InboundWireKafkaMySqlIntegrationTest` |
| MSG-17 | INT | `consumers-enabled=true` sin handlers activos | No arranca | P2 | ✅ `MessagingStartupSwitchesTest` |

## Salida (parametrizar por cada `event_type` publicado)

| ID | Nivel | Verificación | Prio | Estado |
|---|---|---|---|---|
| OUT-01 | INT-K | Sobre: `event_id`, `event_type`, `event_version=1`, `timestamp` ISO UTC, `producer=tema-08-accounting-service`, `payload`, `organization_id` al final; todo snake_case; sin headers de tipo | P0 | ✅ `OutboundWireKafkaMySqlIntegrationTest` |
| OUT-02 | INT-K | Header Kafka `organization_id` = campo del sobre; header `traceparent` de la traza que escribió la fila | P1 | ✅ `carriesTheTraceAsItsOnlyHeader`, `ChallengeCorrectionsKafkaMySqlIntegrationTest` |
| OUT-03 | INT-K | Key: `student_id:course_id` (cuenta); `course_id:order_id` (`HOLDS_EXPIRY_EXTENDED`, colectiva); `T08_ACCOUNTING` (`PARAMETER_CATALOG_DECLARED`, sin `organization_id`) | P1 | ✅ `ChallengeCorrectionsKafkaMySqlIntegrationTest`, `CollectiveGoalKafkaIntegrationTest`, `ParameterCatalogKafkaIntegrationTest` |
| OUT-04 | INT | Cada payload contra su schema del AsyncAPI | P1 | ✅ `AsyncApiContractTest` |
| OUT-05 | INT-K | `published_at` se escribe solo tras ack del broker; broker caído → fila pendiente y reintento | P0 | ✅ |
| OUT-06 | INT | Dos relays (lock) no publican dos veces la misma fila | P0 | ✅ `OutboundWireKafkaMySqlIntegrationTest` |
| OUT-07 | INT | Limpieza borra solo publicadas hace > N días | P1 | ✅ |
| OUT-08 | INT | Tópico faltante en el broker | Log `CRITICAL` y health `DELAYED` (no `DOWN`) | P2 | ✅ |
| OUT-09 | INT-K | `PARAMETER_CATALOG_DECLARED` al arrancar con `app.catalog.publisher.enabled` | Una foto con las 3 claves `t08.holds.*` y `t08.coin_grants.max_amount` | P2 | ✅ `ParameterCatalogKafkaIntegrationTest` |
