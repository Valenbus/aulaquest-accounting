# Health de Accounting

Qué informa `/actuator/health`, quién lo lee, por qué el indicador de la base tiene su propio pool y por qué el outbox tiene un estado propio que no baja el servicio.

## Quién lee el health

El endpoint de Actuator (`/actuator/health` y sus grupos) está solo en el puerto de management (`8091`), que nunca se publica. El ping público no expone Actuator: `PublicHealthController` calcula el mismo agregado dentro del proceso y devuelve solo `UP` o `DOWN`. Lo leen tres lectores, y los tres usan el **estado agregado** de todos los indicadores:

| Quién | Qué lee | Qué hace con un estado distinto de `UP` |
|---|---|---|
| Eureka (`eureka.client.healthcheck.enabled=true`) | `EurekaHealthCheckHandler`, que agrega todos los `HealthIndicator` del contexto con el `StatusAggregator` de Actuator | Marca la instancia `DOWN` y el Gateway deja de mandarle tráfico |
| `tpi-system-compose` | `GET /api/accounting/public/ping` (`PublicHealthController`) | Responde 503 y la plataforma da el servicio por caído |
| Una persona | `/actuator/health` y sus grupos | — |

Por eso un indicador nuevo **no** informa `DOWN` por algo que no impide atender pedidos HTTP: sacaría al servicio entero del Gateway.

## El health de la base

El indicador `db` es `DatabaseHealthIndicator` (`configs`), no el de Spring Boot. Se registra como `dbHealthIndicator`, el nombre con el que Spring Boot apaga el suyo, y sigue respetando `management.health.db.enabled`.

