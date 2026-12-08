# Runbook: mensajes en el Dead Letter Topic

Qué hacer cuando un mensaje que Accounting tenía que leer terminó en `<tópico>.DLT`. Cómo funcionan
los reintentos y por qué el DLT guarda los bytes tal cual llegaron está en la
[Entrega D1 de mensajería](../app_doc/persona-8-entrega-d1.md), sección 3. Este documento es el paso
a paso para cuando pasa.

> **Regla de oro:** un mensaje del DLT no se "arregla" en la base. Primero se corrige la causa
> (del productor o de Accounting). Recién después se decide si el evento se vuelve a mandar, y lo
> manda quien corresponde.

## Cómo llega un mensaje al DLT

| Motivo (`reason`) | Qué pasó | Reintentos |
|---|---|---|
| `malformed` | El mensaje no se puede procesar nunca: sobre sin `event_id`, payload que no es un objeto, campos con otro nombre o tipo. Lo marcan `MalformedInboundEventException`, `InvalidAccountLifecycleEventException`, `InvalidLifeParameterEventException` y `UnprocessableHoldEnvelopeException` | Ninguno: va directo |
| `retries_exhausted` | Falla técnica que no se resolvió en `accounting.messaging.retry-max-attempts` intentos (3 por defecto, con una espera fija de 2 s entre cada uno, `accounting.messaging.retry-backoff-millis`): la base no respondió, un timeout. **Si falló una dependencia (Cursos sin responder), la espera crece** (2, 4, 8, 16 y 30 s, `accounting.messaging.dependency-retry-*`) y el mensaje llega al DLT recién después de 60 s de espera (`dependency-retry-max-elapsed-millis`) más lo que dure cada intento (con Cursos lento, hasta unos 14 s cada uno: 2 o 2,5 minutos en total), no a los 3 intentos; para esos tiempos de espera hay que mirar el log, no contar intentos | Se agotaron |
| `rejected` | El mensaje está bien formado, pero el estado de Accounting no lo admite y reintentar nunca cambia el resultado. Lo marca `RejectedInboundEventException`, con un código (`rejection`) y un mensaje en palabras simples. Hoy en `courses.events`: `COHORT_ARCHIVED` (un `STUDENT_ENROLLED` a una cohorte archivada, o la reactivación de una cuenta archivada) y `ACCOUNT_NOT_FOUND` (un `STUDENT_UNENROLLED` de una cuenta que Accounting nunca abrió); y, en cualquier tópico de entrada, `HANDLER_DISABLED` (un comando propio, por ejemplo `PURCHASE_REFUND_REQUESTED`, cuyo flag está apagado: antes se ignoraba y se perdía, MSG-06). Si todos los handlers de un tópico están apagados, su container no arranca: no hay DLT y los mensajes quedan en el tópico hasta que se prenda alguno | Ninguno: va directo |

Un **rechazo de negocio** (`HOLD_REJECTED`, `COLLECTIVE_PURCHASE_REJECTED`, `LIQUIDATION_REJECTED`) nunca va al DLT: es un resultado
válido, se publica y se confirma. Si buscás por qué una compra o un intento "falló" y no hay nada en
el DLT, mirá las [fallas conocidas entre módulos](../known-cross-module-failures.md).

## Dónde mirar

| Fuente | Qué da | Cómo |
|---|---|---|
| Métrica `accounting.messaging.dlt` | Mensajes mandados al DLT, por `topic` y `reason` | `curl -s localhost:8091/actuator/prometheus \| grep '^accounting_messaging_dlt'` |
| Log técnico | Una línea `WARN` por mensaje: tópico, partición, offset y motivo; en un `rejected`, también el código y qué pasó | `Mensaje de <tópico> (particion N, offset M) enviado al DLT: <MOTIVO>` o `... enviado al DLT: REJECTED <CODIGO>: <qué pasó>` |
| Auditoría (`accounting.audit`) | Acción `EVENT_SENT_TO_DLT` con `event_id`, `eventType`, `producer`, partición y offset; en un `rejected`, también `rejection` | Logs del servicio, filtrando por la acción |
| El DLT | El mensaje original, con su key y los headers de Spring Kafka con la excepción | `kafka-console-consumer`, abajo |

