# Pruebas de resiliencia y casos borde — Accounting

## Alcance y criterio de salida

Este plan complementa [los casos por flujo](00-README.md). Se concentra en que una falla
termine en un resultado observable dentro de un plazo, no retenga conexiones o locks y no
impida procesar trabajo independiente. Un test que solo verifica el código HTTP o una
excepción no demuestra que el servicio siguió atendiendo.

En cada prueba medir tiempo hasta la respuesta, estado de `student_accounts`, ledgers,
holds, `processed_events` y `outbox_events`, cantidad de respuestas/eventos y capacidad de
atender una segunda cuenta. Usar MySQL y Kafka de Testcontainers donde intervengan locks,
transacciones, offsets o DLT; H2 y mocks no prueban esas garantías. Poner un límite de
tiempo al test para que una solicitud trabada falle de forma explícita.

La suite actual ya cubre muchos casos: `MysqlTimeoutsIntegrationTest` verifica la espera
de lock de 5 s; `ExhaustedPoolHealthMySqlIntegrationTest` cubre pool agotado;
`OutboxRelayTest` y `OutboxRelayFailurePathsTest` cubren fallas del relay;
`KafkaDeadLetterTest` y `InboundWireKafkaMySqlIntegrationTest` cubren DLT y mensajes
malformados. Los casos siguientes amplían esos tests, sin duplicarlos.

## Casos prioritarios

| ID | Prioridad | Nivel | Estímulo y condición de borde | Resultado observable |
|---|---|---|---|---|
| RES-01 | P0 | INT-K | Fallar la escritura del outbox después de crear un hold (`HLD-14`) | Rollback de hold y reserva, sin `processed_events`; tras reintento, una sola aplicación y respuesta; otro alumno progresa durante la falla. |
| RES-02 | P0 | INT-K | El handler falla y el tópico DLT o su broker no acepta la publicación; después se recupera | No se confirma el offset antes de persistir en DLT; el registro no se pierde ni se aplica dos veces; al recuperar el DLT el consumidor vuelve a avanzar. Medir cuánto tiempo permanece detenida esa partición. |
| RES-03 | P0 | INT-K | Ack de publicación perdido después de que Kafka recibió el evento; reiniciar el relay | La fila pendiente se reenvía con el mismo `event_id`; el consumidor aplica una vez; la fila llega a `published_at`; no hay crecimiento permanente del backlog. |
| RES-04 | P0 | INT-K | Mensaje lento o dependencia Cursos sin respuesta con `max.poll.records=10`, seguido por mensajes válidos | Cada llamada termina por timeout; no hay rebalance continuo ni un registro que bloquee indefinidamente la partición; tras recuperar Cursos los registros siguientes avanzan. Probar también otras particiones/cuentas. |
| RES-05 | P0 | E2E-SVC | 50 solicitudes simultáneas, las 30 conexiones ocupadas, y una cuenta con lock retenido | Los excedentes reciben respuesta o rechazo dentro de un plazo medido; 503 con `Retry-After` cuando corresponde; ninguna escritura parcial; al liberar recursos el endpoint vuelve a responder y el pool retorna a su nivel previo. |
| RES-06 | P1 | INT-K | Apagar el proceso durante una tanda del relay y durante un handler Kafka, con evento ya enviado pero aún no confirmado | El apagado concluye dentro del presupuesto de la plataforma; al reiniciar, outbox y offsets se recuperan sin pérdida, doble asiento ni lock de relay retenido. Inyectar SIGTERM en un proceso real, no solo cerrar el contexto de test. |
| RES-07 | P1 | INT | Backlog de outbox con una clave que falla permanentemente y cientos de claves sanas | La clave rota queda pendiente y visible en métricas; las sanas se publican en sucesivas corridas con latencia acotada; no hay inanición por paginación ni crecimiento de memoria sin límite. |
| RES-08 | P1 | Carga | Miles de cuentas mientras corre conciliación (`JOB-02`), altas, reservas y consultas | Los jobs terminan o ceden recursos; latencia p95/p99 y conexiones activas quedan dentro de umbrales acordados; no aparecen diferencias de saldo, vidas o reservas. |
| RES-09 | P1 | INT | Cobro colectivo de 200 y 201 aportes (`HLD-43`), más entradas inválidas en el mismo lote | 200 termina dentro del plazo; 201 devuelve `BATCH_TOO_LARGE` sin tomar locks ni modificar balances; los aportes válidos no quedan a medio cobrar. |
| RES-10 | P1 | E2E-SVC | Dependencia externa devuelve 429/500, corta conexión o responde justo antes/después del timeout | La solicitud termina con error estable y sin filtrar datos internos; no se guarda resultado parcial; una petición posterior se recupera. Incluir acceso autorizado de `SEC-05` en la misma capa HTTP. |

## Orden de implementación

1. **Transacción y entrega:** RES-01, RES-02 y RES-03. Son los riesgos de pérdida o doble movimiento.
2. **Solicitudes que quedan esperando:** RES-04 y RES-05. Exigir plazos máximos y una petición sana de control.
3. **Recuperación y capacidad:** RES-06 a RES-10. Ejecutar RES-08 fuera de la suite unitaria, con datos y métricas reproducibles.

## Oráculos y límites

- Para cada escritura, aplicar los invariantes de [00-README](00-README.md): saldo igual a
  ledger, reservas iguales a holds pendientes, no negativos, y outbox en la misma
  transacción. Contar por `event_id` y por clave de negocio; un evento duplicado con
  distinto ID también puede provocar doble operación.
