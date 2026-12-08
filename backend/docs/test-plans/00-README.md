# Planes de prueba de integración y e2e — Accounting

Diseño de casos de prueba por flujo. **No es código**: cada archivo lista qué probar, en qué nivel,
con qué datos y qué verificar. Antes de escribir un test, mirar la columna "Cobertura existente":
muchos casos ya tienen un test y solo hay que sumar el que falta.

## Importancia y justificación del testeo

### Por qué este servicio necesita más pruebas que el promedio

Accounting contesta una sola pregunta: **cuánto tiene el alumno y por qué tiene exactamente eso**. Un
error no rompe una pantalla: deja un saldo o una cantidad de vidas mal, y eso afecta al ranking, a lo
que el alumno puede comprar y a si puede rendir un desafío. Las razones concretas:

| Riesgo | Por qué es grave acá | Qué lo mitiga en estos planes |
|---|---|---|
| **Dinero y vidas mal asentados** | Los ledgers son inmutables: un asiento equivocado no se borra, se compensa con otro, y la corrección la pide una persona (profesor vía Motor). Un bug no se arregla con un `UPDATE`: deja historia visible para siempre | Invariantes del ledger verificadas al final de cada caso de escritura; conciliaciones de monedas, vidas y cargas en los escenarios e2e |
| **Doble crédito o doble débito** | Kafka entrega "al menos una vez". Mercado y Motor reintentan. Sin idempotencia, un reenvío acredita dos veces | Casos de mismo `event_id`, otro `event_id` sobre el mismo intento u orden y concurrencia en cada flujo (03, 05, 06, 10) |
| **Concurrencia** | Reservas, compras, bajas y liquidaciones de la misma cuenta llegan a la vez por HTTP y Kafka. Ya hubo carreras reales (reserva contra equipar, baja contra creación de hold) que solo se vieron con MySQL real y dos transacciones | Casos de concurrencia en MySQL real, nunca en H2 ni con mocks del lock |
| **Contratos con otros equipos** | Accounting depende de Cursos, Mercado, Motor, Roadmap, Backoffice y Notifications. Cada uno lee nuestros eventos y nosotros los suyos. Un campo renombrado o un motivo de rechazo nuevo rompe a otro equipo sin que nuestro build falle | Casos por broker real que leen el mensaje publicado (formato, key, headers, motivos) y fijan el contrato del AsyncAPI |
| **Fuga de datos entre alumnos u organizaciones** | El servicio es multi-organización y el Gateway no autoriza: toda la autorización vive acá. Un filtro faltante expone saldos ajenos | Matriz de identidades por endpoint y aislamiento entre organizaciones (02, E2E-06) |
| **Pérdida silenciosa de eventos** | Un mensaje mal clasificado se ignora y confirma, o va al DLT sin avisar a nadie. Un flag apagado ya no descarta tipos enteros: un comando propio con su handler apagado va al DLT con `HANDLER_DISABLED` (MSG-06) y se reprocesa a mano | Matriz de entrada de la mensajería (10): qué se ignora, qué va al DLT, qué se reintenta y qué se rechaza con respuesta |
| **Dependencias caídas** | Sin respuesta de Cursos no se abre una cuenta ni se acredita una vida, a propósito (no hay default). Eso tiene que terminar en reintento y DLT, nunca en un valor inventado | Casos de Cursos, Backoffice y broker caídos en cada flujo y en E2E-07 |

### Por qué integración y e2e, y no solo unitarios

Las reglas que más importan **no viven en una clase**: viven en la combinación de base, transacción y
mensajería.

- **Atomicidad:** el asiento, el saldo y la fila del outbox tienen que confirmarse juntos o no
  confirmarse. Solo se prueba con una transacción real que falla a mitad de camino.
- **Locks y aislamiento:** `SELECT ... FOR UPDATE` y READ COMMITTED se comportan distinto en H2 y en
  MySQL 8. Las carreras que se encontraron en el proyecto no se reproducían con mocks.
- **Restricciones de la base como segunda defensa:** los únicos (`UNIQUE(account_id, order_id)`, un
  crédito por intento, una reversión por asiento) y los `CHECK` de ítems solo existen en la base real.
- **El cable:** snake_case, el sobre de 6 campos más `organization_id`, las keys, los headers y el
  envío al DLT solo se ven leyendo el mensaje de un broker real.
- **La autorización:** el filtro de identidad, `@PreAuthorize`, el contexto de organización y la
  consulta a Cursos actúan juntos en un pedido HTTP. Probar cada uno por separado no prueba la puerta.

Los unitarios siguen siendo útiles para la lógica pura (selección de ítems, lectura del payload). Estos
planes cubren lo que los unitarios no pueden ver.

### Por qué ahora

- **La CI ya no prueba los PR a `develop`** (cuota de Actions, desde el 2026-09-30): el único
  control antes de mergear es la corrida local de `./mvnw verify`. Una suite de integración completa es
  la red que reemplaza a la CI que falta.