Los DLT a los que Accounting manda mensajes: `accounting.events.DLT`, `market.events.DLT`, `challenges.events.DLT`,
`courses.events.DLT` y `administration.events.DLT`. Si alguno no existe, el mensaje no puede
apartarse y se reintenta para siempre: lo avisa el log
`CRITICAL: faltan en el broker los topicos ...` de `KafkaTopicCheck`.

## Diagnóstico

### 1. Leer el mensaje y su excepción

En `tpi-system-compose` el broker es el contenedor `event-bus` (`event-bus:29092`):

```bash
docker exec event-bus /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server event-bus:29092 \
  --topic market.events.DLT --from-beginning --timeout-ms 10000 \
  --property print.key=true --property print.headers=true
```

Los headers `kafka_dlt-exception-fqcn` y `kafka_dlt-exception-message` dicen qué excepción lo mandó
ahí, y `kafka_dlt-original-offset`, de qué offset venía. Con el `event_id` del sobre se cruza con la
línea `EVENT_SENT_TO_DLT` de la auditoría.

### 2. Decidir de quién es la causa

| Lo que se ve | Causa | Quién lo arregla |
|---|---|---|
| Campos en camelCase (`studentId`, `orderId`) donde el contrato pide snake_case | El productor no respeta contratos-kafka v8. Pasó con Mercado: sus eventos salían en camelCase y caían a `market.events.DLT` | El equipo productor |
| Falta un campo obligatorio o viene con otro tipo (`"true"` como texto, un monto como texto) | Contrato roto del lado del productor | El equipo productor |
| El sobre está bien y la excepción es de Accounting (`IllegalStateException`, un `NullPointerException`) | Bug de Accounting | Nosotros, con un test que reproduzca el mensaje |
| `retries_exhausted` con un error de base o de timeout | Falla técnica que ya pasó | Nadie: se reprocesa (paso siguiente) |
| `rejected` `COHORT_ARCHIVED` | Cursos matriculó en una cohorte que ya se archivó. El archivado no se deshace | Cursos, si la matrícula era real: Accounting no la va a aceptar |
| `rejected` `HANDLER_DISABLED` | El otro equipo publicó un comando que Accounting soporta, pero su flag está apagado (`app.coins.purchase-refund.enabled`, `app.coins.reversal-handler.enabled`, `app.challenges.rectification.enabled`, etc.). La métrica `accounting_messaging_inbound_disabled_total{event_type}` dice cuál. El tipo se mira antes de validar el sobre: un comando mal formado con el flag apagado también llega acá y, al reprocesarlo con el flag prendido, caería como `malformed`. Si Mercado prende `market.ai-credits.refund.enabled` antes que `app.coins.purchase-refund.enabled`, cada `PURCHASE_REFUND_REQUESTED` llega acá, y como reenvía con otro `event_id` cada hora, suma una entrada nueva por hora y por orden | Quien decide prender el flag (ver `docs/app_doc/feature-flags.md`). Si el flag se prende, se reprocesa; si sigue apagado a propósito, avisar al equipo que lo publica |
| `rejected` `ACCOUNT_NOT_FOUND` | Llegó la baja de una matrícula que no tiene cuenta en la organización del mensaje: su alta nunca se procesó, o llegó con otro `organization_id` | Buscar el `STUDENT_ENROLLED` de esa matrícula en `courses.events.DLT`; si no está, comparar el `organization_id` de la baja con el de la cuenta: un desacuerdo es de Cursos |

### 3. ¿Accounting ya lo procesó?

```sql
-- Si devuelve una fila, el evento ya se aplicó: no hay que reprocesarlo.
SELECT organization_id, event_id, event_type, processed_at FROM processed_events WHERE event_id = :eventId;
-- La clave es (organization_id, event_id): con mas de una organizacion, filtrar tambien
-- por organization_id o el mismo eventId puede devolver una fila por organizacion.
```

Un mensaje que fue al DLT no dejó su fila: el intento que falló se revirtió entero, idempotencia
incluida.

## Reprocesar

