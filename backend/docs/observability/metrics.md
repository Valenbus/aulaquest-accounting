# Métricas de Accounting (S5)

Reglas de métricas para todo el equipo. Se escriben con **Micrometer** y salen en formato Prometheus. Cada dueño escribe las de su dominio con esta convención; este documento tiene las reglas y el catálogo, y el detalle de cada métrica queda en el documento de su dueño.

## Cómo salen

- **Endpoint:** `/actuator/prometheus`, en el puerto de management (`8091`), que nunca se publica.
- **Quién las lee:** el Prometheus de la plataforma encuentra el micro por Eureka y las guarda con `job="accounting-service"`.
- **Para verlas en local:** `curl -s localhost:8091/actuator/prometheus | grep '^accounting_'`.
- **Dónde se miran:** en el dashboard "Accounting" de Grafana. El JSON vive en `docs/observability/grafana/accounting-dashboard.json` y la plataforma lo provisiona desde `tpi-system-compose`.

## Nombres

`accounting.<dominio>.<cosa>`, en minúsculas y separado por puntos.

- **Dominios:** `coins`, `lives`, `holds`, `inventory`, `accounts`, `challenges`, `messaging`, `par12`, `audit`, `logs` y `gateway` (las llamadas salientes a otros servicios). Un dominio nuevo se agrega a esta lista en el mismo PR.
- **`<cosa>`** dice qué se mide (`credit`, `reversal`, `outbox.pending`), no cómo se usa.
- **Sin sufijos de Prometheus en el nombre:** nada de `total`, `count` ni la unidad. Prometheus los agrega solo:

| Tipo | En el código | En Prometheus |
|---|---|---|
| Counter | `accounting.coins.credit` | `accounting_coins_credit_total` |
| Gauge con unidad | `accounting.messaging.outbox.oldest.pending.age` + `baseUnit("seconds")` | `accounting_messaging_outbox_oldest_pending_age_seconds` |
| Timer | `accounting.coins.reconciliation.duration` | `..._duration_seconds_count`, `_sum` y `_max` |
| Timer con histograma | `accounting.messaging.outbox.publish.lag` + `serviceLevelObjectives(...)` | lo mismo, más `..._lag_seconds_bucket` (uno por límite y `+Inf`) |

- **La unidad** se declara con `baseUnit`, y el tiempo va siempre en segundos.
- **El nombre y los tags son el contrato con Grafana:** un renombre rompe los paneles. Se cambia a propósito, y en el mismo PR se cambian el panel y el catálogo.

## Tipos

- **Counter:** algo que pasó (un crédito, un rechazo, un mensaje al DLT). Solo sube.
- **Gauge:** un estado en este momento (filas pendientes del outbox).
- **Timer:** cuánto tardó algo (una corrida de un job, una llamada a otro servicio).
- **Timer con histograma:** solo cuando un panel necesita un percentil (p95), porque el promedio esconde los picos. Los límites se declaran con `serviceLevelObjectives`, nunca con `publishPercentileHistogram()`: así la cantidad de series es conocida (una por límite, más `+Inf`) y los límites quedan donde importan. En `GrafanaDashboardTest` va como `TIMER_WITH_HISTOGRAM`, que es el único tipo que admite `_bucket` en una consulta.

## Tags

Un tag divide la métrica en una serie por cada valor. Por eso solo se usan tags con **pocos valores posibles y conocidos de antemano**.

| Tag | Qué lleva | Ejemplo |
|---|---|---|
| `result` | cómo terminó la operación | `credited`, `duplicate`, `rejected`, `conflict`, `completed`, `failed`, `released`, `kept` |
| `reason` | por qué se rechazó o falló; `none` si no aplica | `already_reversed`, `malformed` |
| `topic` | tópico de Kafka, tal como se llama | `accounting.events` |
| `event_type` | `eventType` de un mensaje que Accounting atiende, tal como viaja | `STUDENT_ENROLLED` |
| `movement_type` | `movementType` de un asiento | `challenge_deduct` |
| `command` | comando que se atendió | `create`, `confirm`, `release` |
| `transport` | por dónde llegó un comando de Mercado: `kafka` (`accounting.events`) o `http` (los endpoints sincrónicos de compra directa) | `kafka`, `http` |
| `action` | qué se hizo, cuando una métrica cubre varias acciones | `equip`, `unequip` |
| `permission` | permiso que se consultó | `participant_read` |
| `source` | por dónde llegó | `event`, `startup` |
| `domain` | dominio del código, sacado del paquete (`catalog`, `coinholds`, `inventory`, `jobs`, `lifeholds`, `messaging`…; `other` si no es ninguno) | `coinholds` |
| `table` | tabla de auditoría medida, tal como se llama en el esquema (las espejo `<tabla>_audit` y `audit_entries`) | `coins_ledgers_audit` |
| `target` | servicio destino de una llamada saliente: su `audience` en el registro de la plataforma (`ServiceTarget`), un conjunto fijo | `course-service` |

- **La lista es cerrada.** Un tag nuevo se agrega a esta tabla en el mismo PR.
- **Clave** en `snake_case`.
- **Valor** en minúsculas, sacado de un enum (`result.name().toLowerCase(Locale.ROOT)`) o de un conjunto fijo. `topic` y `event_type` son la excepción: llevan el valor tal como viaja. `table` sale del esquema, que es un conjunto fijo: solo cambia con una migración.
- **El resultado se llama siempre `result`**, nunca `status` ni `outcome`: así las consultas de todos los dominios se escriben igual.
- **Sin valor:** `none` (no aplica) o `unknown` (tendría que venir y no vino). Nunca un tag vacío ni ausente: todas las series de una métrica llevan las mismas claves.

### Qué no va nunca en un tag

- **Un id:** `studentId`, `courseId`, `accountId`, `holdId`, `orderId`, `eventId`, `challengeId` ni el id de un asiento. Cada valor nuevo crea una serie, y Prometheus las guarda todas. Para seguir un caso puntual están los logs y la auditoría.
- **Texto libre:** el mensaje de una excepción o un motivo escrito por una persona.
- **Un valor de afuera sin filtrar:** un `eventType` o un `producer` leído de un mensaje antes de saber si Accounting lo atiende. `event_type` solo se usa después de ese filtro.
- **Datos personales.**

## Cuándo se cuenta

- **Un hecho de negocio, después del commit.** Si la transacción se revierte y el mensaje se reintenta, contar en el momento sumaría un hecho que no existió por cada intento. Se registra un `TransactionSynchronization.afterCommit`; sin transacción abierta se cuenta en el momento (ver `CoinsCreditMetrics.credited`).
- **Un rechazo que no se reintenta, en el momento.**
- **Un gauge que consulta la base, desde un job** que guarda el valor, nunca en cada scrape (ver `OutboxBacklogMetricsJob`). Si la consulta falla, queda el último valor y sale un `WARN`.
- **Un contador con valores conocidos se registra en 0 al arrancar**, uno por cada valor del tag (ver el constructor de `LivesMetrics`). Si la serie nace con el primer hecho, `increase()` no lo ve: para Prometheus pasa de "no existe" a 1, no de 0 a 1.
- **Una métrica nunca cambia el resultado:** contar no tira excepciones ni participa de la transacción.

## Dónde va el código

- Una clase `<Dominio>Metrics` (`@Component`) por dominio o por flujo, que recibe el `MeterRegistry`. Es el único lugar que conoce los nombres.
- Cada nombre es una constante pública, y cada tag con valores fijos es un enum de esa clase.
- El resto del código llama a un método con nombre de negocio (`metrics.rejected(reason)`), nunca arma un `Counter` por su cuenta.
- No se usan `@Timed` ni `@Counted`: esconden el nombre y los tags.

## Cómo probar una métrica

Con `SimpleMeterRegistry`, sin levantar Spring. El test fija el nombre y el conjunto exacto de tags, porque son el contrato con Grafana:

```java
private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
private final CoinsCreditMetrics metrics = new CoinsCreditMetrics(registry);

@Test
void nameAndTags() {
    metrics.rejected();

    assertEquals("accounting.coins.credit", CoinsCreditMetrics.CREDIT);
    assertEquals(1, registry.get(CoinsCreditMetrics.CREDIT).tag("result", "rejected").counter().count());
    assertEquals(1, registry.get(CoinsCreditMetrics.CREDIT).counter().getId().getTags().size());
}
```

Si la métrica espera el commit, se prueba también que no cuenta antes (`CoinsCreditMetricsTest.creditedWaitsForTheCommit`).

## Una métrica nueva, paso a paso

1. Elegir el nombre y los tags con las reglas de arriba.
2. Escribirla en la clase `<Dominio>Metrics`, con su test.
3. Documentarla en el documento del dominio: qué mide, los valores de cada tag, dónde se cuenta y la consulta para el panel.
4. Agregar su fila al catálogo de abajo.
5. Agregar su panel al dashboard, en la fila del dominio, y su constante a la lista de `GrafanaDashboardTest`, con su tipo.

Todo en el mismo PR. Lo revisa quien mantiene este documento.

## El dashboard

`docs/observability/grafana/accounting-dashboard.json` es el dashboard "Accounting". La plataforma lo copia a `monitoring/grafana/dashboards/` de `tpi-system-compose` y Grafana lo carga solo: en el Grafana de la plataforma no se edita a mano, porque el cambio se pierde.

**Dónde se abre.** El Grafana de la plataforma está en `https://aulaquest.marketplace-utn.tech/grafana/` (por la tailnet, `http://tpi-plataforma.tail767776.ts.net/grafana/`), con usuario: las credenciales las administra Identidad en Vault (`secret/tpi/identity/grafana`), así que se piden a quien administra la plataforma. Dashboards → "Accounting", con la variable `job` en `accounting-service`. Antes de tomar un panel como evidencia, conviene confirmar que Prometheus está levantando el micro (target `accounting-service` en `up`): si el target está caído, los paneles quedan vacíos sin avisar.

**La copia de la plataforma no se actualiza sola.** Un cambio del JSON en este repo llega a Grafana recién cuando alguien lo copia a `monitoring/grafana/dashboards/accounting.json` de `tpi-system-compose` con un PR.

