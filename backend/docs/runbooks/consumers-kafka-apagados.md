# Runbook: Accounting no lee los eventos de Desafíos ni de Mercado

Qué mirar cuando Accounting escribe sus eventos pero no reacciona a los de los demás: las vidas no
bajan, los holds de vida quedan colgados y las compras de Mercado no se acreditan. Casi siempre es
el listener común apagado (`accounting.messaging.consumers-enabled=false`). Los flags están en el
[catálogo de flags](../app_doc/feature-flags.md); el ciclo normal de las vidas, en
[el ciclo de punta a punta](../app_doc/persona-3-ciclo-vidas-e2e.md).

> **Regla de oro:** nunca se arregla con un `UPDATE` a mano sobre las vidas, los holds o el
> ledger. Prendido el listener, los eventos que quedaron en el bus se procesan solos, en orden y
> una sola vez (la idempotencia es por `eventId`).

## Síntomas

| Lo que ve el usuario | Lo que pasa en Accounting |
|---|---|
| Desaprobó un desafío y no perdió la vida | Motor reservó la vida (`life_holds` en `PENDING`, `reserved_lives` en 1), pero el `CHALLENGE_COMPLETED` nunca se leyó |
| Aprobó el desafío de recuperación y no recuperó la vida | El `CHALLENGE_COMPLETED` de recuperación no se leyó |
| Compró una vida o un ítem en el mercado y la compra queda "cargando" | Llegó el comando de hold de monedas, pero ni el hold ni `LIFE_PURCHASE_CONFIRMED` / `ITEM_CONFIRMED` se procesaron |

Lo que **sí** funciona con el listener apagado, y por eso confunde: el alta de cuentas
(`courses.events` tiene su propio listener; pide PAR-12 a Cursos por HTTP), las reservas de Motor por HTTP y todas las consultas.

## Diagnóstico

### 1. ¿Está prendido el listener?

```bash
# Valor que recibió el contenedor (el nombre es el SERVICE_ID de .tpi/platform/.env)
docker exec accounting-service printenv KAFKA_CONSUMERS_ENABLED
```

- `false`: es este caso. Alguien lo apagó con `KAFKA_CONSUMERS_ENABLED=false` en
  `.tpi/platform/.env`.
- Sin salida: el contenedor no se levantó con `.tpi/platform/` (por ejemplo, con
  `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev` o un compose propio), así que rige el valor del repo, `false`, para
  que nadie consuma del bus compartido desde su máquina. También es este caso.
- `true`: seguir con el paso 3, el problema es otro.

El contenedor de Accounting lo levanta `.tpi/platform/` de este repo, en local y en la mesh.
`tpi-system-compose` no lo define: su `registry/generated/micros.yml` solo lo suma a las redes
(verificado en `ca440ef`).

### 2. ¿Hay trabajo esperando?

Todas las consultas son de lectura.

```sql
-- Holds de vida sin resolver, del más viejo al más nuevo.
SELECT h.id, h.challenge_id, h.status, h.created_datetime, a.student_id, a.course_cohort_id
FROM life_holds h
JOIN student_accounts a ON a.id = h.account_id
WHERE h.status = 'PENDING'
ORDER BY h.created_datetime;

-- La cuenta de un alumno: reserved_lives tiene que ser la cantidad de holds PENDING.
SELECT current_lives, reserved_lives, total_lives_lost
FROM student_accounts
WHERE student_id = :studentId AND course_cohort_id = :courseId;

-- Último evento de cada tipo que Accounting procesó. Si no hay ningún CHALLENGE_COMPLETED,
-- LIFE_PURCHASE_CONFIRMED ni HOLD_CREATE_REQUESTED reciente, no está leyendo esos tópicos.
SELECT event_type, MAX(processed_at) AS last_processed, COUNT(*) AS total
FROM processed_events
GROUP BY event_type
ORDER BY last_processed DESC;
```

### 3. Si el listener está prendido

| Señal | Causa probable | Dónde seguir |
|---|---|---|
| El log de arranque falla con `accounting.messaging.consumers-enabled=true but no ...` | Ningún handler activo: revisar los flags de dominio | [Catálogo de flags](../app_doc/feature-flags.md) |
| Los eventos llegan pero caen a `<tópico>.DLT` | Payload que no respeta el contrato (por ejemplo, campos en camelCase en vez de snake_case) | [Runbook del DLT](dlt-y-reprocesamiento.md) |
| `CHALLENGE_COMPLETED` procesado con `LIQUIDATION_REJECTED` | Rechazo de negocio (intento ya liquidado, hold en otro estado) | [Fallas conocidas entre módulos](../known-cross-module-failures.md) |
| La compra sigue colgada con el listener prendido | El problema está en el lado de Mercado | [Fallas conocidas de la compra](../known-purchase-failures.md) |

## Solución

1. Prender el listener: en `.tpi/platform/.env`, poner `KAFKA_CONSUMERS_ENABLED=true` o borrar
   la línea (el compose ya la prende por defecto). Si el servicio corría fuera de
   `.tpi/platform/`, levantarlo con `.tpi/platform/` en su lugar.
2. Recrear el contenedor para que tome la variable: parado en `.tpi/platform/`, volver a correr
   `./up.sh local` o `./up.sh mesh` (con `--vault` si se usó), el mismo modo con el que se levantó. `up.sh` arma la lista
   de archivos de compose de cada modo; un `docker compose up` suelto no la tiene.
3. Esperar a que el grupo `tema-08-accounting-service-group` se ponga al día. Con
   `auto-offset-reset=earliest`, un grupo nuevo empieza desde el primer evento que conserva el
   tópico. Uno que ya existía sigue desde su último offset confirmado.
4. Verificar con las consultas del paso 2: los holds pasan a `COMMITTED` (vida perdida) o a
   `RELEASED` (aprobado, escudo o intento abortado), y `processed_events` muestra los
   `CHALLENGE_COMPLETED` y las compras.

Un evento que ya no está en el bus (venció la retención del tópico) no se recupera prendiendo el
listener. Ese hold queda `PENDING` y hay que resolverlo con una decisión explícita del equipo,
nunca con un `UPDATE`.

## Para no volver a caer

- El `.tpi/platform/docker-compose.yml` del repo ya prende el listener por defecto, y el perfil
  `prod` también lo prende si falta la variable (#252). Si un entorno nuevo arma su propio compose
  sin el perfil `prod`, tiene que pasar `KAFKA_CONSUMERS_ENABLED=true`.
- La métrica `accounting.messaging.inbound` en cero durante horas con la plataforma en uso es la
  señal de que el listener está apagado.