| Caso | Qué hacer |
|---|---|
| La causa era técnica (`retries_exhausted`) | Volver a publicar **los mismos bytes con la misma key** en el tópico original. La idempotencia por `event_id` impide aplicarlo dos veces |
| Bug de Accounting | Desplegar el arreglo y después publicar de nuevo los mismos bytes, igual que arriba |
| Contrato roto del productor | **No** volver a publicar esos bytes: fallarían igual. El productor corrige y vuelve a emitir el evento (con otro `event_id`, o con el mismo si su outbox lo reenvía) |
| Rechazo definitivo (`rejected`) | **No** volver a publicar esos bytes: se rechazarían igual. `ACCOUNT_NOT_FOUND`: si el alta estaba en el DLT y se reprocesa, después sí se puede volver a publicar la baja. `HANDLER_DISABLED`: **sí** se puede volver a publicar, pero solo después de prender el flag y reiniciar; antes se rechazaría igual |

> **`CHALLENGE_REVERSED` en `challenges.events.DLT`:** al agotar los reintentos, Accounting
> contesta `LIQUIDATION_REVERSAL_REJECTED` con `TECHNICAL_FAILURE` y registra el `event_id`, así
> que volver a publicar esos bytes se descarta. El camino correcto es que el profesor pida una
> reversión nueva (Motor la deja `REJECTED`). Límite conocido: si la falla original fue la base
> caída, la respuesta también falla: el mensaje no va al DLT y Spring lo vuelve a entregar con sus
> reintentos hasta que la respuesta quede guardada.
>
> **`CHALLENGE_COMPLETED`, `CHALLENGE_ABORTED` y `CHALLENGE_RESULT_RECTIFIED` en
> `challenges.events.DLT`:** al agotar los reintentos también se contestan con `TECHNICAL_FAILURE`
> (`LIQUIDATION_REJECTED` los dos primeros, `LIQUIDATION_ADJUSTMENT_REJECTED` el tercero), pero su
> `event_id` **no queda registrado**. Volver a publicar esos bytes los procesa; la doble liquidación
> la frena `challenge_settlements` (`ATTEMPT_ALREADY_SETTLED` o `ATTEMPT_ALREADY_ABORTED`). Motor
> los reenvía solo (tpi-engine-challenge#575, mergeada el 2026-11-21): el cierre con el mismo `event_id`, la
> rectificación con otro, a los 1, 2 y 4 minutos. Cada `TECHNICAL_FAILURE` llega al DLT, porque la respuesta sale justo antes de mandar el mensaje: los tres primeros los resuelve el reenvío de Motor y no se reprocesan a mano; solo el cuarto del mismo pedido queda para un operador. Si la publicación al DLT falla después de la respuesta, puede salir una
> segunda respuesta con otro `event_id`; se acepta.
>
> **Plazo para reprocesar un `CHALLENGE_COMPLETED` (#589): 48 h desde el cierre.** El job de
> reservas trabadas (`StaleReservationReleaseJob`, prendido en prod) libera la vida y los ítems de
> un intento que Motor da por cerrado hace más de `app.challenges.stale-reservations.closed-margin`
> (`PT48H`). Si el cierre se reprocesa después, **se liquida igual** (cierre tardío, #588): un
> aprobado acredita las monedas y un desaprobado toma una vida libre, o escribe un asiento de 0 y
> cuenta la pérdida si el alumno ya no tiene una libre. El hold queda `RELEASED` y los ítems se
> resuelven desde su fila: uno que el alumno gastó mientras tanto en otro intento ya no se gasta
> (línea `LATE_CLOSURE_ITEM_NOT_SPENT`), así que un escudo gastado no salva la vida. Al revés, si
> el escudo ya lo reservó un intento que el alumno está jugando, el cierre tardío le gasta la carga
> igual: con la última, ese intento se queda sin escudo y, si desaprueba, pierde la vida. Por eso conviene
> igual reprocesar dentro del plazo, apenas salta la alerta `AccountingDeadLetter`. Para saber si
> va a ser un cierre tardío:
>
> ```sql
> SELECT status, release_reason FROM life_holds WHERE challenge_id = :idAttempt;
> -- RELEASED con STALE_RESERVATION: el job ya lo liberó; el reproceso es un cierre tardío
> -- y deja la línea de auditoría LATE_CLOSURE_AFTER_STALE_RELEASE.
> ```
>
> **Cursos caído alarga el mismo problema.** Una caída de Cursos de más de 60 s (más lo que dure
> cada intento) manda al DLT los mensajes que piden PAR-12: en `challenges.events`, el cierre
> `LIVES` aprobado, la reversión de un `NORMAL` y la rectificación a aprobado; en `market.events`,
> la compra de vidas (que además responde `TECHNICAL_FAILURE` a Mercado); y en `courses.events`, el
> alta de cuenta. No hay un arreglo propio: la regla prohíbe un valor por defecto o uno vencido de
> la caché. Se reprocesan cuando Cursos vuelve a responder PAR-12 con `200`, y los de
> `challenges.events` dentro del plazo de arriba.

> **Tópicos de otros equipos:** `market.events`, `challenges.events`, `courses.events` y
> `administration.events` los leen también otros consumidores. Volver a publicar ahí los mismos
> bytes se los entrega también a ellos, y no todos deduplican por `event_id`. Antes de publicar en
> un tópico que no es de Accounting, coordinarlo con el equipo dueño (y con Tema 11 si hace falta).
> `accounting.events` es de Accounting y se puede publicar sin coordinar, pero lo leen también
> Mercado y Motor: el mensaje les vuelve a llegar. Un comando dirigido a Accounting no es un
> `event_type` que ellos atiendan; si es otro tipo, avisarles antes.

Para volver a publicar un mensaje leído del DLT (la key y el valor separados por `|`, como los
imprime el consumidor con `key.separator`):

```bash
echo '<key>|<valor del mensaje, una sola línea>' | docker exec -i event-bus \
  /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server event-bus:29092 \
  --topic market.events --property parse.key=true --property key.separator='|'
```

Después de publicar:

1. Verificar en `processed_events` que el `event_id` aparece.
2. Verificar el efecto esperado: el hold, la compra o la vida.
3. Revisar que `accounting_messaging_dlt_total` no haya vuelto a subir para ese tópico.

## Reprocesar altas de billetera (`STUDENT_ENROLLED` en `courses.events.DLT`)

Las billeteras nacen al consumir `STUDENT_ENROLLED` de `courses.events`. Para cada alta Accounting
pide PAR-12 de la cohorte a Courses (`GET /api/course/course-cohorts/{id}/parameters/PAR-12`); si
Courses no responde (por ejemplo `503 Course parameter default is not available` porque su
instantánea de parámetros está vacía), el alta agota los reintentos y el mensaje va a
`courses.events.DLT`. No hay endpoint de reproceso: se rebobina el offset del grupo de Accounting,
que **no** republica nada y por eso no alcanza a los demás lectores de `courses.events`.

1. **Corregir la causa primero.** Comprobar que PAR-12 responde `200` para la cohorte y la
   organización de cada alta (token de servicio con `course.parameters.read`, por el Gateway, con
   `?organization_id=`). Si sigue en 503 los mensajes vuelven al DLT.
2. **Detener Accounting** (el grupo debe estar sin miembros para poder rebobinarlo).
3. **Rebobinar sólo ese tópico y ese grupo** (contenedor del broker; `event-bus` en la mesh):

```bash
docker exec event-bus /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server event-bus:29092 \
  --group tema-08-accounting-service-group --topic courses.events \
  --reset-offsets --to-earliest --dry-run      # revisar, y repetir con --execute
```

4. **Levantar Accounting.** Relee `courses.events` entero; lo que ya se aplicó se descarta por
   `processed_events` (idempotencia por `(organization_id, event_id)`) y no se duplica ninguna cuenta.
5. **Verificar:** una fila por alta en `student_accounts`, `accounting_messaging_dlt_total` sin subir
   y `GET .../courses/{id}/accounts/me` de un Estudiante con `200`.

Para acotar la relectura (en vez de `--to-earliest`) se puede usar `--to-datetime` o
`--shift-by -N`. Las altas ya movidas a `courses.events.DLT` no se tocan: expiran por retención.

## Para no volver a caer

- Un cambio de contrato con otro equipo se prueba con un test que lea el mensaje tal como lo manda
  el productor, como `KafkaSnakeCaseWireTest` y `MalformedInboundFailuresTest`.
- `accounting_messaging_dlt_total` mayor a cero merece una alerta: en operación normal no debería
  subir nunca.