- Medir tiempo con reloj monotónico y un margen explícito. Los valores configurados son
  3 s para obtener conexión, 5 s de espera de lock, 2 s/5 s de conexión/lectura al Gateway,
  10 s por confirmación del relay y 20 s para apagado ordenado. El presupuesto de una
  operación completa debe definirse por flujo; sumar timeouts individuales no reemplaza
  una prueba de extremo a extremo.
- Para Kafka, verificar offset, DLT, outbox, `processed_events` y mensaje de salida real.
  Un test con mocks no detecta una publicación al DLT que nunca recibe ack.
- En carga, guardar volumen, concurrencia, duración, p50/p95/p99, tasa de 5xx, uso del
  pool y lag de Kafka/outbox. Sin esos datos no se puede afirmar que la prueba detecta
  solicitudes trabadas.

## Riesgos observados al leer la implementación

- `DefaultErrorHandler` publica al DLT mediante `DeadLetterPublishingRecoverer`. La suite
  cubre el camino exitoso al DLT; RES-02 debe demostrar el comportamiento cuando esa
  publicación falla. El impacto sobre la partición es una hipótesis a verificar.
- `OutboxRelay` espera confirmaciones con plazo compartido, toma un lock de MySQL durante
  la corrida y puede hacer varias tandas. El timeout de una tanda es 10 s por defecto y
  el apagado ordenado permite 20 s: RES-06 debe medir el caso de varias tandas, sin
  asumir que una corrida completa cabe en 20 s.
- `application.properties` dimensiona Tomcat en 50 hilos, Hikari en 30 conexiones (una suma: 18 para Kafka, relay, jobs y archivado, el resto para HTTP; #528 y #589) y la
  cola de aceptación en 50. Son valores iniciales; RES-05 y RES-08 deben encontrar el
  punto real de saturación y comprobar recuperación posterior.

Una suite verde reduce estos riesgos, pero no puede garantizar ausencia de caídas ante
cualquier combinación de fallas. El criterio práctico es que cada falla inyectada tenga
un resultado acotado, observable y recuperable, con invariantes de datos intactos.

## Medición local de JOB-02 (2026-11-03)

`LivesReconciliationBenchmark` con MySQL 8 de Testcontainers y 2000 cuentas: siembra
35,1 s; vidas 801, 580 y 686 ms, con las 20 discrepancias inyectadas y ninguna lectura
inconclusa; diez compras concurrentes se solaparon con la primera corrida (p95 19 ms);
monedas 14.673 ms, sin discrepancias ni lecturas inconclusas. Es una referencia local,
no un objetivo de producción: repetir con el volumen y hardware de despliegue antes
de fijar un umbral operativo. Comando: `mvn test -Dtest=LivesReconciliationBenchmark
-Dbenchmark.accounts=2000 -Djacoco.skip=true`.

## RES-05, implementado (2026-11-23, #528)

`SaturationRecoveryMySqlIntegrationTest` (paquete `resilience`) corre en el `verify`, contra
el servidor HTTP real (`RANDOM_PORT`), MySQL 8 de Testcontainers y los valores de
producción: 30 conexiones con 3 s de espera, 50 hilos de Tomcat y cola de 50. El
`application.properties` de los tests reemplaza al de `src/main`, así que el test los fija
él mismo: sin eso corría con el pool por defecto de Hikari (10 conexiones, 30 s). El
endpoint es la reserva de desafío de Motor, que escribe y bloquea la cuenta. Antes de
medir hace una reserva real con el pool libre, para que el arranque en frío de la capa web
no cuente en el primer test.

| Escenario | Qué se comprueba | Resultado local |
|---|---|---|
| Las 30 conexiones tomadas por el test, 50 reservas a la vez | Las 50 responden 503 `SERVICE_BUSY` con `Retry-After: 2`; nada escrito (ni hold ni `reserved_lives`) | p50 4,3 s, p95 4,5 s, máx. 4,5 s |
| Una cuenta bloqueada desde una conexión fuera del pool, 50 reservas a la vez sobre ella | 30 toman conexión y esperan el lock: 503 `RESERVATION_IN_PROGRESS` con `Retry-After: 1`. Las otras 20 no consiguen conexión: 503 `SERVICE_BUSY`. Nada escrito | p50 5,7 s, p95 5,8 s, máx. 5,8 s |
| Después de cada uno | El pool vuelve a su nivel anterior y una reserva sobre la misma cuenta responde 201 | Dentro de los 10 s del test |

- **Plazo del test:** 15 s por respuesta, que es la espera del pool (3 s) más la del lock
  (5 s, `innodb_lock_wait_timeout`) con margen para una máquina cargada.
- **Cómo leer los tiempos:** del lado del servidor el pool rechaza a los 3,0 s y el lock
  a los 5 s, como está configurado. El resto es lo que tarda abrir 50 conexiones HTTP a la
  vez en la misma máquina. Cada corrida deja los tiempos en `target/benchmark/res-05.txt`.
- **Lo que muestra el segundo escenario:** una cuenta bloqueada con muchos pedidos encima
  ocupa el pool entero mientras dura el lock, y por esos 5 s cualquier otro pedido del
  servicio responde 503. Se recupera solo al vencer el lock; no queda nada a medias.
- **Observado, sin cambiar:** con el pool agotado, la reserva responde el cuerpo común
  (`ErrorApi`, `error: SERVICE_BUSY`) y no el `{reason, code, message}` de su contrato con
  Motor, porque `ChallengeReservationExceptionHandler` no atiende esa excepción. Motor
  recibe un 503 sin `reason`. Viene de antes de este test.
- **Medido en:** una notebook con Windows 11 y Docker Desktop. Es una referencia, no un
  umbral de producción.