- **Hay flujos con dinero en juego que nunca pasaron por un broker:** la reversión y la rectificación
  están marcadas `handler-only` en el AsyncAPI, y Motor ya las publica desde su `develop`.
- **Hay reglas provisorias a punto de cambiar** (escudo y boosts `CONSUME_ON_PASS_ONLY` en la
  rectificación, #430; boosts por tiempo, #431; `organization_id` obligatorio por P9, `authz.mode=on` por P1). Cuando cambien, los
  tests son lo que muestra exactamente qué comportamiento se movió.
- **Las correcciones son caras:** sin backfill y con ledgers inmutables, un dato mal escrito en un
  ambiente compartido se arregla con asientos compensatorios pedidos por una persona, no con un script.

### Qué se gana

1. Confianza para mergear sin la CI: cada PR que toca dinero, vidas o mensajería tiene casos P0 que lo cubren.
2. Contratos explícitos con los otros equipos, verificados en el cable y no solo en la documentación.
3. Documentación viva: los casos escritos como "dado/cuando/entonces" son la especificación de qué
   hace el servicio, más fácil de consultar que el modelo de 2600 líneas.
4. Regresiones detectadas antes de llegar a la mesh, donde reproducirlas cuesta coordinar a varios equipos.

## Archivos

| # | Flujo | Archivo |
|---|---|---|
| 01 | Ciclo de vida de la cuenta (alta, baja, reactivación, archivado) + PAR-12 desde Cursos | [01-ciclo-de-vida-cuentas.md](01-ciclo-de-vida-cuentas.md) |
| 02 | Identidad, autorización (capas 1 y 2), scopes y multi-organización | [02-seguridad-identidad-organizacion.md](02-seguridad-identidad-organizacion.md) |
| 03 | Holds de monedas con Mercado (compra directa, subasta, meta colectiva, TTL) | [03-holds-monedas-mercado.md](03-holds-monedas-mercado.md) |
| 04 | Reserva de desafío (`POST .../challenge-reservations`) | [04-reserva-desafio.md](04-reserva-desafio.md) |
| 05 | Liquidación y anulación de intentos (`CHALLENGE_COMPLETED` / `CHALLENGE_ABORTED`) | [05-liquidacion-desafios.md](05-liquidacion-desafios.md) |
| 06 | Reversión (`CHALLENGE_REVERSED`) y rectificación (`CHALLENGE_RESULT_RECTIFIED`) | [06-reversion-y-rectificacion.md](06-reversion-y-rectificacion.md) |
| 07 | Vidas: compra, disponibilidad, historial, conciliación | [07-vidas.md](07-vidas.md) |
| 08 | Inventario: acreditación, equipar, revocar, consultas y movimientos | [08-inventario.md](08-inventario.md) |
| 09 | Consultas de cuenta, historial de monedas, ranking y economía | [09-consultas-y-economia.md](09-consultas-y-economia.md) |
| 10 | Mensajería transversal: sobre, DLT, idempotencia, outbox, traza | [10-mensajeria-transversal.md](10-mensajeria-transversal.md) |
| 11 | Jobs, auditoría, retención, salud y métricas | [11-jobs-auditoria-observabilidad.md](11-jobs-auditoria-observabilidad.md) |
| 99 | Escenarios e2e de punta a punta (recorridos de negocio completos) | [99-escenarios-e2e.md](99-escenarios-e2e.md) |

## Niveles de prueba

| Nivel | Qué levanta | Cómo entra el estímulo | Qué se verifica | Base existente |
|---|---|---|---|---|
| **UNIT** | Una clase con sus colaboradores simulados (JUnit + Mockito), sin Spring | Llamada directa al método | El resultado, las excepciones y las llamadas a los colaboradores (`verify`) | Tests `*Test` de cada servicio |
| **API** | Solo la capa web: controller, filtros de seguridad y `@ControllerAdvice` (MockMvc), con el caso de uso simulado | HTTP con los headers del Gateway | Código, cuerpo `ErrorApi`, validación y permisos; nunca la base | `*ControllerTest`, `EndpointPermissionMatrixTest` |
| **INT** | Contexto Spring + MySQL 8 (Testcontainers) | Llamada directa al servicio / handler | Filas en la base (cuenta, ledgers, holds, ítems, outbox, `processed_events`, `audit_entries`) | `AbstractMySqlIntegrationTest`, `AbstractDomainMySqlIntegrationTest` |
| **INT-K** | INT + Kafka 4.1 (Testcontainers) | Mensaje publicado en el tópico real | Base + mensaje de salida leído del tópico + DLT. Las bases apagan el scheduler: el relay se llama a mano (`publishPending`) | `AbstractKafkaIntegrationTest`, `AbstractChallengeKafkaFlowMySqlIntegrationTest` (privada del paquete `challenges`) |
| **E2E-SVC** | INT-K + HTTP real (MockMvc o puerto aleatorio) con headers de Gateway; Cursos/Backoffice/Users stubbeados | HTTP con `X-Principal-Type`, `X-User-Id`, `X-User-Roles`, `X-Service-Scopes`, `X-Organization-Id` + mensajes Kafka | Respuesta HTTP (`ErrorApi` / `problem+json`) + base + eventos de salida | Combinar las dos bases anteriores; stubs con `MockRestServiceServer` (ya usado en `RestGatewayClientTest`) o los dobles de `support/` (`CohortLivesStub`) |
| **E2E-MESH** | Plataforma real (Gateway, Eureka, Users, Cursos, Mercado, Motor) | Por el Gateway con un JWT real | Lo que ve el cliente y lo que publica el bus | Runbooks de `docs/runbooks/` (manuales); resultados en `docs/runbooks/resultados/` |

Regla: un caso se escribe en el **nivel más bajo que lo prueba de verdad**. INT-K solo si lo que
importa es el cable (formato, key, header, DLT, reintentos, offset). E2E-SVC solo para recorridos
que cruzan HTTP y Kafka. E2E-MESH queda manual (runbook) salvo que se automatice la plataforma.

## Convenciones de los casos

- ID: `<flujo>-<nn>` (ej. `HLD-07`). Nivel entre corchetes.
- Formato: **Dado** (estado previo) / **Cuando** (estímulo) / **Entonces** (resultado observable).
- Prioridad: **P0** = dinero o vidas mal asentados, pérdida de eventos, fuga de datos entre
  alumnos u organizaciones. **P1** = contrato con otro equipo. **P2** = observabilidad, diagnóstico.
- Los códigos de error nombran el campo `error` de `ErrorApi`, salvo que digan `code`; la equivalencia está en `docs/api_doc/error-catalog.md`.
- Cada ✅ cita un test que existe en el repo. Varios dependen de la PR #409, que arregla los tests rotos por #405.
- ⏸ indefinido = la regla no está decidida: no se fija en un test.
- "Estado ✅" = ya cubierto (nombre del test); "🟡" = parcial; "❌" = falta.

## Invariantes que todo caso que escribe dinero o vidas debe verificar al final

Conviene un helper único. `StudentAccountFixtures` escribe saldo y vidas sin asiento, así que 1, 2 y 6 se miden
como diferencia desde una foto tomada antes del flujo, salvo en cuentas abiertas por una matrícula real:

1. `total_balance == SUM(coins_ledgers.amount)` de la cuenta.
2. `current_lives == SUM(lives_ledgers.quantity)` de la cuenta (respetando truncamientos).
3. `reserved_balance == SUM(coin_holds.amount WHERE status = PENDING)`; `reserved_lives` ídem con `life_holds`.
4. `reserved_balance <= total_balance`; `reserved_balance, current_lives, total_lives_lost, reserved_lives >= 0`.
5. Ningún asiento cambió después de insertarse: cada fila de `coins_ledgers` / `lives_ledgers` coincide con la copia que dejó su trigger `AFTER INSERT` en `*_audit`. Las espejo no guardan el tipo de operación y un `DELETE` no se ve acá: la regla completa la cuidan `LedgerImmutabilityArchTest` y, en la base, los triggers `BEFORE UPDATE` y `BEFORE DELETE` de `V20261117184244__ledgers_db_immutability.sql`.
6. Toda fila nueva del ledger tiene su fila en `outbox_events` (misma transacción).
7. Ítem: `reserved_challenge_id` no nulo ⇔ `RESERVED`; `consumed_challenge_id` no nulo ⇔ `CONSUMED`; `CONSUMED` ⇒ `remaining_uses = 0`.
8. Lo que se publica lleva la organización de la cuenta: `outbox_events.organization_id` (y `processed_events` si se mira). Ledgers, holds e ítems no tienen la columna: la heredan por `account_id`, y `audit_entries` puede tenerla `NULL` en una línea de sistema.

## Fixtures y datos

Reusar `support/`: `StudentAccountFixtures`, `CoinsCreditFixtures`, `LifeHoldFixtures`,
`InventoryItemFixtures`, `ChallengeReservationFixtures`, `TestOrganizations`,
`TestOrganizationExtension`, `CohortLivesStub`, `LogCapture`, `AuditLogCapture`. Los mensajes de
Motor guardados en `src/test/resources/challenges/motor/` son la referencia del cable real.
Agregar un fixture solo si ninguno de esos lo resuelve.

## Indefinidos

Sin test hasta que el equipo decida (marcados ⏸ indefinido): ACC-10, ACC-21, ACC-32, ACC-44 y HLD-47. También el lote parcial
de una meta (HLD-42), el ranking de un servicio sin `organization_id` y cómo se responde un mensaje de otra
organización (decisión P8, a medio implementar).

## Lo que falta

| Prioridad | Falta | Archivo |
|---|---|---|
| — | `items-movements` y `ACQUIRED`/`REVOKED`, hasta la PR #402 | 08 |
| — | Nivel E2E-MESH: manual, por runbook | 99 |