| Fila | Qué muestra |
|---|---|
| Resumen | lo que hay que mirar primero: instancias UP, outbox, mensajes al DLT y respuestas 5xx |
| HTTP | pedidos, status, tiempos y errores por endpoint, y las lecturas de docentes y ADMIN rechazadas con 503 (#528) |
| JVM y recursos | heap, hilos, CPU, GC, conexiones a MySQL y líneas de log por nivel |
| Mensajería (Kafka) | outbox, relay, espera de una fila hasta publicarse (p50 y p95), mensajes de entrada, duplicados y DLT |
| Monedas | créditos, débitos de compras, reversiones y conciliación |
| Vidas | compras, movimientos del ledger por tipo y conciliación (última corrida, descuadres, corridas y duración) |
| Desafíos | cierres de intento de Motor, por resultado y por motivo de rechazo, y reservas de desafío al iniciar un intento, por resultado y por motivo de rechazo |
| Holds de monedas | comandos de Mercado por comando y resultado, rechazos por motivo, y el job de vencimiento (corridas y holds por resultado) |
| Inventario | ítems acreditados, cargas gastadas por los intentos, equipar y desequipar, y revocaciones |
| Cuentas | aplicaciones de PAR-12 por origen y resultado, lecturas y refrescos de su caché; permisos concedidos, denegados y no disponibles; duración de las llamadas a Cursos; altas, reactivaciones, bajas y archivados por acción y resultado; cohortes con el archivado trabado y cuentas que fallaron al archivar; llamadas de servicios según afirmen o no la organización; diagnóstico de reservados contra los holds `PENDING` (última corrida, cuentas que no coinciden y corridas) |
| Auditoría | `CRITICAL` desde el arranque, logs `CRITICAL:` por dominio, líneas de auditoría `CRITICAL` y rechazadas por acción y todas por resultado (B4); filas y tamaño de cada tabla espejo `<tabla>_audit` y de `audit_entries` (la medición de la retención, B2); filas borradas por la retención, por tabla, y sus corridas por resultado |
| Consumo de Kafka | (#522) el lag de cada consumidor por tópico, con `kafka_consumer_fetch_manager_records_lag_max` del cliente de Kafka, que Spring Boot publica para la fábrica de consumidores que arma. No es una métrica de Accounting. Las fábricas de productores las arma Accounting y les aplica a mano los customizers de Boot, así que también publican las métricas del productor (`kafka_producer_*`) |
| Jobs | (#527) corridas de cada `@Scheduled` por método y resultado, con `tasks_scheduled_execution_seconds_count`, que publica Spring y no es una métrica de Accounting; corridas de la limpieza del outbox; lecturas de los parámetros de holds por organización; corridas del job de reservas trabadas; y si alguna instancia tiene el lock de instancia única (#544) |
| Llamadas a otros servicios | llamadas a Cursos, Backoffice y Motor por servicio y resultado (también las que no salieron por el circuito abierto o el límite de llamadas), su duración media y máxima, los circuitos abiertos y los pedidos de PAR-12 por motivo y resultado (#509) |

- **Una fila por dominio.** Cada dominio agrega sus paneles a su fila.
- **Toda consulta filtra por `{job="$job"}`.** La variable `job` vale `accounting-service`, el nombre con el que Prometheus guarda nuestras métricas.
- **`GrafanaDashboardTest`** falla si una consulta nombra una métrica `accounting_*` que el código no publica o con un sufijo que no es el de su tipo (un counter sin `_total`), si una métrica de su lista no tiene panel, o si una clase `*Metrics` declara una métrica que no está en su lista. Así ni un renombre ni una métrica nueva dejan un panel roto o faltante en silencio.
- **Un panel vacío no siempre es un error.** Un contador que se crea con el primer hecho no existe hasta que ese hecho pasa: "No data" quiere decir que todavía no pasó desde el último arranque.
- **`increase()` no ve el primer hecho de una serie nueva.** Por eso "Mensajes al DLT desde el arranque", en Resumen, muestra el total acumulado y no el aumento por hora.

### Cómo probar un cambio

1. Levantar el micro en local (`.compose` y el perfil `dev`).
2. Levantar un Prometheus que lea `host.docker.internal:8091/actuator/prometheus` con `job_name: accounting-service`, y un Grafana con ese Prometheus como datasource por defecto, llamado `Prometheus`.
3. Importar el JSON (o montarlo como dashboard provisionado) y revisar los paneles que se tocaron.
4. Si se editó desde la pantalla de Grafana, exportar el JSON y reemplazar el archivo del repo.

## Alertas

`docs/observability/alerts/accounting-alerts.yml` tiene las reglas de alerta de Accounting en el formato de `rule_files` de Prometheus (#511, OBS-08). La plataforma todavía no tiene reglas ni Alertmanager: el archivo queda listo para que `tpi-system-compose` lo copie y lo declare en `rule_files` de `monitoring/prometheus.yml`, con el mismo circuito que el dashboard. Hasta entonces, un descuadre o un mensaje en el DLT solo se ve si alguien mira el dashboard.

| Alerta | Severidad | Cuándo salta |
|---|---|---|
| `AccountingReconciliationDiscrepancy` | `critical` | La conciliación de monedas, la de vidas o el diagnóstico de reservados encontró al menos una cuenta descuadrada en 24 h |
| `AccountingReconciliationNotRunning` | `warning` | Una de las tres no corre hace más de 26 h (durante 1 h), en un pod que ya corrió alguna vez: el gauge vale 0 hasta la primera corrida, así que no salta después de cada deploy |
| `AccountingReconciliationFailed` | `warning` | Una de las tres conciliaciones terminó con una falla en las últimas 24 h (`runs_total{result="failed"}`): ese día no se vio ningún descuadre. `NotRunning` no la ve, porque una corrida fallida también mueve el gauge `last_run` |
| `AccountingArchiveStuck` | `warning` | Una cohorte sigue con el archivado `PENDING` durante 30 minutos |
| `AccountingDeadLetter` | `critical` | Un mensaje terminó en el DLT en los últimos 15 minutos, por tópico y motivo |
| `AccountingOutboxDelayed` | `critical` | La fila sin publicar más vieja del outbox tiene más de 5 minutos (durante 5 minutos), el mismo umbral que el `DELAYED` del health |
| `AccountingDependencyCircuitOpen` | `warning` | El circuito de un servicio destino abrió una y otra vez durante 5 minutos (#509): se lee con `max_over_time(...[1m])`, así que los momentos semiabiertos de una caída larga no la reinician. En un destino que se llama poco el semiabierto puede durar mucho con el gauge en 0 y la alerta se apaga aunque siga caído: ahí mirar `accounting_gateway_requests_seconds_count` con `result="unavailable"` |
| `AccountingCriticalLog` | `critical` | Un log `CRITICAL:` en los últimos 10 minutos, por dominio |
| `AccountingReservationRejectedUnexpectedly` | `warning` | Una reserva de desafío rechazada por un motivo que no es `insufficient_lives` ni `reservation_in_progress` (transitorio: un lock ocupado, 503 con `Retry-After`) |

- **Se validan con `promtool`:** `docker run --rm -v "<ruta>/docs/observability/alerts:/rules:ro" --entrypoint promtool prom/prometheus check rules /rules/accounting-alerts.yml`.
- **`GrafanaDashboardTest` controla que cada métrica `accounting_*` que nombra una regla se publique**, con un sufijo de su tipo: un renombre rompe el build, como con los paneles.
- **Filtran por `job="accounting-service"`**, el nombre con el que la plataforma guarda nuestras métricas: el scrape `eureka` de `tpi-system-compose` le pone el nombre de la app en minúsculas. Un contenedor local levantado por docker-labels usa el nombre de su contenedor, y una instancia con `hint` queda como `accounting-service-variant`.
- **Dependen de que las series existan en 0 desde el arranque:** con `increase()`, la primera falla de una serie que nace con ella no se ve. Una métrica nueva sobre la que se alerta se registra en 0.

## Catálogo

Los nombres son los que ve Prometheus.

| Métrica | Tipo | Tags | Código | Detalle |
|---|---|---|---|---|
| `accounting_coins_credit_total` | counter | `result` | `CoinsCreditMetrics` | `coins-reference.md`, 5.8 |
| `accounting_coins_debit_total` | counter | `result`, `movement_type` | `CoinsDebitMetrics` | `coins-reference.md`, 5.8 |
| `accounting_coins_grant_total` | counter | `result`, `action`, `reason` | `CoinsGrantMetrics` | `coins-reference.md`, 12 |
| `accounting_coins_reversal_total` | counter | `result`, `reason` | `CoinsReversalMetrics` | `coins-reference.md`, 5.8 |
| `accounting_coins_purchase_refund_total` | counter | `result`, `reason` | `PurchaseRefundMetrics` | `coins-reference.md`, 13 |
| `accounting_coins_chest_coin_prize_total` | counter | `result`, `reason` | `ChestCoinPrizeMetrics` | `coins-reference.md`, 14 |
| `accounting_coins_reconciliation_runs_total` | counter | `result` | `CoinsReconciliationMetrics` | `coins-reference.md`, 5.7 |
| `accounting_coins_reconciliation_accounts_total` | counter | `result` | `CoinsReconciliationMetrics` | `coins-reference.md`, 5.7 |
| `accounting_coins_reconciliation_discrepancies_total` | counter | — | `CoinsReconciliationMetrics` | `coins-reference.md`, 5.7 |
| `accounting_coins_reconciliation_duration_seconds` | timer | — | `CoinsReconciliationMetrics` | `coins-reference.md`, 5.7 |
| `accounting_coins_reconciliation_last_run_seconds` | gauge | — | `CoinsReconciliationMetrics` | `coins-reference.md`, 5.7 |
| `accounting_lives_purchase_total` | counter | `result` | `LivesMetrics` | `persona-3-entrega-d.md`, "Métricas" |
| `accounting_lives_movements_total` | counter | `movement_type` | `LivesMetrics` | `persona-3-entrega-c.md`, "Métricas" |
| `accounting_lives_reconciliation_runs_total` | counter | `result` | `LivesReconciliationMetrics` | `persona-3-entrega-f.md`, "Métricas" |
| `accounting_lives_reconciliation_accounts_total` | counter | `result` | `LivesReconciliationMetrics` | `persona-3-entrega-f.md`, "Métricas" |
| `accounting_lives_reconciliation_discrepancies_total` | counter | `result` | `LivesReconciliationMetrics` | `persona-3-entrega-f.md`, "Métricas" |
| `accounting_lives_reconciliation_duration_seconds` | timer | — | `LivesReconciliationMetrics` | `persona-3-entrega-f.md`, "Métricas" |
| `accounting_lives_reconciliation_last_run_seconds` | gauge | — | `LivesReconciliationMetrics` | `persona-3-entrega-f.md`, "Métricas" |
| `accounting_challenges_liquidation_total` | counter | `result`, `reason` | `ChallengeLiquidationMetrics` | `accounting-modelo.md`, "EVENTO LIQUIDATION_APPLIED". `result` suma `reversed` (un intento liquidado se revirtió, `reason=none`) y `reversal_rejected` (la reversión se rechazó, con su motivo en `reason`, 4.b.b.f), `adjusted` (se aplicó la rectificación de la nota de un intento, `reason=none`) y `adjustment_rejected` (la rectificación se rechazó, con su motivo en `reason`, 4.b.b.g) |
| `accounting_challenges_stale_reservations_total` | counter | `result` | `StaleReservationMetrics` | `accounting-modelo.md`, 4.b.b.b, R3. `result`: `released` (Motor confirmó el fin del intento y se liberó), `kept` (sin prueba suficiente: se vuelve a preguntar), `nothing_to_release` (Motor confirmó el fin, pero ya no había nada que liberar; separado de `kept` desde JOB-01, #527), `failed` (la liberación falló y queda para la próxima corrida), `organization_failed` (falló algo propio en una organización: un conteo por organización, no por intento; queda un ERROR con la excepción) y `engine_unanswered` (Motor no respondió para una organización: un conteo por organización, con un WARN; un valor sostenido en 401/403 apunta a un scope o a una organización mal sembrada). Un intento sin respuesta de Motor (lote inválido) cuenta como `kept` |
| `accounting_challenges_stale_reservations_runs_total` | counter | `result` | `StaleReservationMetrics` | JOB-01 (#527). `result`: `completed` (recorrió todos los candidatos, pase lo que pase con cada uno) o `failed` (un error de Accounting la cortó, con su stack en el log). Si Motor no responde, la corrida termina como `completed` |
| `accounting_challenges_reservations_total` | counter | `result`, `reason` | `ChallengeReservationMetrics` | `result`: `created` (reserva nueva), `retried` (se reanuda un intento que ya tiene hold, o ítems ya reservados) o `rejected` (con su `reason`). Un reintento sin vida en juego y sin ningún ítem reservado no se distingue de uno nuevo y cuenta como `created` (HOLD-07); `accounting-modelo.md`, 4.b.b.b |
| `accounting_holds_commands_total` | counter | `command`, `transport`, `result`, `reason` | `CoinHoldMetrics` | `coin-holds-reference.md`, "Métricas" |
| `accounting_holds_expiration_runs_total` | counter | `result` | `CoinHoldMetrics` | `coin-holds-reference.md`, "Métricas" |
| `accounting_holds_expiration_holds_total` | counter | `result` | `CoinHoldMetrics` | `coin-holds-reference.md`, "Métricas" |
| `accounting_inventory_credit_total` | counter | `result` | `InventoryMetrics` | `persona-5-inventario.md`, "Métricas" |
| `accounting_holds_parameters_refresh_total` | counter | `result` | `CoinHoldMetrics` | JOB-01 y SCALE-07 (#527). Una por organización y corrida de `HoldParametersBootstrap`. `result`: `read` (leyó las claves, con o sin un valor usable), `failed` (falló esa organización; las demás siguen), `unavailable` (Backoffice o el Gateway no responden para nadie: se corta la corrida) o `deferred` (la carga del arranque agotó su tope de 10 s antes de llegar: la toma la corrida periódica) |
| `accounting_instance_lock_held` | gauge | — | `InstanceLockMetrics` | Revisión de #544 (SCALE-06): 1 mientras esta instancia tiene el lock de instancia única (`InstanceLock`), 0 si no lo tomó o lo perdió. La suma entre instancias tiene que valer 1: más de 1 son dos instancias a la vez, y 0, que nadie lo tiene. Perder el lock no cambia el health (no impide atender HTTP) |
| `accounting_inventory_consumption_total` | counter | `result` | `InventoryMetrics` | `persona-5-inventario.md`, "Métricas" |
| `accounting_inventory_equipment_total` | counter | `action`, `result` | `InventoryMetrics` | `persona-5-inventario.md`, "Métricas" |
| `accounting_inventory_revocation_total` | counter | `result` | `InventoryMetrics` | `persona-5-inventario.md`, "Métricas" |
| `accounting_inventory_expiration_runs_total` | counter | `result` | `InventoryMetrics` | `inventory-reference.md`, 3. Corridas del job de vencimiento de ítems por tiempo (#447): `completed` o `failed` (no pudo listar) |
| `accounting_inventory_expiration_items_total` | counter | `result` | `InventoryMetrics` | `inventory-reference.md`, 3. Ítems que listó el job: `expired`, `skipped` (otro flujo ganó el lock: ya no estaba `AVAILABLE` ni `EQUIPPED`, o ya no vencía) o `failed` (queda para la corrida siguiente). Una cuenta inactiva no cambia el resultado ni se cuenta aparte |
| `accounting_par12_cache_total` | counter | `result` | `Par12Metrics` | Desde el 2026-10-20, PAR-12 por cohorte desde Cursos (`CourseLifeParametersService`): `hit`: valor de la cohorte reutilizado dentro del TTL; `miss`: `GET` a Cursos desde `forCohort` o `prefetch` (vencido o primera vez; cuenta también los que fallan). El alta no es una lectura de esta caché y no cuenta como `miss`; `fresh_reuse`: el alta usó un valor leído para su cohorte dentro de `app.lives.course-parameters.fresh-window`, o esperó el `GET` que ya estaba en vuelo (#510); `refresh`: respuesta de Cursos guardada en la caché. La cohorte no es tag. Con el camino de Backoffice prendido cuenta además sus lecturas de `life_parameters` |
| `accounting_par12_fetch_total` | counter | `action`, `result` | `Par12Metrics` | Cada `GET` de PAR-12 a Cursos (`CourseLifeParametersService`, #509, LIFE-02). `action`: `cache_miss` (`forCohort` o `prefetch` sin valor vigente en la caché) o `fresh` (`freshForCohort`, el alta de una cuenta, que nunca usa la caché). `result`: `fetched`, `unavailable` (Cursos no respondió o rechazó el pedido, o el circuito o el límite de llamadas no lo dejaron salir) o `invalid` (la respuesta no es un PAR-12 válido de esa cohorte). Antes una falla solo dejaba un `WARN`. Las seis series, en 0 desde el arranque |
| `accounting_accounts_authorization_total` | counter | `permission`, `result` | `CourseAuthorizationMetrics` | `participant_read`, `teaching` o `ranking_read`; `granted`, `denied` o `unavailable`. Cuenta las decisiones del adaptador; un error inesperado anterior a la decisión puede quedar sin conteo |
| `accounting_accounts_authorization_courses_seconds` | timer | `permission` | `CourseAuthorizationMetrics` | Tiempo de la llamada al Gateway/Cursos, incluidos los errores |
| `accounting_accounts_lifecycle_total` | counter | `action`, `result` | `AccountLifecycleMetrics` | `action`: `enroll`, `unenroll` o `archive` (el evento atendido; `archive` cuenta por cuenta). `result`: el valor de `AccountLifecycleResult` (`created`, `reactivated`, `deactivated`, `archived` o `already_*` si el evento no cambió nada). `archive` solo cuenta `archived`: una cuenta ya archivada no suma, porque cada reintento de la corrida recorre otra vez toda la cohorte. Se cuenta después del commit; un evento que lanza no suma |
| `accounting_accounts_archive_failures_total` | counter | — | `AccountLifecycleMetrics` | Cuentas que fallaron al archivarse (`AccountArchiveWorkerImpl`, #511, COIN-04), una por cuenta y por corrida: el supervisor reintenta la cohorte cada `app.accounts.archive-retry-fixed-delay`, así que una cuenta trabada mantiene la serie subiendo hasta que alguien la arregla. Cada una deja además su `ERROR` con la cuenta y la cohorte. Se cuenta en el momento (el archivado de esa cuenta ya se revirtió). En 0 desde el arranque |
| `accounting_accounts_archive_pending_cohorts` | gauge | — | `AccountLifecycleMetrics` | Cohortes cuyo archivado seguía `PENDING` al terminar la última revisión del supervisor (`AccountArchiveRecoveryDispatcher`, al arrancar y cada `app.accounts.archive-retry-fixed-delay`). Solo la escribe la revisión del supervisor: una cohorte que termina por el disparo posterior al commit, o cuyo disparo falla, se refleja recién en la revisión siguiente (hasta 5 minutos), así que mide lo que la última revisión no pudo completar y no el estado en vivo. Mientras sea mayor que 0 la cohorte rechaza matrículas y su cuenta trabada sigue activa |
| `accounting_accounts_reserved_reconciliation_runs_total` | counter | `result` | `ReservedReconciliationMetrics` | Corridas del diagnóstico de reservados (`ReservedReconciliationJob`, #511, OBS-02): `completed` o `failed`. En 0 desde el arranque |
| `accounting_accounts_reserved_reconciliation_discrepancies_total` | counter | `domain`, `reason` | `ReservedReconciliationMetrics` | Cuentas cuyo reservado no coincide con sus holds `PENDING`, una por línea `ERROR` `CRITICAL: RESERVED_RECONCILIATION_DISCREPANCY` (un invariante roto: también suma a `accounting.logs.critical`, dominio `accounts`). `domain`: `coinholds` (`reserved_balance`) o `lifeholds` (`reserved_lives`). `reason`: `pending_mismatch` (distinto de la suma de los holds `PENDING`) o `reserved_above_total` (solo monedas: `reserved_balance` positivo y mayor que `total_balance`). Una cuenta de monedas puede sumar en los dos motivos. Las tres series válidas, en 0 desde el arranque. Una consulta de solo lectura por tipo de hold, sin locks: es una sola sentencia, así que nunca ve un hold sin su reservado. Solo diagnostica |
| `accounting_accounts_reserved_reconciliation_truncated_total` | counter | `domain` | `ReservedReconciliationMetrics` | Corridas del diagnóstico de reservados que cortaron la lista en `app.accounts.reserved-reconciliation.max-reported` (500 por defecto): había más cuentas descuadradas que las listadas, y `discrepancies_total` cuenta solo las listadas. Deja un `WARN` `RESERVED_RECONCILIATION_TRUNCATED`. `domain`: `coinholds` o `lifeholds`. En 0 desde el arranque |
| `accounting_accounts_reserved_reconciliation_last_run_seconds` | gauge | — | `ReservedReconciliationMetrics` | Segundos epoch del final de la última corrida, termine como termine; 0 si no hubo |
| `accounting_accounts_organization_assertion_total` | counter | `result` | `OrganizationAssertionMetrics` | Llamadas de otros servicios a rutas privadas según cómo les fue con la regla de organización (la organización es el header `X-Organization-Id` que el Gateway escribe desde el claim firmado; el query `organization_id` solo se compara): `present` (query igual al header), `absent` (sin query), `invalid` (no es UUID: 400), `mismatch` (query distinto del header: 403 `organization-mismatch`) o `required` (sin header: 403 `organization-required`). Un header que llega mal formado también es 403 `organization-required`, pero se cuenta como `invalid` y el mensaje lo dice |
| `accounting_gateway_requests_seconds` | timer | `target`, `result` | `GatewayMetrics` | Cada llamada a otro servicio por el Gateway (`RestGatewayClient`, #509, OBS-04), con su duración. `target`: el `audience` del destino (`course-service`, `backoffice-service`, `engine-challenge-service`). `result`: `success`, `unavailable` (timeout, conexión rechazada o un estado transitorio: es lo único que cuenta para el circuito), `forbidden`, `not_found`, `unauthorized`, `bad_response`, `failed`, y las que Accounting no mandó: `circuit_open` (el circuito del destino estaba abierto) y `bulkhead_full` (ya había `app.gateway.max-concurrent-calls` en curso). No cuenta el pedido del token de servicio. Todas las series de cada destino conocido, en 0 desde el arranque |
| `accounting_gateway_circuit_open` | gauge | `target` | `GatewayMetrics` | 1 mientras el circuito de un destino está abierto y rechaza todas las llamadas, 0 cerrado o semiabierto (probando con `app.gateway.circuit-half-open-calls` llamadas). Se lee del circuit breaker en cada scrape, sin consultar nada |
| `accounting_messaging_outbox_pending` | gauge | — | `MessagingMetrics` | `persona-8-handoff.md`, 11 |
| `accounting_messaging_outbox_oldest_pending_age_seconds` | gauge | — | `MessagingMetrics` | `persona-8-handoff.md`, 11 |
| `accounting_messaging_outbox_publish_total` | counter | `result` | `MessagingMetrics` | `persona-8-handoff.md`, 11 |
| `accounting_messaging_outbox_publish_lag_seconds` | timer con histograma | — | `MessagingMetrics` | `persona-8-handoff.md`, 11 |
| `accounting_messaging_inbound_total` | counter | `topic`, `result` | `MessagingMetrics` | `persona-8-handoff.md`, 11. Lo cuentan los tres listeners: `InboundEventsListener` (`accounting.events` y `market.events`, cada uno en su container desde MSG-02), `ChallengeEventsListener` y, desde OBS-03 (#522), `CoursesEventsListener` |
| `accounting_messaging_outbox_cleanup_total` | counter | `result` | `MessagingMetrics` | JOB-01 (#527). Una por corrida de `OutboxCleanupJob`: `completed` o `failed` (una tanda falló, por ejemplo un `DELETE` que MySQL rechaza con binlog `STATEMENT`; lo ya borrado queda borrado) |
| `accounting_messaging_inbound_duplicate_total` | counter | `event_type` | `MessagingMetrics` | `persona-8-handoff.md`, 11 |
| `accounting_messaging_inbound_disabled_total` | counter | `event_type` | `MessagingMetrics` | Comandos de entrada propios que llegaron con su handler apagado por flag (MSG-06, #508); cada uno va al DLT con el código `HANDLER_DISABLED`. `event_type` sale del catálogo `OwnedInboundTypes`, nunca de un mensaje sin filtrar. También suma `accounting_messaging_inbound_total{result="rejected"}`. Panel «Comandos propios con el handler apagado» |
| `accounting_messaging_dlt_total` | counter | `topic`, `reason` | `MessagingMetrics` | `persona-8-handoff.md`, 11. `reason`: `malformed`, `retries_exhausted` o `rejected` (rechazo definitivo de un mensaje bien formado; ver `docs/runbooks/dlt-y-reprocesamiento.md`) |
| `accounting_audit_lines_total` | counter | `action`, `result` | `AuditMetrics` | Cada línea que escribe `AuditLogger`, cuando la escribe: con `record`, después del commit (nunca si se revierte); con `recordNow`, en el momento. `action` es la acción en minúsculas, un conjunto fijo del código. La serie nace con la primera línea de esa acción y resultado. Ver `audit.md` |
| `accounting_logs_critical_total` | counter | `domain` | `CriticalLogMetrics` | Cada `ERROR` cuyo mensaje empieza con `CRITICAL:` (`logs.md`, "Niveles"), contado por un filtro de Log4j2 sobre el logger raíz, sin tocar los puntos de llamada. Una serie por dominio (incluido `catalog`, desde `ParameterCatalogPublisher`, que solo avisa con `WARN`), en 0 desde el arranque. No cuenta la auditoría |
| `accounting_audit_table_rows` | gauge | `table` | `AuditMetrics` | Filas exactas (`COUNT(*)`, su costo crece con la tabla) de cada tabla de auditoría, medidas por `AuditTableSizeMetricsJob` una vez por hora (`app.audit.size-metrics.*`). El gauge de una tabla que una migración borra conserva su último valor hasta el reinicio. Ver `audit.md`, "Retención", con el umbral para pasar a filas aproximadas |
| `accounting_audit_table_bytes` | gauge | `table` | `AuditMetrics` | Datos más índices según `information_schema.TABLES`: aproximado, MySQL 8 lo actualiza hasta una vez cada 24 h (`information_schema_stats_expiry`). Mismo job |
| `accounting_audit_retention_rows_total` | counter | `table` | `AuditMetrics` | Filas de auditoría borradas por la retención (`AuditRetentionJob`), por tabla alcanzada. Una serie en 0 por cada tabla de `AuditRetentionTables.COVERED` desde el arranque. Lo borrado se cuenta tanda por tanda, también si después la cohorte falla. Qué se borra y cuándo: `audit.md`, "Retención" |
| `accounting_audit_retention_runs_total` | counter | `result`, `reason` | `AuditMetrics` | Corridas del job de retención: `completed`/`none`, `skipped`/`backoffice_unavailable` (cualquier falla de la llamada a Backoffice por el Gateway: caído, 401, 403 o 404), `skipped`/`invalid_parameters` (PAR-16 inválido, o tan tan grande que el vencimiento sale del rango de fechas: no se borra nada) , `failed`/`database` (falló la lectura de las cohortes, o una cohorte; las demás siguieron) y `failed`/`unexpected` (una organización falló por algo inesperado, por ejemplo un `organization_id` mal formado: no se borró nada de ella y las demás siguieron). Las cinco series en 0 desde el arranque |
| `accounting_analytics_rejected_total` | counter | `reason` | `AnalyticReadMetrics` | SCALE-04 (#528): lecturas de docentes y ADMIN (los endpoints con `@AnalyticRead`: economía de la cohorte y de la organización, sus movimientos, los ajustes manuales de la organización y los dos reportes de conciliación) que respondieron 503 `SERVICE_BUSY` con `Retry-After`. `busy`: estaban corriendo `app.analytics.max-concurrent` lecturas durante toda la espera (`app.analytics.permit-wait`), la cuenta `AnalyticReadLimiter`. `timeout`: una consulta de la economía, los movimientos o los ajustes pasó `app.analytics.query-timeout` y Connector/J la cortó, la cuenta `AnalyticReadExceptionHandler` (los reportes de conciliación no llevan ese tope: sus consultas son por cuenta y las comparte el job). El tope es por consulta, no por pedido: un pedido corre varias, así que puede tener la conexión varias veces `query-timeout` sin llegar a `timeout`. Un timeout de otra ruta también responde 503, pero no se cuenta. Las dos series en 0 desde el arranque. Un `busy` sostenido pide subir el tope (con el pool: `ConnectionLimitsConfigTest`); un `timeout`, revisar la consulta o su índice. Panel: `sum by (reason) (increase(accounting_analytics_rejected_total{job="$job"}[1h]))`, en la fila HTTP |

`accounting-modelo.md` está en `docs/`; los otros documentos de detalle, en `docs/app_doc/`.

`AuditTableSizeMetricsJob` toma la lista de tablas de `information_schema`, así que una espejo nueva se mide sin tocar el código. Si la base falla, quedan los últimos valores y sale un `WARN`. Las series nacen con la primera medición, un minuto después del arranque.

`OutboxBacklogMetricsJob` hace una sola lectura del outbox y la deja en dos lugares: los dos gauges y `OutboxBacklogState`. El health del outbox (`OutboxHealthIndicator`, estado `DELAYED`) lee esa misma lectura del estado, no de los gauges, y no consulta la base: ver `health.md`.

Además de estas, Spring Boot publica solo las métricas de HTTP (`http_server_requests_seconds_*`, con el endpoint como plantilla en `uri`, nunca con el id), de la JVM (`jvm_*`) y del proceso. No siguen esta convención porque no son nuestras, y no se les agregan tags.

## Mediciones

Una optimización entra con su medición de antes y de después, sobre la métrica que ya mide eso. Si no mejora, se anota igual y el cambio no entra.

### Conciliación de vidas por lotes (HU107, 2026-10-16)

**Qué cambió.** Antes, `LivesReconciliationServiceImpl` conciliaba de a una cuenta, cada una en su transacción y con la cuenta bloqueada (`lockById`): unas 6 consultas por cuenta. Ahora cada lote se lee en dos consultas sin lock, `AccountAccessService.findReconciliationSnapshots` (los contadores guardados) y `LivesLedgerRepository.reconciliationSums` (el ledger agrupado por cuenta, con las mismas reglas que `sumQuantity`, `sumNetLivesLost` y `existsInitialCredit`).

- **Sin falsas alarmas:** una cuenta que no da `CONSISTENT` en esa lectura, o que no aparece en ella, se vuelve a conciliar con el camino de antes (`reconcileAccount`, con lock y en su transacción corta). Solo ese camino deja el WARN y suma a `accounting.lives.reconciliation.discrepancies`, así que una escritura que cae entre las dos lecturas nunca termina en una alerta.
- **Si falla la lectura del lote:** el lote sigue de a una cuenta, como antes, y una cuenta ilegible queda `INCONCLUSIVE` sin cortar la corrida.
- **Comportamiento:** el mismo. Solo diagnostica, en READ COMMITTED, con el mismo resumen y las mismas métricas. Lo usan el job nocturno (`reconcileAll`) y el reporte de cohorte para ADMIN (`reconcileCohort`).
- **Cuentas:** `findReconciliationSnapshots` también trae `totalBalance`, así que la conciliación de monedas puede usar la misma lectura.

**Cómo se midió.**
- **Herramienta:** `LivesReconciliationBenchmark`, contra el MySQL 8.0 de Testcontainers, en una notebook con Windows 11 y Docker Desktop.
- **Datos:** 2000 cuentas cargadas por los caminos de la aplicación (alta con crédito inicial, una compra cada tres cuentas y una pérdida cada cuatro) y un 1 % descuadrado a propósito.
- **Corridas:** el job corre 3 veces seguidas, con lotes de 200, y se mide la misma duración que registra `accounting.lives.reconciliation.duration`.
- **Para repetirla:** `./mvnw test -Dtest=LivesReconciliationBenchmark -Dbenchmark.accounts=2000 -Djacoco.skip=true`. No corre en el `verify`, y deja el resultado en `target/benchmark/lives-reconciliation.txt`.

| | Corrida 1 | Corrida 2 | Corrida 3 | Por cada 1000 cuentas |
|---|---|---|---|---|
| Antes (una transacción con lock por cuenta) | 38,9 s | 36,4 s | 36,6 s | ~18,3 s |
| Después (dos consultas por lote) | 1,1 s | 0,85 s | 0,84 s | ~0,42 s |

Unas 43 veces más rápido. Las tres corridas encontraron las mismas 20 discrepancias antes y después. La primera corrida de cada caso es más lenta porque calienta las cachés. El panel "Duración de la conciliación" del dashboard (`accounting_lives_reconciliation_duration_seconds`) muestra el cambio en producción sin tocar nada.

### Conciliación de monedas por lotes (#528, 2026-11-23)

**Qué cambió.** Lo mismo que se hizo en vidas. Antes, `BalanceReconciliationServiceImpl` conciliaba de a una cuenta, cada una en su transacción y con la cuenta bloqueada (`lockById` y `sumAmountByAccount`). Ahora cada lote se lee en dos consultas sin lock: `CoinsAccountPort.findBalanceSnapshots` (los saldos guardados, con la misma lectura que vidas) y `CoinsLedgerRepository.sumAmountByAccounts` (el ledger del lote agrupado por cuenta).

- **Sin falsas alarmas:** una cuenta que no cuadra en esa lectura, o que no aparece en ella, se vuelve a conciliar con lock (`reconcileAccount`). Solo ese camino deja el WARN y suma a `accounting.coins.reconciliation.discrepancies`.
- **Si falla la lectura del lote:** el lote sigue de a una cuenta, como antes.
- **Comportamiento:** el mismo reporte y el mismo resumen, con las mismas métricas. Lo usan el job nocturno (`reconcileAll`) y el reporte de cohorte para ADMIN (`reconcileCohort`), que deja de tener un hilo HTTP y una conexión tomados mientras bloquea cuenta por cuenta.

**Cómo se midió.**
- **Herramienta:** `LivesReconciliationBenchmark`, que corre también la conciliación de monedas, contra el MySQL 8.0 de Testcontainers, en una notebook con Windows 11 y Docker Desktop. El "antes" se corrió sobre `develop` (`0550b5b7`) y el "después" sobre la rama, el mismo día y en la misma máquina.
- **Datos:** 2000 cuentas cargadas por los caminos de la aplicación. Las cuentas del benchmark no tienen asientos de monedas, así que lo que se mide es el costo por cuenta del recorrido (el lock, la transacción y la consulta), no el de sumar muchos asientos.
- **Corridas:** una corrida del job de monedas por versión, con lotes de 200.

| | Duración | Por cada 1000 cuentas | Resultado |
|---|---|---|---|
| Antes (una transacción con lock por cuenta) | 49,9 s | ~25 s | 0 discrepancias, 0 inconclusas |
| Después (dos consultas por lote) | 0,78 s | ~0,39 s | 0 discrepancias, 0 inconclusas |

Unas 64 veces más rápido. Una corrida sola por versión, así que es una referencia y no un promedio. En producción el cambio se ve en el panel de duración de la conciliación de monedas (`accounting_coins_reconciliation_duration_seconds`).

### Caché de PAR-12 (Sprint 3, M1, 2026-10-18)

**Qué cambió.** La caché de una entrada de PAR-12 entró con la #254. Al medirla apareció que cada lectura, aunque saliera de memoria, abría una transacción de solo lectura: `LifeParametersService.current()` tenía `@Transactional(readOnly = true)`, y en MySQL eso cuesta cinco viajes al servidor aunque no se haga ninguna consulta. Ahora `current()` no es transaccional: mira la caché primero y solo un miss abre una transacción de solo lectura (`TransactionTemplate`), o se une a la del que llama. El resto no cambia: dentro de una transacción de escritura lee la tabla sin usar ni poblar la caché, y el refresco sigue siendo después del commit.

**Cómo se midió.**
- **Herramienta:** `Par12CacheBenchmark`, contra el MySQL 8.0 de Testcontainers, en una notebook con Windows 11 y Docker Desktop.
- **Qué se mide:** 20.000 lecturas de `LifeParametersService.current()` (el camino de Backoffice, apagado desde el 2026-10-20; desde entonces PAR-12 por cohorte lo cachea `CourseLifeParametersService`) fuera de una transacción de escritura, que es como lo lee una consulta de cuenta, después de aplicar un PAR-12 por el caso de uso real y de 2000 lecturas de calentamiento. Por corrida se anotan el tiempo por lectura, las consultas SQL y las transacciones que cuenta Hibernate, los viajes al servidor (`Questions` de MySQL) y los `hit`/`miss` de `accounting.par12.cache`.
- **Corridas:** 3 por versión.
- **No se puede repetir:** `Par12CacheBenchmark` y `LifeParametersService` se borraron el 2026-10-30 (`83f10f40`), junto con el camino de Backoffice de PAR-12. La medición queda como registro histórico.

| | Por lectura (3 corridas) | Consultas SQL | Transacciones | Viajes a MySQL | `hit` / `miss` |
|---|---|---|---|---|---|
| Sin caché (`cache-enabled=false`) | 4,46 ms · 4,34 ms · 4,32 ms | 20.000 | 20.000 | 120.000 (6 por lectura) | 0 / 20.000 |
| Caché de la #254 (transacción en cada lectura) | 3,11 ms · 3,10 ms · 3,08 ms | 0 | 20.000 | 100.000 (5 por lectura) | 20.000 / 0 |
| Caché sin transacción en el hit | 1,5 µs · 0,9 µs · 0,8 µs | 0 | 0 | 0 | 20.000 / 0 |

Valores de cada corrida, por las 20.000 lecturas. La caché de la #254 ahorraba solo la consulta, uno de los seis viajes, y era un 30 % más rápida que leer la tabla. Sin la transacción del hit, la lectura deja de tocar la base y baja de milisegundos a microsegundos. Con el flag apagado el comportamiento no cambió: se midió antes y después del arreglo, con los mismos seis viajes por lectura.

**Cómo leer los números.** Los milisegundos absolutos están inflados por la red de Docker Desktop. Contra un MySQL en la misma red de la plataforma, cada viaje cuesta menos, pero la proporción es la misma, porque la diferencia sale de los viajes al servidor. Lo que se mide es la lectura de PAR-12, no un pedido HTTP entero: un `GET /accounts/me` también consulta a Cursos por el Gateway, y esa llamada pesa más que esto. Lo que se gana es que una lectura de cuenta deja de ocupar una conexión del pool y cinco viajes a MySQL solo por leer `maxLives`. En producción, la proporción de `hit` y `miss` se ve en el panel de la caché de PAR-12 (`accounting_par12_cache_total`).

### Ranking paginado (Sprint 3, M2, 2026-10-18)

**Qué cambió.** Con la #271, `GET /courses/{courseId}/accounts` devuelve páginas (`page`, `size`, por defecto 500 y como máximo 1000) en vez de la cohorte entera. La consulta ya era una sola proyección antes de la #271, sin N+1 ni entidades cargadas. Lo único que cambió es que ahora lleva `LIMIT size + 1 OFFSET page * size`, y la fila de más se usa solo para `has_next`.

**Cómo se midió.**
- **Herramienta:** `RankingSummaryBenchmark`, contra el MySQL 8.0 de Testcontainers, en una notebook con Windows 11 y Docker Desktop.
- **Qué se mide:** lo mismo que `RankingSummaryPerformanceIntegrationTest`, el repositorio más el mapper, que es todo el acceso a la base del caso de uso. "Antes" es la consulta de antes de la #271: la misma proyección y el mismo orden, sin `LIMIT` ni `OFFSET`.
- **Datos:** cohortes de 120, 1000, 5000 y 20.000 cuentas, con otras 5 cohortes de 1000 en la misma tabla para que la consulta tenga que filtrar.
- **Corridas:** mediana de 7, después de 3 de calentamiento.
- **Para repetirla:** `./mvnw test -Dtest=RankingSummaryBenchmark -Dbenchmark.cohorts=120,1000,5000,20000 -Djacoco.skip=true`. No corre en el `verify`, y deja el resultado en `target/benchmark/ranking-summary.txt`.

| Cohorte | Antes: cohorte entera | Después: primera página | Después: última página | Después: todas las páginas |
|---|---|---|---|---|
| 120 | 5,4 ms | 6,4 ms | 6,5 ms (página 1) | 6,8 ms (1 página) |
| 1000 | 7,9 ms | 6,0 ms | 6,9 ms (página 2) | 12,1 ms (2 páginas) |
| 5000 | 17,2 ms | 5,6 ms | 14,6 ms (página 10) | 102,3 ms (10 páginas) |
| 20.000 | 65,2 ms | 5,7 ms | 49,3 ms (página 40) | 1116,9 ms (40 páginas) |

**Resultado.**
- **En una cohorte real no hay nada que ganar.** Con hasta 500 alumnos (HU14 mide 120), la primera página es la cohorte entera, con la misma consulta y el mismo tiempo. La diferencia de 1 ms está dentro del ruido.
- **Lo que gana es el techo de cada pedido.** La primera página tarda lo mismo con 1000 alumnos que con 20.000, y el cuerpo de la respuesta no pasa de `size` filas. Antes, el tiempo y el tamaño crecían con la cohorte.
- **Leer el ranking entero cuesta más que antes con cohortes grandes.** Con `OFFSET`, MySQL recorre y descarta todas las filas de las páginas anteriores, así que la última página cuesta casi lo que la cohorte entera y la suma de todas crece con el cuadrado del tamaño: 6 veces más con 5000 alumnos y 17 veces más con 20.000. Además, cada página es un pedido HTTP propio, con su autorización `RANKING_READ` contra Cursos, que esta medición no incluye.

**Qué se hace con esto.** No se cambia nada. El ranking de un curso real entra en una página, y ahí la paginación no cuesta ni ahorra. El costo cuadrático solo aparece en cohortes de miles de alumnos, que hoy la plataforma no tiene. Si llegan a existir, la salida es pasar a un cursor por `id` (`WHERE id > :after ORDER BY id LIMIT size`), que cuesta lo mismo en cualquier página y no repite ni salta filas cuando la cohorte cambia entre pedidos. Eso cambia el contrato que Roadmap ya implementó (`page`/`size`), así que se coordina con ese equipo (ver `docs/accounting-modelo.md`, "Performance (G12-HU14 T03)").

### Reserva de desafío (Sprint 3, F1, 2026-10-18)

**Qué se midió.** `POST /courses/{courseId}/challenge-reservations`, el camino que Motor llama al iniciar cada intento. No cambió ningún código: se midió para saber si había algo que ganar. Cada reserva toma el lock de la cuenta, mira el registro de cierres (`challenge_settlements`) y el hold existente, crea el hold de vida si hay vida en juego, y reserva los ítems equipados (uno por uno, con su propio lock).

**Cómo se midió.**
- **Herramienta:** `ChallengeReservationBenchmark`, contra el MySQL 8.0 de Testcontainers, por el endpoint real y la cadena de seguridad con MockMvc. No pasa por Tomcat ni por la serialización HTTP, así que los 50 hilos de Tomcat no intervienen. Sí intervienen el pool de conexiones y el lock de 5 s.
- **Máquina:** Windows 10, 8 CPUs, Java 21. El pool de Hikari del contexto de test es de **10** conexiones; la aplicación usaba 15 en esa medición y usa 30 desde #528 (`spring.datasource.hikari.maximum-pool-size`). `innodb_lock_wait_timeout` vale 5, como en la aplicación.
- **Datos:** cada corrida usa una cuenta nueva con 3 vidas y los ítems equipados por la compra y el equipamiento reales (tipo y efecto `BOOST_XP`, que aplican a cualquier desafío).
- **Corridas:** mediana de 7 después de 3 de calentamiento. En los escenarios concurrentes, el tiempo total es la mediana y los códigos son la suma de las 7 corridas medidas.
- **Para repetirla:** `./mvnw test -Dtest=ChallengeReservationBenchmark -Djacoco.skip=true`. No corre en el `verify`, y deja el resultado en `target/benchmark/challenge-reservation.txt`. Para solo los `EXPLAIN` con más datos: `-Dtest=ChallengeReservationBenchmark#explainTheQueriesWithManyReservedItems -Dbenchmark.noiseAccounts=300`.

**Una reserva sola** (mediana, por el endpoint):

| Ítems equipados | Sin vida en juego | Con vida en juego |
|---|---|---|
| 0 | 22,3 ms | 30,1 ms |
| 3 | 37,2 ms | 44,0 ms |
| 10 | 69,2 ms | 73,9 ms |
| 30 | 162,7 ms | 178,8 ms |

Un **reintento** de un intento que ya tiene hold tarda lo mismo con 0 y con 10 ítems: 24,0 ms y 21,5 ms.

**Varios intentos a la vez sobre la misma cuenta** (hilos que arrancan juntos, cada uno con su `challenge_id`; "vidas justas" son la mitad de los hilos). Los códigos son 201 / 409 / 503 / otros, sumados en las 7 corridas:

| Hilos | Total con vidas de sobra | Códigos | Total con vidas justas | Códigos |
|---|---|---|---|---|
| 4 | 82 ms | 28 / 0 / 0 / 0 | 97 ms | 14 / 14 / 0 / 0 |
| 8 | 160 ms | 56 / 0 / 0 / 0 | 134 ms | 28 / 28 / 0 / 0 |
| 16 | 316 ms | 112 / 0 / 0 / 0 | 241 ms | 56 / 56 / 0 / 0 |
| 32 | 700 ms | 224 / 0 / 0 / 0 | 472 ms | 112 / 112 / 0 / 0 |

**Varias cuentas distintas a la vez** (una reserva por cuenta, sin ítems):

| Hilos | Total | 201 (7 corridas) | Otros |
|---|---|---|---|
| 4 | 82 ms | 28 | 0 |
| 8 | 151 ms | 56 | 0 |
| 16 | 196 ms | 112 | 0 |
| 32 | 258 ms | 224 | 0 |

**Las consultas del camino** (`EXPLAIN ANALYZE` con estadísticas al día, 300 cuentas de relleno con 30 ítems cada una, primero equipados y después todos reservados, unos 9000 ítems):

| Consulta | Índice | Filas leídas | Tiempo |
|---|---|---|---|
| Lock de la cuenta | `uq_student_accounts_student_course` | 1 | menos de 0,1 ms |
| Registro de cierres (`FOR SHARE`) | `uq_challenge_settlements_account_challenge` | 0 | menos de 0,1 ms |
| Hold por cuenta e intento | `uq_life_holds_account_challenge` | 1 | menos de 0,1 ms |
| Ítems equipados de la cuenta | `uq_inventory_items_account_order` (por `account_id`) o intersección con `idx_inventory_items_status` | 30 | 0,3 a 0,4 ms |
| Ítems reservados del intento | `uq_inventory_items_account_order` (por `account_id`) o intersección con `idx_inventory_items_status` | 30 | 0,2 a 0,4 ms |

Con las 300 cuentas de relleno reservadas, una reserva de 10 ítems tardó 69,4 ms, lo mismo que sin relleno (69 a 74 ms).

**Resultado.**
- **No hay nada que ganar en las consultas.** Todas toman menos de 1 ms, contra 22 a 179 ms de la reserva entera. Cuando un estado (`EQUIPPED` o `RESERVED`) tiene miles de filas en la tabla, MySQL usa el índice de la cuenta y lee solo los ítems de esa cuenta. No hace falta un índice nuevo.
- **El costo crece con los ítems, no con las consultas:** unos 4 a 5 ms por ítem equipado y unos 7 ms por crear el hold. Por descarte, el tiempo estaría en lo que se escribe por cada ítem (lock, update, auditoría y outbox). Esto es una deducción y no se midió directamente.
- **Misma cuenta:** los pedidos hacen fila por el lock y el total crece casi lineal, unos 22 ms por pedido (700 ms con 32). Ni con 32 pedidos a la vez se acercó a los 5 s del lock, así que no hubo ningún 503. No hubo 500 en ningún escenario, y los 409 fueron siempre por falta de vidas.
- **Cuentas distintas:** 32 reservas tardan 258 ms contra los 700 ms de la misma cuenta. El paralelismo existe pero no es total, porque el pool de conexiones es de 10 en este contexto.

**Límites de la medición.**
- Sin Tomcat ni HTTP real (ver arriba).
- El escenario concurrente más pesado tiene 32 hilos y 0 ítems. No se midieron 32 pedidos a la vez con ítems equipados.
- Con una cuenta bloqueada más de 5 s la reserva responde 503 `RESOURCE_BUSY` con `Retry-After`; eso lo prueba un test del build, no el benchmark.
- Los planes dependen de que MySQL tenga estadísticas al día. En una primera corrida, con las estadísticas viejas de una tabla recién cargada, el optimizador estimó mal y llevó a una conclusión equivocada; el benchmark ahora corre `ANALYZE TABLE` antes de los `EXPLAIN`. En producción las estadísticas se recalculan solas; no se midió.

**Qué se hace con esto.** No se cambia nada. El peor caso medido, 30 ítems equipados, tarda 179 ms, muy por debajo de los 20 s de espera de Motor. Si algún día el costo por ítem molesta, el lugar para mirar es la escritura por ítem y no la lectura, y se medirá antes de tocar.

**Tests del build.** `ChallengeReservationConcurrencyMySqlIntegrationTest` cubre cuatro casos sin aserciones de tiempo: un lock retenido más allá del timeout (503 `RESOURCE_BUSY` con `Retry-After`, sin reservar nada, y la misma reserva funciona al soltarlo), el pool de conexiones agotado (503 `SERVICE_BUSY` con `Retry-After`, sin reservar nada, y la misma reserva funciona al liberar las conexiones), muchos intentos sobre una cuenta (solo 201, 409 por falta de vidas o 503, y `reserved_lives` igual a los holds `PENDING`) y muchas cuentas distintas (todas 201).

**Alertas sugeridas.** Hoy la plataforma no tiene reglas de alerta ni Alertmanager: `monitoring/prometheus.yml` de `tpi-system-compose` no declara `rule_files`. La primera de estas consultas ya es una regla de `docs/observability/alerts/accounting-alerts.yml` (ver "Alertas", arriba); las otras dos quedan como texto.

- **Rechazos de la reserva que no son falta de vidas.** Motor traduce cada rechazo a un 503 sin leer el motivo, así que este contador es el único lugar donde se ve. Los valores de `reason` salen en minúscula. Un `insufficient_lives` es normal; cualquier otro motivo merece mirarse:

```promql
sum by (reason) (increase(accounting_challenges_reservations_total{result="rejected", reason!="insufficient_lives"}[15m])) > 0
```

- **Reservas que respondieron 503 por la base.** El 503 `RESOURCE_BUSY` (lock de la cuenta) y el 503 `SERVICE_BUSY` (sin conexión libre en el pool) no pasan por el contador anterior: los ve el contador HTTP de Spring, con la plantilla de la ruta en `uri`. El contador no los separa; el WARN de `GlobalExceptionHandler` sí (`Lock contention` o `No database connection available`, este con los contadores del pool):

```promql
sum(increase(http_server_requests_seconds_count{uri="/api/accounting/courses/{courseId}/challenge-reservations", status="503"}[5m])) > 0
```

- **Outbox atrasado.** Las respuestas y los eventos de la reserva salen por el outbox. Este umbral coincide con el `DELAYED` del health (5 minutos por defecto, `accounting.messaging.outbox-health-max-pending-age`):

```promql
accounting_messaging_outbox_oldest_pending_age_seconds > 300
```

### Mensajería bajo carga (Sprint 3, 2026-10-21)

**Qué se midió.** Los dos caminos de Kafka que el relevamiento de carga marcó como riesgo: cuántos cierres de Motor (`CHALLENGE_COMPLETED`) consume el listener común por segundo, y cuántos eventos publica el relay del outbox por segundo. No cambió ningún código de producción.

**Cómo se midió.**
- **Herramienta:** `MessagingThroughputBenchmark`, contra el MySQL 8.0 de Testcontainers y un Kafka 4.1 propio, con tópicos de 3 particiones como los de `.compose/init-topics.sh`. Los cierres pasan por el listener común real.
- **Máquina:** Windows 11, 16 CPUs, Java 21, `kafka-clients` 4.1.1. El pool de Hikari del contexto de test es de 10 conexiones; la aplicación usa 15.
- **Cierres:** 200 cuentas con 5 cierres aprobados de `NORMAL` cada una (1000 mensajes, crédito de 10 monedas, sin vida en juego), publicados de golpe e intercalados. Se mide desde el primer envío hasta que el grupo confirma todos los offsets, que pasa recién después del commit de cada cierre. Antes de medir, un calentamiento asegura que el grupo ya tenga las particiones asignadas.
- **Relay:** con el relay automático apagado, los cierres dejan unas 2000 filas pendientes (`BALANCE_CREDITED` y `LIQUIDATION_APPLIED`, dos por cierre). El benchmark llama al relay en un ciclo, sin la espera de `relay-fixed-delay` entre corridas, con lotes de 100 (el default) y de 500. El valor "con la espera" suma 1 s por corrida a lo medido.
- **Para repetirla:** `./mvnw test -Dtest=MessagingThroughputBenchmark -Djacoco.skip=true`. No corre en el `verify`, y deja el resultado en `target/benchmark/messaging-throughput.txt`. `-Dbenchmark.accounts` y `-Dbenchmark.closuresPerAccount` cambian el volumen.

**Cierres de desafío** (1000 mensajes, dos corridas con el mismo resultado):

| Hilos del listener común | Total | Mensajes por segundo | Por mensaje |
|---|---|---|---|
| 1 (hoy en `develop`) | 33,2 s | 30 | 33 ms |
| 3 (PR #358) | 11,0 a 11,8 s | 85 a 91 | 11 a 12 ms |

**Relay del outbox** (unas 1000 filas por medición, iguales con 1 y 3 hilos):

| Lote (`relay-batch-size`) | Sin espera entre corridas | Con la espera de 1 s | Por evento |
|---|---|---|---|
| 100 (default) | 63 a 64 eventos/s | unos 39 eventos/s | 15,5 ms |
| 500 | 65 eventos/s | unos 62 eventos/s | 15,4 ms |

**Confirmación del broker** (500 mensajes con el mismo `KafkaTemplate` del relay, `acks=all` e idempotente):

| Forma | Total | Por mensaje |
|---|---|---|
| Uno por uno, esperando cada confirmación (lo que hace el relay) | 7787 ms | 15,57 ms |
| Todos de una y una sola espera al final | 15 ms | 0,03 ms |

**Resultado.**
- **3 hilos triplican el consumo.** Con 3 particiones, los cierres pasan de 30 a unos 90 por segundo, sin errores y con un crédito por cierre. Es el efecto esperado del PR #358.
- **El relay es el cuello de botella.** Cada cierre deja 2 eventos en el outbox: con 3 hilos se generan unos 180 eventos por segundo y el relay publica entre 39 (lote de 100, con la espera) y 65 (sin espera). Con carga sostenida, el atraso del outbox crece en más de 100 eventos por segundo y supera los 5 minutos del `DELAYED` del health. Mercado y Motor reciben sus respuestas cada vez más tarde, aunque Accounting ya las haya procesado.
- **Casi todo el costo del relay es la espera de la confirmación de cada evento.** Los 15,5 ms por evento del relay coinciden con los 15,57 ms de esperar cada confirmación del broker; leer la página y marcar `published_at` es lo que queda, menos de 1 ms. Mandar el lote entero y esperar las confirmaciones juntas tarda 0,03 ms por mensaje.
- **Por qué 15 ms en un broker local** (deducción, no medido): desde `kafka-clients` 4.0 el productor espera `linger.ms` = 5 ms antes de mandar un lote, y en Windows esa espera se redondea al tick del reloj del sistema, de unos 15,6 ms. En Linux sería de unos 5 ms más la ida y vuelta al broker, así que el relay andaría más rápido, pero igual de a un evento por espera.
- **Subir el lote no alcanza:** con 500 solo se ahorra la espera de 1 s entre corridas (de 39 a 62 eventos por segundo); el costo por evento no cambia.

**Qué se hace con esto.** Nada en ese cambio: quedó medido. Ya está hecho, con su antes y después, en la sección siguiente ("Relay del outbox por tandas"). El arreglo que surgía era que el relay mande todas las filas de la página y espere las confirmaciones juntas, conservando lo que garantiza hoy: `published_at` se marca recién cuando el broker confirmó, y una fila de una clave no sale antes que una anterior de la misma clave (el productor idempotente mantiene el orden dentro de cada partición). Se mide de nuevo con este benchmark antes y después.

**Límites de la medición.**
- Broker local de un solo nodo, sin red de por medio: en la plataforma la confirmación tarda más y el relay rinde menos.
- Sin Tomcat ni HTTP: solo el camino de Kafka.
- Los cierres no tienen vida en juego ni ítems; un cierre con hold e ítems escribe más y tarda más (ver "Reserva de desafío" para el costo por ítem).
- Los 3 hilos se configuraron con `setConcurrency` sobre el contenedor del listener, no con la propiedad del PR #358: es el mismo efecto.

### Relay del outbox por tandas (Sprint 3, 2026-10-21)

**Qué cambió.** El relay mandaba una fila, esperaba la confirmación del broker y recién después mandaba la siguiente. Ahora manda por tandas: cada tanda lleva la primera fila pendiente de cada clave de la página, sale entera y espera las confirmaciones juntas. La fila siguiente de una clave va en la tanda siguiente, con la anterior ya confirmada, así que el orden por clave y lo que pasa ante cada falla son los mismos que antes. `published_at` se sigue marcando recién con la confirmación, ahora en una transacción por tanda.

**Cómo se midió.** Con `MessagingThroughputBenchmark` (PR #359): unas 1000 filas pendientes por medición (`BALANCE_CREDITED` y `LIQUIDATION_APPLIED` de 1000 cierres sobre 200 cuentas, unas 5 filas por clave), Kafka 4.1 de Testcontainers con 3 particiones, Windows 11, 16 CPUs. El "antes" y el "después" se corrieron en la misma sesión, uno detrás del otro. La máquina estaba más cargada que en la medición de "Mensajería bajo carga", y por eso el "antes" de acá rinde menos que el de esa sección.

| Lote (`relay-batch-size`) | Antes: sin espera entre corridas | Después: sin espera entre corridas | Antes: con la espera de 1 s | Después: con la espera de 1 s |
|---|---|---|---|---|
| 100 (default) | 38 a 64 eventos/s | 674 a 1465 eventos/s | 27 a 39 eventos/s | 87 a 94 eventos/s |
| 500 | 52 a 65 eventos/s | 2491 a 3787 eventos/s | 51 a 62 eventos/s | 423 a 446 eventos/s |

**Resultado.**
- **El costo por evento bajó de unos 15 ms a menos de 1,5 ms** (0,3 a 0,4 ms con lotes de 500): la espera de la confirmación del broker ya no se paga una vez por fila sino una vez por tanda.
- **Con la configuración actual (lote de 100 y 1 s entre corridas) el límite pasa a ser la espera entre corridas:** una corrida tarda 70 a 150 ms y después espera 1 s, así que el relay publica unos 90 eventos por segundo, contra unos 39 antes. Con 3 hilos en el listener común se generan unos 180 eventos por segundo, así que con esa configuración el atraso todavía crece bajo carga sostenida, más despacio.
- **Con lotes de 500 el relay publica más de 400 eventos por segundo con la espera de 1 s**, por encima de lo que generan los cierres. Subir `accounting.messaging.relay-batch-size` (o bajar `relay-fixed-delay`) es un cambio de configuración aparte: no se hace en este cambio.

**Lo que cambia en los casos de falla.**
- **Duplicados:** si falla el marcado de `published_at`, sale de nuevo la tanda entera (hasta `relay-batch-size` filas) y no una sola fila. Sigue siendo at-least-once con los mismos `eventId`: Accounting descarta el repetido con `registerIfAbsent`, y deduplicar por `eventId` es lo que pide `contratos-kafka` a todo consumidor; que Mercado y Motor lo hagan en su código no se verificó acá.
- **Peor caso de una corrida con el broker caído:** cada `send` puede bloquear hasta `publish-timeout-seconds` (10 s, el `max.block.ms` del productor) esperando la metadata, y la espera de la tanda suma otro plazo igual: unos 20 s con el lock del relay tomado, contra 10 s por fila de antes. En los dos casos, la primera falla del transporte corta la corrida.

**Límites.** Los mismos de "Mensajería bajo carga": broker local de un nodo y sin red, así que en la plataforma cada confirmación tarda más; pero ahora esa espera se paga por tanda y no por fila. Con pocas claves y muchas filas por clave las tandas son chicas y el beneficio es menor; el peor caso, una sola clave, rinde igual que antes.

### Holds de monedas (Sprint 3, HU135, 2026-10-21)

**Qué se midió.** Los comandos de holds que manda Mercado (crear, aumentar, confirmar y liberar), el cobro en lote de una meta colectiva y el job de vencimiento. No cambió ningún código: se midió para saber cuánto aguanta cada camino y si alguna consulta necesita un índice.

**Cómo se midió.**
- **Herramienta:** `CoinHoldBenchmark`, contra el MySQL 8.0 de Testcontainers. Los comandos entran por los mismos métodos que llaman los listeners de Kafka (`HoldEventListener.onCommand` y `CollectiveChargeProcessor.process`), así que la transacción, los locks, la idempotencia, el outbox y el ledger son reales. Queda afuera el broker y, en el cobro en lote, la lectura del sobre (`CollectiveChargeListener` y su parser): el comando llega al procesador ya armado. El job de vencimiento recorre toda la tabla, así que su medición puede incluir holds vencidos que dejó otra clase de test.
- **Máquina:** Windows 11, 12 CPUs, Java 21. El pool de Hikari del contexto de test es de **10** conexiones. `innodb_lock_wait_timeout` vale 5.
- **Datos:** cada corrida usa cuentas nuevas con saldo de sobra (o justo, donde se indica) y holds de 10 monedas.
- **Corridas:** mediana de 7 después de 3 de calentamiento; el cobro en lote, mediana de 3 después de 1. En los escenarios concurrentes, el tiempo total es la mediana y los conteos son la suma de las 7 corridas medidas.
- **Para repetirla:** `./mvnw test -Dtest=CoinHoldBenchmark -Djacoco.skip=true`. No corre en el `verify`, y deja el resultado en `target/benchmark/coin-holds.txt`. Para solo los `EXPLAIN` con más datos: `-Dtest=CoinHoldBenchmark#explainTheQueriesThatDoNotFilterByAccount -Dbenchmark.noiseAccounts=300`.

**Un comando solo** (mediana, sin Kafka):

| Comando | Tiempo |
|---|---|
| `HOLD_CREATE_REQUESTED` (`DIRECT_PURCHASE`) | 20,4 ms |
| `HOLD_INCREASE_REQUESTED` (`AUCTION_BID`) | 20,5 ms |
| `HOLD_CONFIRM_REQUESTED` (`DIRECT_PURCHASE`, con su asiento) | 23,6 ms |
| `HOLD_RELEASE_REQUESTED` (`DIRECT_PURCHASE`) | 20,0 ms |

**Varios holds a la vez sobre la misma cuenta** (hilos que arrancan juntos, cada uno con su orden; "saldo justo" alcanza para la mitad de los hilos). Conteos creados / `INSUFFICIENT_BALANCE` / errores técnicos, sumados en las 7 corridas:

| Hilos | Total con saldo de sobra | Conteos | Total con saldo justo | Conteos |
|---|---|---|---|---|
| 4 | 56 ms | 28 / 0 / 0 | 54 ms | 14 / 14 / 0 |
| 8 | 121 ms | 56 / 0 / 0 | 94 ms | 28 / 28 / 0 |
| 16 | 228 ms | 112 / 0 / 0 | 178 ms | 56 / 56 / 0 |
| 32 | 413 ms | 224 / 0 / 0 | 317 ms | 112 / 112 / 0 |

**Varias cuentas distintas a la vez** (un hold por cuenta):

| Hilos | Total | Creados (7 corridas) | Errores |
|---|---|---|---|
| 4 | 37 ms | 28 | 0 |
| 8 | 54 ms | 56 | 0 |
| 16 | 83 ms | 112 | 0 |
| 32 | 142 ms | 224 | 0 |

**Cobro en lote de una meta colectiva** (`COLLECTIVE_PURCHASE_CONFIRM_REQUESTED`, un aporte por cuenta, todo en una transacción) y el mismo lote pedido otra vez con otro `event_id` (el reenvío de HU134, que no cobra nada):

| Aportes | Cobro | Reenvío del lote ya cobrado |
|---|---|---|
| 10 | 268 ms | 62 ms |
| 50 | 1045 ms | 141 ms |
| 100 | 1599 ms | 173 ms |
| 200 (el tope, `app.holds.collective.max-batch-size`) | 2941 ms | 261 ms |

**Job de vencimiento** (holds `PENDING` ya vencidos, repartidos en 50 cuentas; el job corrido una vez tras otra hasta que no encuentra nada, sin la espera de 45 s entre corridas):

| Holds vencidos | Corridas | Total | Por hold |
|---|---|---|---|
| 100 | 2 | 1,8 s | 18,3 ms |
| 500 | 6 | 7,9 s | 15,7 ms |
| 1000 | 11 | 16,2 s | 16,2 ms |

**Las consultas del camino de los holds** (`EXPLAIN ANALYZE` con estadísticas al día, corrido con `-Dbenchmark.noiseAccounts=300`: 300 cuentas de relleno con 20 holds cada una, unas 6000 filas en `coin_holds` en los tres estados; sin la propiedad son 50 cuentas). Las tres primeras no filtran por cuenta; las dos últimas sí:

| Consulta | Índice | Tiempo |
|---|---|---|
| Holds `PENDING` de una orden (extensión del vencimiento; el cobro en lote carga cada hold por id) | `idx_coin_holds_order` | menos de 0,1 ms |
| Holds `COMMITTED` de una orden (reenvío de HU134) | `idx_coin_holds_order` | menos de 0,1 ms |
| Holds `PENDING` vencidos (job, `LIMIT 100`) | `idx_coin_holds_status_expires`, índice cubriente | 0,1 ms |
| Holds `PENDING` de una cuenta (baja, consulta del alumno) | `uq_coin_holds_account_order` | menos de 0,1 ms |
| Hold de una cuenta y una orden (alta) | `uq_coin_holds_account_order`, `const` | menos de 0,1 ms |

**Resultado.**
- **No hay nada que ganar en las consultas.** Todas usan un índice y tardan menos de 0,2 ms, contra unos 20 ms de un comando entero. No hace falta un índice nuevo.
- **Un comando cuesta unos 20 ms**, y el confirm 3 ms más por el asiento en el ledger. Como en la reserva de desafío, el tiempo está en lo que se escribe (lock, update, auditoría, outbox), no en lo que se lee. Es una deducción y no se midió directamente.
- **Misma cuenta:** los comandos hacen fila por el lock y el total crece casi lineal, unos 13 ms por comando (413 ms con 32). Nunca se acercó a los 5 s del lock: ningún error técnico. Con saldo justo se crearon exactamente los holds que el saldo permitía y el resto fue `INSUFFICIENT_BALANCE`.
- **Cuentas distintas:** 32 holds tardan 142 ms contra 413 ms en una sola cuenta. El paralelismo lo limita el pool de 10 conexiones.
- **El cobro en lote es lo más pesado:** unos 15 ms por aporte, casi 3 s con el tope de 200. Durante ese tiempo el lote retiene el lock de todas las cuentas que ya cobró, así que un comando sobre una de ellas espera hasta que termina. Con 200 aportes son 3 s de los 5 s del lock, en una máquina sin carga. El reenvío de HU134 es una lectura sin locks: con 200 aportes tarda menos de un décimo del cobro (261 contra 2941 ms); con menos aportes la proporción es mayor (62 contra 268 ms con 10).
- **Job de vencimiento:** unos 16 ms por hold, 1,6 s por corrida de 100. Con la espera de 45 s entre corridas, el job libera hasta 100 holds cada 45 s, unos 130 por minuto; 1000 holds vencidos de golpe tardarían unos 8 minutos en liberarse.

**Límites de la medición.**
- Sin Kafka: no se mide el broker, el relay del outbox ni los reintentos del consumer.
- No se midió un lote de 200 mientras llegan comandos sueltos sobre sus cuentas. Lo que se sabe es cuánto tiempo retiene los locks.
- El job se corrió sin la espera entre corridas; los 130 por minuto salen de multiplicar, no de medirlo.
- Máquina de desarrollo sin otra carga. En una máquina más lenta, un lote de 200 podría acercarse a los 5 s del lock.

**Qué se hace con esto.** No se cambia nada. Para mirar si crece el uso: si un lote de 200 empieza a hacer esperar más de 5 s a los comandos sueltos (se verían como fallos técnicos de esos comandos y reintentos del consumer), la salida es bajar `app.holds.collective.max-batch-size` y que Mercado parta la meta, no tocar el lock. Y si Mercado empieza a vencer holds a ritmo de cientos por minuto, se puede bajar `app.holds.expiration-delay`.

**Tests del build.** `CoinHoldConcurrencyMySqlIntegrationTest` cubre ocho casos sin aserciones de tiempo, y en todos controla que no haya errores técnicos y que `reserved_balance` sea igual a la suma de los holds `PENDING`:
- 24 holds a la vez en una cuenta con saldo para 12: se crean exactamente 12 y el resto es `INSUFFICIENT_BALANCE`;
- confirmar y liberar el mismo hold a la vez, 8 pares: cada hold termina en un solo estado, el perdedor recibe `INVALID_HOLD_STATE` y hay un asiento solo por cada hold confirmado;
- liberar 8 holds vencidos mientras corre el job de vencimiento: cada hold se libera una sola vez, con un solo evento que coincide con quien lo liberó, la liberación que perdió contra el job recibe `INVALID_HOLD_STATE`, y nunca se escribe en el ledger. Como el job recorre toda la tabla, se controla hold por hold de esta cuenta y no con los totales de la corrida;
- la misma confirmación (mismo `event_id`) entregada 4 veces a la vez: un solo débito, una sola fila de idempotencia con la respuesta guardada y una sola fila de respuesta de cualquier tipo (sin idempotencia aparecerían, junto a la confirmación, rechazos `INVALID_HOLD_STATE`: el servicio se volvería a ejecutar);
- aumentar y confirmar una oferta a la vez, 5 veces: el débito es siempre el monto que tenía el hold al confirmarse;
- 4 lotes de la misma meta de 10 aportes a la vez: cada aporte se cobra una sola vez y los cuatro lotes responden `COLLECTIVE_PURCHASE_CONFIRMED`;
- un lote y la liberación de uno de sus aportes a la vez, 5 veces: o paga todo el lote (todos los aportes `COMMITTED`) y la liberación recibe `INVALID_HOLD_STATE`, o no paga nadie (los demás aportes siguen `PENDING`) y el lote recibe `HOLD_SET_MISMATCH`. En las corridas hechas ganó siempre la liberación, así que la rama en la que gana el lote la cubre el caso siguiente;
- el mismo cruce, pero con el lote ganando a propósito: la prueba bloquea la segunda cuenta del orden en que cobra el lote, así que el lote cobra la primera (el aporte que se va a liberar), se queda con su lock y espera; recién ahí llega la liberación, que espera al lote. Al soltar el bloqueo, el lote cobra a los seis y la liberación recibe `INVALID_HOLD_STATE`. Las esperas se detectan en `performance_schema.data_lock_waits`, sin pausas fijas.

### Relay al confirmar la transacción (tpi-market#358, 2026-11-05)

**Qué cambió.** Una compra directa de Mercado encadena tres respuestas de Accounting (`HOLD_CREATED`, `ITEM_CREDITED` y `HOLD_CONFIRMED`), y cada una esperaba la corrida siguiente del relay: hasta 250 ms (`relay-fixed-delay`), unos 125 ms en promedio. Ahora `OutboxEventWriter` le pide a `OutboxRelayTrigger` que despierte al relay apenas confirma la transacción que escribió la fila. El relay corre en un hilo propio (`outbox-relay-on-commit`), nunca en el que hizo el commit, y si llega un aviso durante una corrida, la corrida vuelve a empezar al terminar. El polling (hoy cada 150 ms, `relay-fixed-delay`) queda de respaldo. Cada llamado del relay hace como mucho 3 pasadas (`OutboxRelay.MAX_PASSES_PER_CALL`): con commits seguidos, el hilo que tiene el relay vuelve igual y el pedido pendiente lo toma el commit siguiente o el polling, a lo sumo 150 ms después. Cada corrida del disparador tiene su propia traza (`tracing.md`). Se apaga con `accounting.messaging.relay-on-commit-enabled=false`.

**Cómo se midió.** `OutboxRelayOnCommitMySqlIntegrationTest`, contra el MySQL 8.0 de Testcontainers y con el scheduler apagado, así que solo publica el aviso del commit: el test completo, de la transacción a la fila marcada como publicada, tardó **59 ms**. Queda afuera el broker real: en la plataforma se suma la confirmación de Kafka, igual que antes.

**Cómo verificarlo en la plataforma.** No hay métrica nueva: `accounting_messaging_outbox_publish_lag_seconds` ya mide la espera de cada fila desde que se escribe hasta que se publica. Antes del cambio su p50 ronda la mitad de `relay-fixed-delay` (unos 125 ms); después tiene que quedar en el orden de la confirmación del broker. Si no baja, revisar que el flag esté prendido y que `accounting.messaging.scheduling-enabled` no esté en `false`: sin scheduler el disparador no existe.