- **Tiene su propio pool** (`accounting-health`, hasta 2 conexiones, 4 s de espera), con la misma URL, usuario y propiedades del driver que el pool de los pedidos. Pide una conexión y Hikari la valida al entregarla (`isValid`, 1 s de `validationTimeout`); el indicador no la vuelve a validar.
- **Por qué 4 s:** abrir una conexión nueva puede tardar hasta el `connectTimeout` de 3 s del driver (`MysqlConnectionConfig`). Con una espera menor, un MySQL lento pero vivo daría `DOWN` y sacaría la instancia de Eureka, que es lo que este indicador evita. Lo fija `waitsLongerThanTheDriverConnectTimeout`.
- **Costo en reposo:** `minimumIdle = 1` deja una conexión abierta por instancia (hasta 2 con consultas simultáneas; la segunda se cierra por `idleTimeout`). Se suma a las 15 del pool de los pedidos y a la que sostiene el relay del outbox para el `GET_LOCK`. Con una instancia no compromete `max_connections` (151 por defecto). Con `minimumIdle = 0` cada consulta del health abriría una conexión nueva, con más latencia. El indicador no tiene caché: cada consulta hace una ida y vuelta a MySQL. El ping público sí guarda el estado agregado `app.api.public-ping-cache-ttl` (5 s, API-02 de #526): es la única ruta sin identidad ni límite de tasa, y golpearlo sin caché podía saturar este pool, dar `DOWN` y que Eureka sacara la instancia. Eureka y el `/actuator/health` del puerto de management lo siguen calculando en cada consulta.
- **Por qué:** el indicador de Spring Boot pedía la conexión al pool de los pedidos. Con ese pool agotado por carga esperaba los 3 s de `connection-timeout`, daba `DOWN`, y Eureka y el ping sacaban la única instancia del Gateway, aunque cada pedido igual respondía 503 `SERVICE_BUSY` con `Retry-After`. Una saturación se volvía una caída entera, que además dura lo que tardan en refrescarse Eureka y el Gateway.
- **Cuándo da `DOWN`:** solo si MySQL no entrega una conexión válida (caído, credenciales que cambiaron, red cortada). También si está tan degradado que no entrega una conexión en 4 s o no la valida en 1 s: ahí tampoco podría atender pedidos. Deja un WARN con la clase del error, nunca su mensaje, y el mismo dato en el detalle `error`.
- **Lo que no detecta:** un pool de pedidos saturado. Eso se ve en los 503 `SERVICE_BUSY` (alerta de `metrics.md`) y en el WARN de `GlobalExceptionHandler` con los contadores del pool.

Lo fija `ExhaustedPoolHealthMySqlIntegrationTest`: con el pool de los pedidos agotado contra el MySQL real, `db`, el agregado, Eureka y el ping siguen `UP`. `DatabaseHealthIndicatorTest` prueba el `DOWN` sin base, qué configuración se copia, que `destroy()` cierra el pool y que `management.health.db.enabled=false` no registra el indicador.

## El health del outbox

`OutboxHealthIndicator` (`services/messaging`) dice si el relay está publicando o si las filas del outbox se acumulan.

- **No consulta la base.** Lee la última lectura de `OutboxBacklogMetricsJob` (cada `accounting.messaging.metrics-refresh-fixed-delay`, 30 s por defecto), que deja en `OutboxBacklogState`. Es la misma lectura de los gauges `accounting_messaging_outbox_pending` y `accounting_messaging_outbox_oldest_pending_age_seconds`. Eureka y la plataforma piden el health seguido, y así no suman consultas.
- **Dónde se ve:** en el grupo `messaging`, con detalles: `curl -s localhost:8091/actuator/health/messaging`. El health general sigue con `show-details=never`.

### Estados

| Estado | Cuándo | `reason` |
|---|---|---|
| `UP` | No hay filas pendientes, o la más vieja espera hasta el umbral | — |
| `DELAYED` | La fila pendiente más vieja espera **más** que `accounting.messaging.outbox-health-max-pending-age` (5 min por defecto, unas 60 corridas del relay) | — |
| `UNKNOWN` | El job todavía no hizo ninguna lectura buena | `NO_READING_YET` |
| `UNKNOWN` | La última lectura tiene más de tres ciclos del job: el job está parado (por ejemplo, con `accounting.messaging.scheduling-enabled=false`) o la base no contesta | `READING_STALE` |

Detalles: `pending`, `oldest_pending_age_seconds`, `max_pending_age_seconds` y `read_at`. Solo contadores y la fecha de la lectura, nunca ids.

### Por qué `DELAYED` no baja el agregado

`DELAYED` es un estado propio que **no está** en `management.endpoint.health.status.order`. El `SimpleStatusAggregator` de Actuator, que es el mismo que usa Eureka, descarta los estados que no están en el orden. Con el outbox `DELAYED` y el resto `UP`, el agregado sigue `UP`, Eureka mantiene la instancia y el ping responde 200. `UNKNOWN` ya está en el orden después de `UP`, así que tampoco baja nada.

Un broker lento no impide atender pedidos HTTP. Las filas quedan en el outbox y salen cuando el relay vuelve a publicar. Sacar la instancia del Gateway lo empeoraría.

Lo fija `OutboxHealthAggregationTest`. Si alguien agrega `DELAYED` al orden **antes** de `UP`, o cambia el indicador a `DOWN`, el test falla. Agregado después de `UP` no cambia nada, porque el `SimpleStatusAggregator` se queda con el estado de menor índice del orden: el agregado sigue `UP` y el test pasa. Tiene además un control: un indicador `DOWN` de verdad sí baja la instancia en Eureka y el ping.

### Configuración

| Property | Default | Qué hace |
|---|---|---|
| `accounting.messaging.outbox-health-max-pending-age` | `5m` | Umbral de `DELAYED`. Mínimo 1 s; un valor inválido frena el arranque. Se compara con el `Duration` entero: `1500ms` no se redondea a 1 s |
| `accounting.messaging.metrics-refresh-fixed-delay` | `30000` (ms) | Cadencia del job de lectura; una lectura de más de tres ciclos es vieja |
| `management.health.outbox.enabled` | `true` | Apaga el indicador, y con él el control de membresía de los grupos (`management.endpoint.health.validate-group-membership`, atado al mismo flag y a `management.health.defaults.enabled`). Sin eso, Actuator frenaría el arranque porque el grupo `messaging` incluye un `outbox` que no existe. Con el indicador apagado, el grupo queda sin miembros. Lo prueba `OutboxHealthDisabledTest` |
| `management.endpoint.health.group.messaging.*` | `include=outbox`, `show-details=always` | El grupo con detalles. No puede llamarse `outbox`: Actuator no deja que un grupo tenga el nombre de un indicador y frena el arranque |

### Qué hacer con un `DELAYED`

1. Mirar el panel del outbox en Grafana o `accounting_messaging_outbox_publish_total` por `result`: `transient_failure` es el broker o la red, y `rejected` o `unroutable` frenan una sola clave. Una fila `rejected` o `unroutable` no se vuelve a mandar: su clave queda frenada mientras esa fila siga pendiente, con un solo `CRITICAL` (no uno por corrida), y se suelta sola cuando la fila deja de estar pendiente (por ejemplo, porque un operador la marca). Lo frenado vive en memoria de cada instancia: al reiniciar, o si el relay pasa a otra instancia, la fila se intenta una vez más (otro `CRITICAL`). Un permiso o una credencial de Kafka que faltan cuentan como `transient_failure`, no como `rejected`: se arreglan sin tocar la fila. Por eso el contador sube una vez por fila rota y lo que sigue creciendo es la antigüedad de la pendiente más vieja.
2. Buscar en los logs el `CRITICAL` del relay (sin transporte configurado) o los WARN de publicación.
3. Las filas no se pierden: con el broker de vuelta, el relay las publica en orden por clave.

Para alertar sigue valiendo el gauge `accounting_messaging_outbox_oldest_pending_age_seconds`: el health sirve para mirarlo rápido, no reemplaza a la alerta.
