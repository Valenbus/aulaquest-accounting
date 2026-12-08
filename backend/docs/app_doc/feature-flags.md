# Flags de Accounting

Catálogo de los flags que prenden o apagan partes del servicio. Cada flag vive en
`src/main/resources/application.properties`, con un comentario al lado. Este documento los junta
en un solo lugar, con sus dependencias y su valor en cada entorno, para no tener que leer el
archivo entero cuando algo "no llega".

> **El que más problemas trae:** `accounting.messaging.consumers-enabled`. Viene apagado en el
> repo. Si está apagado, Accounting no lee `challenges.events` ni `market.events`: los holds de
> vida quedan `PENDING`, un desafío desaprobado no descuenta la vida y una compra de Mercado no se
> acredita. Ver el [runbook de consumers apagados](../runbooks/consumers-kafka-apagados.md).

## Cómo leer las tablas

- **Base:** el valor de `application.properties`, la base sobre la que se apilan `dev` o `prod`.
  Rige en cada perfil salvo que su archivo lo cambie. El archivo base no fija perfil (#252).
- **Prod:** el valor con el perfil `prod` (`application-prod.properties` encima de la base). Es el
  perfil con el que corre la plataforma (`SPRING_PROFILES_ACTIVE=prod` en `.tpi/platform/docker-compose.yml`).
- **Variable:** la variable de entorno que lo pisa, cuando existe.
- Un flag que se prende sin sus dependencias hace fallar el arranque y el error nombra el flag
  que falta. No hay un estado a medias, salvo en los componentes que dependen de varios flags con
  un mismo `@ConditionalOnProperty` (como `app.lives.history.enabled`): si falta uno, el componente
  simplemente no se crea y el arranque sigue.

## Mensajería

| Flag | Base | Prod | Variable | Qué hace |
|---|---|---|---|---|
| `accounting.messaging.consumers-enabled` | `false` | `true` (si falta la variable) | `KAFKA_CONSUMERS_ENABLED` | Prende el listener común (`InboundEventsListener`) de `accounting.events` y `market.events`, con un container por tópico desde MSG-02 (#522), y el de `challenges.events` (`ChallengeEventsListener`, container propio, que además necesita `app.challenges.resolver.enabled`). El container de cada tópico arranca solo si ese tópico tiene algún handler activo, y si se prende sin ninguno, no arranca |
| `accounting.messaging.scheduling-enabled` | `true` (si falta) | `true` | — | Todos los `@Scheduled`: relay del outbox, chequeo de tópicos, limpieza, métricas y las conciliaciones. En `false` el outbox no publica nada |
| `app.instance-lock.enabled` | `true` | `true` | `INSTANCE_LOCK_ENABLED` | Instancia única (SCALE-06 y JOB-02, #527, `InstanceLock`): al arrancar toma un lock con nombre de MySQL y lo tiene mientras vive. Una segunda instancia contra la misma base espera `app.instance-lock.acquire-timeout` (90 s) y, si no lo consigue, no arranca. Los tests no lo prenden (su properties no lo trae) |
| `accounting.messaging.relay-on-commit-enabled` | `true` | `true` | `OUTBOX_RELAY_ON_COMMIT_ENABLED` | Despierta al relay del outbox apenas confirma una transacción que escribió filas (`OutboxRelayTrigger`, tpi-market#358), así una respuesta a Mercado sale en milisegundos y no en la corrida siguiente. Corre en un hilo y una traza propios, como mucho 3 pasadas por llamado; el polling de 250 ms queda de respaldo. En `false` publica solo por tiempo. Sin `scheduling-enabled` no existe |
| `app.catalog.publisher.enabled` | `true` | `true` | — | Publica el catálogo de parámetros de Accounting (`PARAMETER_CATALOG_DECLARED`, `owner_microservice` `T08_ACCOUNTING`) en cada arranque, por el outbox: los `t08.holds.*` y `t08.coin_grants.max_amount`, todos con `scope = ORGANIZATION` desde `catalog_version` 5 (#493). Es el único evento global: sale con `organization_id` en `null` y sin el header. Apagado, Backoffice no recibe el catálogo, pero los valores se siguen leyendo (`app.holds.parameters.backoffice-enabled`) |

`courses.events` no depende de `consumers-enabled`: lo lee su propio listener, que existe con
`app.accounts.lifecycle-enabled=true`.

### Dónde se prende `consumers-enabled`

| Entorno | Valor | Por qué |
|---|---|---|
| Repo, `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev` | `false` | Para que nadie confirme offsets en el bus compartido desde su máquina |
| `.tpi/platform/docker-compose.yml` (`./up.sh local` o `./up.sh mesh`) | `true` | Pone `KAFKA_CONSUMERS_ENABLED=${KAFKA_CONSUMERS_ENABLED:-true}`. Se apaga solo con `KAFKA_CONSUMERS_ENABLED=false` en `.tpi/platform/.env` |
| Cualquier entorno con el perfil `prod` | `true` | `application-prod.properties` lo declara `${KAFKA_CONSUMERS_ENABLED:true}` (#252): un compose que no pase la variable consume igual, y `KAFKA_CONSUMERS_ENABLED=false` lo sigue apagando |

`tpi-system-compose` no levanta el contenedor de Accounting: su `registry/generated/micros.yml`
solo lo suma a las redes de la plataforma (verificado en `ca440ef`). En local y en la mesh, el
contenedor sale de `.tpi/platform/` de este repo (la plantilla `team/` de `tpi-system-compose`),
así que vale la fila de arriba.

## Cuentas

| Flag | Base | Prod | Variable | Qué hace | Necesita |
|---|---|---|---|---|---|
| `app.accounts.lifecycle-enabled` | `true` | `true` | — | Alta, baja, archivado y reactivación de cuentas desde `courses.events` | — |
| `app.accounts.reserved-reconciliation.enabled` | `true` | `true` | — | Diagnóstico de reservados (#511, OBS-02): compara `reserved_balance` y `reserved_lives` con la suma de los holds `PENDING` de cada cuenta, y `reserved_balance` contra `total_balance` (`ReservedReconciliationJob`, `app.accounts.reserved-reconciliation.cron`, 04:45 UTC). Una consulta de solo lectura por tipo de hold, sin locks. Solo diagnostica: una línea `ERROR` `CRITICAL:` por cuenta (un invariante roto) y `accounting.accounts.reserved.reconciliation.*`, nunca corrige | `scheduling-enabled` |
| `app.accounts.archive-retry-fixed-delay` | `300000` | `300000` | `ACCOUNT_ARCHIVE_RETRY_FIXED_DELAY` | Milisegundos entre reintentos de trabajos de archivado `PENDING`; el mismo valor demora la primera corrida periódica después del arranque | `app.accounts.lifecycle-enabled`; `scheduling-enabled` |
| `app.accounts.queries-enabled` | `false` | `true` | `DEV_COURSE_AUTHORIZATION` (solo en `dev`) | Consultas de cuenta (`GET .../accounts/...`) y el resumen económico de la cohorte (`GET .../economy/summary` y `/timeline`) y de la organización (`GET /economy/summary`), con la autorización real contra Cursos (`GatewayCourseAuthorizationAdapter`). Prendido, también activa `CohortReportGuard`: el reporte de cohorte consulta `GET /course-cohorts/{id}` antes de armarse, para que un ADMIN no lea la cohorte de otra organización. Con Cursos caído el ADMIN recibe `DEPENDENCY_UNAVAILABLE`, y una cohorte inexistente responde 403 en vez de un 200 vacío | `APP_CLIENT_SECRET` válido para pedir el token de servicio |

## Multi-organización y permisos de persona

Base multi-organización de Identidad (`docs/identity-adoption-plan.md`). La organización sale
siempre de la fila; estos flags solo gobiernan quién decide los permisos.

> **No hay ventana de legado.** Un mensaje sin `organization_id` (ni en el sobre ni en el header)
> es mal formado y va al DLT (`InboundEventDispatcher`). La política que lo tomaba como TUP
> (`LegacyOrganizationPolicy`, con `app.messaging.legacy-organization.*`) se borró el 2026-10-28
> (`0cab2510`) y no hay flag que la vuelva a prender.

| Flag | Base | Prod | Variable | Qué hace | Necesita |
|---|---|---|---|---|---|
| `authz.mode` | `off` | `off` | `AUTHZ_MODE` | `off`: decide el rol, como siempre. `shadow`: decide el rol y registra `authz.shadow.diff` cuando el permiso de Users decidiría otra cosa. `on`: decide el permiso | `authz.users-base-url`; P1 ya no bloquea `on` (resuelta el 2026-11-07); antes de prenderlo, revisar los packs de Users (B3 de `identity-adoption-notes.md`) |
| `authz.users-base-url` | vacío | vacío | `USERS_AUTHZ_BASE_URL` | URL de Users para resolver permisos. Sin ella solo arranca `off` | Compose la inyecta cuando `accounting-service` declara `users.authz.read` en sus `needs` |
| `authz.cache.ttl` | `PT60S` | `PT60S` | `AUTHZ_CACHE_TTL` | Vigencia de un permiso en caché | — |
| `authz.cache.stale-grace` | `PT5M` | `PT5M` | `AUTHZ_CACHE_STALE_GRACE` | Cuánto se sigue usando un permiso vencido si Users no responde | — |
| `authz.kafka.enabled` | `false` | `false` | `AUTHZ_KAFKA_ENABLED` | Invalida la caché con `PERMISSIONS_CHANGED` de `users.events`. Apagado hasta acordar `INSTANCE_ID` en Compose: un grupo por réplica, porque dos réplicas con el mismo grupo se pierden la mitad de los avisos | `INSTANCE_ID` propio por réplica |

> `ReversalAuthorizationGuard`: el arranque **falla** si `app.coins.reversal-handler.enabled=true`
> y `authz.mode` no es `off`, porque la regla "solo ADMIN" de ese canal todavía lee el rol del
> payload (decisión P6).

## Monedas y holds de monedas

| Flag | Base | Prod | Qué hace | Necesita |
|---|---|---|---|---|
| `app.coins.writer.enabled` | `true` | `true` | Escritor del ledger de monedas (`coins_ledgers` + outbox) | — |
| `app.coins.history.enabled` | `true` | `true` | Historial de movimientos de monedas | — |
| `app.coins.reconciliation.enabled` | `true` | `true` | Conciliación de monedas para el ADMIN | — |
| `app.coins.reconciliation.job-enabled` | `true` | `true` | Corrida programada de la conciliación (`app.coins.reconciliation.cron`, 04:00 UTC) | `scheduling-enabled` |
| `app.coins.reversal-handler.enabled` | `false` | `false` | Handler de `COIN_LEDGER_REVERSAL_REQUESTED`. Apagado por decisión del equipo (2026-10-08): un pedido de reversión va al DLT con `rejected` `HANDLER_DISABLED` (MSG-06, antes se ignoraba), sin respuesta | `consumers-enabled` |
| `app.coins.purchase-refund.enabled` | `false` | `false` | Devolución de una compra que Mercado cobró y no pudo entregar (`PURCHASE_REFUND_REQUESTED`, #435): un `COINS_REVERSAL` del `DIRECT_PURCHASE_DEBIT` o el `AUCTION_WIN_DEBIT` de un hold `COMMITTED` con `offer_id`; responde `PURCHASE_REFUNDED` o `PURCHASE_REFUND_REJECTED`. Apagado, el comando va al DLT con `rejected` `HANDLER_DISABLED` (MSG-06, antes se ignoraba), sin respuesta. Se prende antes que `market.ai-credits.refund.enabled` de Mercado (tpi-market#380): si ellos lo prenden primero, cada pedido va al DLT y, como reenvían con otro `event_id` cada hora, suma una entrada nueva por hora y por orden. Se prende cuando estén el cierre definitivo de LLM (tpi-llm#434) y la confirmación del PO de las dos reglas provisorias (rol `SERVICE` y `ACCOUNT_INACTIVE`) | `app.coins.writer.enabled`, `consumers-enabled` |
| `app.coins.chest-coin-prize.enabled` | `true` | `true` | Consumo del `CHEST_REWARD_CREDIT` de Mercado (`market.events`, #419): acredita el premio en monedas de un cofre de la tienda como `CHEST_COIN_PRIZE_CREDIT`. Prendido: Mercado lo publica recién con su flag `market.chests.coin-prizes.enabled`, y con este apagado un premio cobrado va al DLT con `HANDLER_DISABLED` (MSG-06) y se reprocesa a mano al prenderlo | `app.coins.writer.enabled`, `accounting.messaging.consumers-enabled` |
| `app.coins.chest-reward.max-amount` | `100000` | `100000` | Tope del premio de una victoria del minijuego del cofre (`POST .../chest-rewards`, #417); más es 400 `ACCOUNTING_CHEST_REWARD_AMOUNT_TOO_LARGE`, que Roadmap toma como rechazo definitivo (#520, COIN-07). Un valor que no es positivo no deja arrancar el servicio | `app.coins.writer.enabled` |
| `app.coins.grant.enabled` | `false` | `true` | Monedas movidas a mano por un profesor o un admin. Prende las seis rutas: el ajuste (`POST .../courses/{courseId}/coin-grants`), su policy (por cohorte y la de la organización), el listado de ajustes de la organización (`GET .../coin-grants/entries`), los saldos de la cohorte (`GET .../courses/{courseId}/accounts/balances`) y la anulación de un ajuste (`POST .../coin-grants/entries/{ledgerEntryId}/void`). Prendido en prod (`application-prod.properties`, `${COIN_GRANT_ENABLED:true}`): el permiso `accounting.coins.grant` está en el catálogo (tpi-system-compose#363) y en los packs ADMIN y PROFESSOR de Users (los suma `FactoryPackSeeder` al arrancar: Users se reinició después de #363), Notifications avisa al alumno (tpi-notifications#417, #418) y el PO confirmó la lista de conceptos. Front: los paneles del profesor (2026-P4-FE/2026-PIV-TPI-FE#2425) y del admin (#2426) están mergeados. En el perfil base y en dev sigue apagado, con `false` fijo: no lee `COIN_GRANT_ENABLED`, porque el compose de despliegue la pasa siempre (`true` por defecto) y en `dev`, sin `app.accounts.queries-enabled`, el servicio no arrancaría. Solo en prod se apaga sin un build con `COIN_GRANT_ENABLED=false` en `.env`. Se ajusta con `COIN_GRANT_ENABLED` (solo prod), `COIN_GRANT_ALLOWED_ROLES` (`PROFESSOR,ADMIN`), `COIN_GRANT_ALLOWED_TARGETS` (`SINGLE,SELECTED`), `COIN_GRANT_DEBIT_ENABLED` (`true`) y `COIN_GRANT_MAX_STUDENTS` (`200`, #543; el compose de despliegue la pasa al contenedor, y vacía en el `.env` es sin tope). El tope del monto no es un flag: lo define el admin en Backoffice (`t08.coin_grants.max_amount`), y por eso requiere `app.holds.commands.enabled`. Un valor inválido corta el arranque, y sin los dos flags de la columna siguiente también: faltan los beans que necesita | `app.coins.writer.enabled`, `app.accounts.queries-enabled` |
| `app.coins.grant.debit-enabled` | `true` | `true` | Permite también descontar monedas a mano (`MANUAL_GRANT_DEBIT`), nunca por debajo de lo disponible del alumno. En `false` solo se acredita. Variable `COIN_GRANT_DEBIT_ENABLED` | `app.coins.grant.enabled` |
| `app.holds.commands.enabled` | `true` | `true` | Los cinco comandos de hold de Mercado (`HOLD_CREATE_REQUESTED`, `..._INCREASE_...`, `..._CONFIRM_...`, `..._RELEASE_...`, `HOLD_EXPIRY_EXTEND_REQUESTED`). Exige `app.holds.direct-purchase-ttl-seconds`, `app.holds.auction-max-ttl-seconds` (tope de 16 días para subastas, #278) y `app.holds.collective-max-ttl-seconds` (63 días para metas colectivas, #310) | `consumers-enabled` para recibirlos |
| `app.holds.http.enabled` | `false` (`true` en `dev`) | `true` | Holds de compra directa por HTTP (`POST .../courses/{courseId}/coin-holds` y `POST .../holds/{holdId}/confirm`, #499; contrato aprobado en #500). Variable `APP_HOLDS_HTTP_ENABLED`, que el compose de despliegue pasa (`true` por defecto): con `false` se apaga sin un build. Que Mercado los use lo decide su `market.holds.orders.transport` | `app.holds.commands.enabled` (sin él no arranca) |
| `app.holds.collective.enabled` | `true` | `true` | Cobro en lote de una meta colectiva (`COLLECTIVE_PURCHASE_CONFIRM_REQUESTED`). La escritura por contribucion usa el servicio de holds, asi que **exige `app.holds.commands.enabled`**: prenderlo sin los comandos falla al arrancar. Prendido desde que se probo contra un broker real (#326): apagado, el lote de Mercado va al DLT con `HANDLER_DISABLED` (MSG-06), sin respuesta, y la meta queda esperando (#309) | `consumers-enabled` para recibirlo y `app.holds.commands.enabled` |
| `app.holds.collective.max-batch-size` | `200` | `200` | Mayor lote aceptado; por encima responde `COLLECTIVE_PURCHASE_REJECTED` con `BATCH_TOO_LARGE`. Cada contribucion bloquea una cuenta, asi que un lote sin tope bloquearia una cantidad ilimitada en una transaccion. Provisorio hasta que Mercado conteste el tamano del curso mas grande (tpi-market#200) | — |
| `app.holds.queries.enabled` | `true` | `true` | `GET .../holds/{holdId}` para la conciliación de Mercado. Solo lee `coin_holds`, así que es independiente de los comandos | — |
| `app.holds.expiration.enabled` | `true` | `true` | Vencimiento por TTL de los holds `PENDING` (`HOLD_EXPIRED`), cada `app.holds.expiration-delay` ms | `scheduling-enabled` |
| `app.holds.parameters.backoffice-enabled` | `true` | `true` | Lee los TTL efectivos `t08.holds.*` y el tope `t08.coin_grants.max_amount` de cada organización con cuentas (Backoffice resuelve su override o el global) al arrancar y cada `app.holds.parameters.refresh-delay` ms (`300000`). Backoffice no indica si el efectivo es override o heredado: hasta leer una organización rigen los valores de fábrica `app.holds.*-ttl-seconds`, y después se conserva su último valor leído. Si una organización falla, las demás siguen; si Backoffice no está disponible (`UNAVAILABLE`, salvo que falle solo el token de una organización), la corrida se corta hasta la siguiente | `app.holds.commands.enabled`; `scheduling-enabled` para la relectura |

## Vidas

| Flag | Base | Prod | Variable | Qué hace | Necesita |
|---|---|---|---|---|---|
| `app.lives.writer.enabled` | `true` | `true` | — | Escritor del ledger de vidas: `INITIAL_CREDIT` al abrir la cuenta, débitos y créditos | — |
| `app.lives.purchase.enabled` | `true` | `true` | — | Compra de vidas (`LIFE_PURCHASE_CONFIRMED` en `market.events`) | `app.lives.writer.enabled`, `consumers-enabled` para recibirla |
| `app.lives.course-parameters.cache-ttl` | `PT60S` | `PT60S` | `PAR12_COURSES_CACHE_TTL` | No es un flag: cuánto se reutiliza el PAR-12 de una cohorte que respondió Cursos, para el tope de los créditos y la consulta de estado. El alta no usa esta caché (ver `fresh-window`). `PT0S` apaga la caché. Sin respuesta de Cursos no se abre la cuenta ni se acredita nada | `course.parameters.read` en los `needs` de `accounting-service` |
| `app.lives.course-parameters.fresh-window` | `PT10S` | `PT10S` | `PAR12_COURSES_FRESH_WINDOW` | No es un flag: qué antigüedad acepta el alta de una cuenta para el PAR-12 de su cohorte (decisión 2026-11-19, #510). Dentro de la ventana reutiliza el último valor leído para esa cohorte; si no hay, hace una sola llamada en vuelo por cohorte y las demás altas la esperan. `PT0S` pide en cada alta, como antes | `course.parameters.read` en los `needs` de `accounting-service` |
| `app.lives.course-parameters.fresh-wait` | `PT30S` | `PT30S` | `PAR12_COURSES_FRESH_WAIT` | No es un flag: cuánto espera un alta la llamada a Cursos en vuelo de su cohorte, el límite de la llamada misma (#510, review de #595). Si se cumple, el alta falla con `LifeParametersUnavailableException` y su evento se reintenta con la espera de una dependencia caída. Tiene que ser positivo | — |
| `accounting.messaging.courses-concurrency` | `1` | `1` | `KAFKA_COURSES_CONCURRENCY` | No es un flag: hilos del listener de `courses.events` (#510). Queda en 1 hasta que entre COIN-01 (review de #595): Cursos usa `enrollmentId` como key y, con más hilos, una rematriculación corre a la par de la baja anterior. Con COIN-01 se sube a 3 (uno por partición), rehaciendo la suma del pool. Cada alta pide PAR-12 antes de su transacción, sin conexión tomada; las de una cohorte se ordenan con el lock de su fila de control | `app.accounts.lifecycle-enabled` |
| `app.lives.reconciliation.enabled` | `true` | `true` | — | Conciliación de vidas contra `lives_ledgers`. Solo diagnostica, nunca corrige | — |
| `app.lives.reconciliation.job-enabled` | `true` | `true` | — | Corrida programada (`app.lives.reconciliation.cron`, 04:30 UTC, media hora después de la de monedas) | `scheduling-enabled` |
| `app.lives.availability.enabled` | `true` | `true` | — | `GET .../{studentId}/lives-availability` para el Gate de Roadmap. Prendido en todos los perfiles a propósito: con el opt-in por perfil, la ruta no existiría en la plataforma | — |
| `app.challenges.life-outcomes.enabled` | `true` | `true` | — | `GET .../{studentId}/challenges/{attemptId}/life-outcome`, el efecto de vidas de un intento que lee Motor para conciliar. Prendido por defecto, como el resolver que escribe `challenge_life_outcomes`. Apagado, el endpoint no existe (404) y Motor queda sin el respaldo; los eventos siguen llevando los campos. **También apaga `.../economic-outcome`** (la foto económica del intento), que comparte este flag | — |
| `app.lives.history.enabled` | `false` | `true` | — | Historial de vidas (`.../me/lives-movements` y `.../{studentId}/lives-movements`) | `app.accounts.queries-enabled`. Sin él queda apagado sin romper el arranque |
| `app.lifeholds.enabled` | `true` | `true` | — | Holds de vida (reserva al iniciar un intento) | `app.lives.writer.enabled`, `app.inventory.writer.enabled` |

## Inventario

| Flag | Base | Dev | Prod | Qué hace | Necesita |
|---|---|---|---|---|---|
| `app.inventory.writer.enabled` | `true` | `true` | `true` | Alta de ítems comprados (`ITEM_CONFIRMED`) y consumo de cargas | — |
| `app.inventory.queries.enabled` | `false` | `true` | `true` | Rutas de lectura del inventario. No dependen de Cursos | — |
| `app.inventory.equipment.enabled` | `true` | `true` | `true` | `PUT .../accounts/me/items/equipped`. Prendido en todos los perfiles: la reserva de un desafío solo toma ítems `EQUIPPED` | `app.inventory.writer.enabled` |
| `app.inventory.expiration.enabled` | `true` | `true` | `true` | Vencimiento de los ítems por tiempo (`InventoryExpirationScheduler`, #447): pasa a `CONSUMED` cada ítem `AVAILABLE` o `EQUIPPED` cuyo `expires_datetime` pasó, sin desafío ni carga gastada, con la transición `EXPIRED`, y publica `ITEM_CONSUMED` con `reason` `EXPIRED`. Un `RESERVED` no lo toca: lo resuelve el cierre de su intento. Cada `app.inventory.expiration-delay` ms (`60000`), de a `app.inventory.expiration-batch-size` (`100`, mayor que cero o no arranca) | `app.inventory.writer.enabled`, `scheduling-enabled` |
| `app.inventory.equip.require-confirmed-purchase` | `true` (en el código) | `true` | `true` | Solo se equipa un ítem cuyo hold está `COMMITTED`; si no, `PURCHASE_NOT_CONFIRMED`. En `false` toda compra cuenta como confirmada: es el interruptor para volver atrás si el `order_id` del ítem no coincide con el del hold. Los tests lo apagan | — |

## Desafíos

| Flag | Base | Prod | Qué hace | Necesita |
|---|---|---|---|---|
| `app.challenges.reservations.enabled` | `true` | `true` | `POST .../challenge-reservations` de Motor: reserva la vida y los ítems al iniciar un intento | `app.lifeholds.enabled`, `app.inventory.writer.enabled` |
| `app.challenges.stale-reservations.enabled` | `false` | `true` | Job de reservas trabadas (`StaleReservationReleaseJob`, `app.challenges.stale-reservations.cron`, 06:00 UTC). No es un TTL: pasadas `min-age` (24 h) le pregunta a Motor si el intento terminó, una llamada por organización, y libera la vida y los ítems (`STALE_RESERVATION`) solo si Motor lo confirma y pasó `closed-margin` (48 h, #589). Prendido en prod. Si Motor falla o el cliente no tiene el scope `engine-challenge.attempt.status.read`, no libera nada y deja un log. Variable `APP_CHALLENGES_STALE_RESERVATIONS_ENABLED`, que el compose de despliegue pasa (`true` por defecto): `false` lo apaga sin un build, y hay que recrear el contenedor | `app.lifeholds.enabled`, `app.inventory.writer.enabled`, `scheduling-enabled` |
| `app.challenges.resolver.enabled` | `true` | `true` | Liquidación de `CHALLENGE_COMPLETED`, liberación de `CHALLENGE_ABORTED` y reversión de un intento liquidado (`CHALLENGE_REVERSED`) | `app.coins.writer.enabled`, `app.lives.writer.enabled`, `app.lifeholds.enabled`; `consumers-enabled` para recibirlos |
| `app.challenges.rectification.enabled` | `true` | `true` | Ajuste de las monedas, la vida, el escudo y las cargas de un intento ya liquidado cuando un profesor rectifica la nota y el veredicto cambia (`CHALLENGE_RESULT_RECTIFIED`, responde `LIQUIDATION_ADJUSTED` o `LIQUIDATION_ADJUSTMENT_REJECTED`). Con el flag apagado el tipo va al DLT con `rejected` `HANDLER_DISABLED` (MSG-06), no se ignora. **Prendido por defecto, como el resto del flujo de desafíos (decisión 2026-10-24; Motor hace lo mismo):** el contrato con Motor está completo en el código (monedas, vida, escudo y cargas) y Motor ya publica desde su `develop`: su PR tpi-engine-challenge#345 (HU53/HU54) se mergeó el 2026-10-24, así que el orden de merge que condicionaba esta etapa está cumplido. Motor confirmó la regla del `event_id` y que consume las dos respuestas. Las reglas provisorias del escudo siguen en `accounting-modelo.md`, 4.b.b.g. Con el flag apagado lo que Motor publique queda en `challenges.events.DLT` (`HANDLER_DISABLED`) y se reprocesa a mano al prenderlo | `app.challenges.resolver.enabled`, `app.coins.writer.enabled`, `app.lives.writer.enabled`, `app.lifeholds.enabled`, `app.inventory.writer.enabled` (los asientos de vida y las cargas del escudo); `consumers-enabled` para recibirlo |

**Corte de ítems de `economic-outcome`.** No es un flag: `app.challenges.items-evidence-since` (variable `ITEMS_EVIDENCE_SINCE`, ISO, en UTC; por defecto `2026-10-20T14:57:53`). Un cierre anterior a ese instante devuelve los ítems como `UNKNOWN`. En cada ambiente hay que ponerle el `installed_on` de `V20261020145753` en `flyway_schema_history`, que es cuando empezó a registrarse el historial. `installed_on` es un `TIMESTAMP` y se muestra en la zona de la sesión de quien consulta: hay que leerlo en UTC (`SET time_zone = '+00:00'` antes de la consulta), porque la aplicación escribe en una sesión UTC. Dónde se carga: en el `.env` del compose de la plataforma (el compose la pasa al contenedor, vacía por defecto) o, con Vault, en la clave `app.env`. Vacía o en blanco vale como no definida (rige el valor por defecto); un valor que no es ISO hace fallar el arranque.

## Auditoría

| Flag | Base | Prod | Qué hace | Necesita |
|---|---|---|---|---|
| `app.audit.store.enabled` | `true` | `true` | Guarda cada línea de `AuditLogger` también en `audit_entries` (`JdbcAuditEntryStore`). En `false` la auditoría sale solo por el log. Los tests sobre H2 lo apagan y `AbstractMySqlIntegrationTest` lo prende (ver `docs/observability/audit.md`) | La migración de `audit_entries` |
| `app.audit.query.enabled` | `false` | `true` | `GET .../{studentId}/audit-trail` para ADMIN: lee `audit_entries`. No usa Cursos | Para tener líneas, `app.audit.store.enabled` |
| `app.audit.size-metrics.enabled` | `true` | `true` | Mide cada hora las tablas de auditoría (`AuditTableSizeMetricsJob`) y publica `accounting.audit.table.rows` y `accounting.audit.table.bytes`. En `false` no existen ni el job ni el reader. Los tests sobre H2 lo apagan (ver `docs/observability/audit.md`, "Retención") | MySQL: lee `information_schema.TABLES`; `scheduling-enabled` |
| `app.audit.size-metrics.initial-delay` | `60000` | `60000` | Milisegundos desde el arranque hasta la primera medición | `app.audit.size-metrics.enabled` |
| `app.audit.size-metrics.fixed-delay` | `3600000` | `3600000` | Milisegundos entre el fin de una medición y el comienzo de la siguiente (una hora) | `app.audit.size-metrics.enabled` |
| `app.audit.retention.enabled` | `false` | `true` | Retención de auditoría (B2, decisión del 2026-10-23): lee PAR-16 de Backoffice y borra todos los días, sin preaviso, la auditoría de las cohortes archivadas, sin cuentas activas y con PAR-16 años cumplidos desde el archivado (`AuditRetentionJob`, `docs/observability/audit.md`, "Retención"). En el perfil base va apagado porque necesita MySQL | MySQL (`cohort_archive_jobs`, índices de `V20261023193000`); `backoffice.parameters.read` y `MS` en el token; permiso `DELETE` del usuario de la app sobre las 12 tablas alcanzadas |
| `app.audit.retention.cron` | `0 30 5 * * *` | `0 30 5 * * *` | Corrida diaria del borrado (`AuditRetentionJob`), en UTC | `app.audit.retention.enabled`, `scheduling-enabled` |
| `app.audit.retention.batch-size` | `1000` | `1000` | Filas por tanda: cada tanda es un `DELETE ... LIMIT` propio que confirma solo, sin una transacción larga | `app.audit.retention.enabled` |

## Qué se rompe con cada flag apagado

Para diagnosticar desde el síntoma:

| Síntoma | Flag a revisar |
|---|---|
| Los holds de vida quedan `PENDING` y un desaprobado no descuenta la vida | `accounting.messaging.consumers-enabled` |
| Una compra de vida o de ítem de Mercado queda "cargando" y no se acredita | `accounting.messaging.consumers-enabled` |
| Mercado no recibe `HOLD_CREATED` ni `HOLD_REJECTED` | `accounting.messaging.consumers-enabled` y `app.holds.commands.enabled` |
| Nada de lo que escribe Accounting llega al bus (el outbox crece) | `accounting.messaging.scheduling-enabled`, o un tópico que falta (ver el log `CRITICAL: faltan en el broker los topicos`) |
| Un alumno se matricula y Accounting no le abre la cuenta (sin vidas iniciales) | `app.accounts.lifecycle-enabled` |
| Un cambio de PAR-12 (global o de una cohorte) no cambia las vidas | Desde el 2026-10-20 el valor sale de Cursos: el tope de los créditos tarda hasta `app.lives.course-parameters.cache-ttl` en verlo, y las vidas iniciales de una cuenta ya abierta no cambian. Si las altas o los créditos terminan en el DLT, mirar el `WARN` `PAR-12 GET to Courses failed` (Cursos caído, `TOKEN_REJECTED` si falta `course.parameters.read` en los `needs`, 403 si la cohorte no existe o está inactiva, 404 hasta que se mergee tpi-course#178) o `PAR-12 answer of Courses rejected` (respuesta que no es un PAR-12 válido) |
| `GET .../lives-movements` responde 404 | `app.lives.history.enabled` **y** `app.accounts.queries-enabled` |
| El Gate de Roadmap recibe 404 en `lives-availability` | `app.lives.availability.enabled` |

## Tests que fijan estos valores

Cambiar un valor por defecto rompe a propósito alguno de estos tests:

- `EndpointPermissionMatrixTest`: prende los flags de cada controller para revisar sus roles.
- `InventoryQueriesProductionConfigTest` e `InventoryQueryFlagOffTest`: consultas de inventario por perfil.
- `InventoryEquipmentConfigTest`: equipamiento prendido con el escritor y sin las consultas.
- `LivesAvailabilityConfigTest` y `LivesHistoryContextTest`: disponibilidad e historial de vidas.
- `BackofficeLifeParametersBootstrapTest`: el bootstrap de PAR-12 no se crea con el flag apagado o ausente.
- `LivesReconciliationJobWiringTest`: la corrida programada de la conciliación de vidas.
- `AuditTableSizeMetricsDisabledTest`: sin el job ni el reader de tamaño de las tablas de auditoría con el flag apagado.
- `AuditRetentionDisabledTest`: sin ninguna pieza de la retención de auditoría con el flag apagado.
