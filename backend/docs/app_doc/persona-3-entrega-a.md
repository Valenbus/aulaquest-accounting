# Persona 3 — Entrega A: contratos de integración de vidas

## Propósito y alcance

Este documento concreta los contratos de la Entrega A del plan detallado de Persona 3. Su objetivo es permitir que Personas 1, 6, 7 y 8 integren sus flujos sin esperar a que esté terminado todo el módulo de vidas.

La responsabilidad contable de Persona 3 comprende inicializar las vidas, aplicar créditos y registrar los débitos ya confirmados por el módulo de reservas. Persona 3 no es dueña del ciclo de vida ni de la resolución de los desafíos.

**Aclaración vigente del reparto:** el desafío de recuperación de vidas pertenece a Persona 7. Persona 7 recibe y procesa la resolución de Motor, controla su idempotencia y coordina el flujo. Persona 3 aporta la operación interna que aplica el crédito y registra el movimiento. Por lo tanto, Persona 3 no crea un consumidor Kafka propio para ese desafío ni registra su idempotencia por separado.

**Contrato de evento de Motor pendiente:** esta Entrega A asumía `RECOVERY_CHALLENGE_APPROVED`; la PR #17 de Persona 6 arma `resolveLifeHold` sobre `ATTEMPT_CORRECTED`, siguiendo la PR #13. Como #13 y #17 siguen abiertas y la review de #17 señala el desacuerdo, Persona 7 y Motor deben decidir si es un evento unificado o si se mantienen eventos separados. No se conectan los dos documentos como contratos compatibles hasta que se acuerde y alinee el flujo.

La Entrega A publica contratos y responsabilidades. No implementa todavía la persistencia del ledger, sus migraciones, los listeners ni la infraestructura común de Kafka/outbox.

## Principios de integración

- Las operaciones entre módulos de Accounting son llamadas internas; no se reemplazan por HTTP.
- El alcance de una cuenta es el de su alumno y cohorte. La PR #18 de Persona 1 propone `AccountKey(studentId, courseCohortId)`; ambos identificadores son strings externos opacos. Se conserva `courseCohortId` en el contrato interno y no se convierte silenciosamente desde `courseId`.
- Toda escritura de vidas participa de la transacción del caso de uso que la coordina. El alta participa de la transacción de Persona 1; las liquidaciones y la recuperación coordinada participan de la transacción de Persona 7.
- Una escritura requiere que la cuenta esté protegida por el bloqueo pesimista acordado. El orden de bloqueos para liquidar una pérdida es **cuenta primero y `life_hold` después**.
- Persona 3 actualiza la cuenta mediante el handle transaccional provisto por Persona 1, respetando su bloqueo. No modifica la entidad JPA de cuentas ni ejecuta SQL directo sobre tablas de otro módulo.
- La idempotencia se registra una sola vez en la frontera de entrada del flujo. Los escritores internos de Persona 3 no registran de nuevo el evento.
- El asiento y su evento contable se registran atómicamente mediante el mecanismo común de outbox de Persona 8. Persona 3 no publica directamente al broker.

## Contrato: `initializeLivesForNewAccount`

### Dueño de la invocación

Persona 1 procesa `STUDENT_ENROLLED` y, únicamente cuando crea una cuenta por primera vez, invoca la inicialización de Persona 3 dentro de la transacción de alta. Persona 3 no consume ese evento y no ofrece un endpoint HTTP para inicializar vidas.

Una rematriculación, reactivación o cuenta existente no constituye una inicialización nueva y no genera otro `INITIAL_CREDIT`.

### Precondiciones y datos requeridos

- La cuenta acaba de ser creada y la transacción del alta sigue activa.
- La cuenta está protegida por la operación de escritura/bloqueo de Persona 1.
- Los contadores de la cuenta recién creada parten de cero, incluido `currentLives`.
- No existe una inicialización previa para la cuenta.
- Hay una instantánea coherente de PAR-12 con `version`, `initialLives` y `maxLives`. Persona 1 es dueña de consumir y almacenar PAR-12; Persona 3 usa el proveedor o la instantánea expuesta por Persona 1.
- La rama de la PR #18 propone `enrollmentId` como `sourceReferenceId` del asiento inicial. Se usa esa referencia salvo que el contrato real de Cursos o la revisión de Persona 1 la cambie; no se inventa un `challengeId`.

### Efecto y resultado esperado

1. Persona 3 valida cuenta, referencia, instantánea de parámetros y que la operación corresponda a la primera creación.
2. Valida `initialLives` contra la instantánea de PAR-12, sin valores por defecto ni cantidades hardcodeadas. Si PAR-12 permite cero vidas iniciales, se registra el asiento correspondiente con cantidad cero.
3. Sobre el handle transaccional de cuenta provisto por Persona 1, Persona 3 fija `currentLives` una sola vez desde cero hasta `initialLives`. Persona 3 es quien aplica ese valor inicial; Persona 1 no debe volver a acreditarlo.
4. Registra `INITIAL_CREDIT`, con `quantity` igual al cambio efectivamente aplicado, `livesAfter` igual al valor resultante y `sourceReferenceId` igual a la referencia de matrícula acordada.
5. El mismo registro contable genera `LIFE_CREDITED` mediante el outbox común.

La inicialización no modifica `reservedLives` ni `totalLivesLost`, no abre ni reactiva la cuenta y no acredita monedas. Si falla la actualización, el asiento o el outbox, debe revertirse también el alta coordinada por Persona 1.

Persona 1 es dueña de la idempotencia de `STUDENT_ENROLLED`. La llamada interna a Persona 3 no agrega otra fila de idempotencia. La validación y la protección de persistencia contra una inicialización duplicada se completarán junto con el ledger.

La interfaz propuesta en la PR #18 para esta integración es `InitialLivesPort.initialize(StudentAccount newAccount, LifeParameters parameters, String enrollmentReference)`. Persona 3 implementa ese puerto o el adaptador acordado; no agrega un endpoint HTTP ni otra frontera de inicialización.

En esa propuesta, `AccountAccessService.create(AccountKey key, String enrollmentId, String createdUser)` inserta una cuenta con contadores en cero y devuelve un handle `StudentAccount` bloqueado dentro de la transacción del llamador. El flujo de alta obtiene primero `LifeParametersProvider.current()`, crea la cuenta, invoca `InitialLivesPort.initialize(...)` y luego llama a `saveLocked(...)`, todo dentro de la misma transacción. `create`, `initialize` y `saveLocked` participan de esa transacción: no se usa `REQUIRES_NEW` ni HTTP. Un fallo del crédito inicial revierte también la creación.

La implementación actual de Persona 1 pasa `event.producer()` como `createdUser`. Esto no resuelve la decisión de auditoría: `CLAUDE.md` deja pendiente qué UUID fijo representa al sistema cuando un registro nace de un consumer. Confirmar ese valor antes de considerar cerrado el contrato de creación.

`StudentAccount` es un handle transaccional, no una entidad JPA ni un snapshot separado. Persona 3 modifica `currentLives` con `setCurrentLives` mientras el handle está protegido por el bloqueo pesimista del llamador; no persiste un handle desconectado ni lo guarda después del commit.

**Estado de la dependencia:** al momento de esta revisión, la PR #18 sigue abierta y su review pide cambios en persistencia, migraciones y autorización. La review no cuestiona específicamente `InitialLivesPort`, pero estos nombres y firmas se consideran el contrato propuesto de Persona 1 hasta que la PR corregida se apruebe y se integre. Si la interfaz cambia antes de eso, se alinea este documento con la versión aceptada.

Aunque el comentario de `StudentAccount.setTotalLivesLost` en la PR #18 menciona una reversión autorizada, no se adopta como regla vigente: la reversión de vidas es Fase 2 y su política sigue sin definirse. Hoy ningún flujo de Persona 3 reduce `totalLivesLost`. **Actualización (2026-10-21, PR #356):** la reversión de vidas ya existe: es parte de la reversión de un intento ya liquidado (`CHALLENGE_REVERSED` de Motor), ver `persona-3-entrega-f.md`, "Reversión de vidas", y `docs/accounting-modelo.md`, 4.b.b.f. La reversión de una pérdida baja `totalLivesLost` en 1.

## Contrato: crédito por compra confirmada de vidas

### Dueño de la invocación

Mercado (`tema-09-mercado`) emite `LIFE_PURCHASE_CONFIRMED` en `market.events` (el modelo lo llamaba `market.orders.events`; el nombre vigente sale del contrato de Kafka v3 de Tema 11) después de confirmar la compra directa y debitar las monedas. Persona 3 procesa el evento mediante el dispatcher común de Persona 8. El método de aplicación propuesto en el modelo es `applyPurchaseCredit(eventId, studentId, courseId, orderId, quantity) → LivesLedgerEntry`.

La compra de vidas no es una compra de ítem. Accounting registra el crédito de vidas solamente: no vuelve a cobrar monedas, no toca `coins_ledgers` ni `coin_holds`, no consulta la base de Mercado y no inicia por su cuenta un reembolso.

### Precondiciones y datos requeridos

- El evento tiene `eventId`, `eventType = LIFE_PURCHASE_CONFIRMED`, `studentId`, `courseId`, `orderId` y `quantity`.
- `quantity` es un entero positivo que representa lo comprado, no el delta que se acreditará.
- Mercado garantiza que el pedido ya fue confirmado y cobrado; Accounting no verifica ese hecho leyendo datos ajenos.
- La cuenta se resuelve y bloquea mediante Persona 1. La equivalencia entre el `courseId` del evento y `AccountKey.courseCohortId` sigue pendiente de confirmar con Personas 1 y 6.
- Persona 3 obtiene una sola instantánea vigente de PAR-12, incluyendo `maxLives`; no usa defaults.

### Efecto y resultado esperado

1. Valida el mensaje y registra la idempotencia común una sola vez. Es un evento de consecuencia, no guarda `resultPayload`; si ya fue procesado, se descarta sin volver a acreditar.
2. Bloquea la cuenta y valida que exista y esté habilitada para recibir el crédito. Cualquier política para cuenta inexistente o inactiva después de una compra cobrada debe acordarse con Mercado y Persona 8; no se confirma silenciosamente como exitosa ni se revierte aquí el cobro.
3. Lee `currentLives` bajo el lock (`currentLivesBefore` en la fórmula) y `maxLives` de la misma instantánea coherente de PAR-12. Si `currentLives > maxLives`, falla como inconsistencia; no aplica un truncado que reduzca vidas ni corrige el contador en silencio.
4. Calcula la capacidad disponible y el delta acreditable:

   ```text
   capacidad = maxLives - currentLivesBefore
   deltaAplicado = min(quantity, capacidad)
   livesAfter = currentLivesBefore + deltaAplicado
   ```

   Como precondición del estado, `currentLives <= maxLives`; por eso la capacidad no es negativa. El crédito nunca supera el máximo PAR-12.
5. Actualiza `currentLives` a `livesAfter` y, en la misma transacción, registra `LIFE_PURCHASE_CREDIT` con `quantity = deltaAplicado`, `livesAfter` igual al saldo resultante y `sourceReferenceId = orderId`.
6. `recordEntry` inserta también el evento `LIFE_CREDITED` en el outbox común. El evento informa `livesAwarded = deltaAplicado`, el `currentLives` resultante y `sourceReferenceId = orderId`; no informa la cantidad solicitada como si toda se hubiera acreditado.

Si la cuenta ya está en el máximo, `capacidad = 0` y `deltaAplicado = 0`: no es un error. Se inserta igualmente el asiento de cantidad cero para conservar la trazabilidad del pedido y se emite el evento con cero vidas acreditadas. Si falla la actualización, el asiento o el outbox, se revierte todo el crédito local.

## Contrato interno: crédito por desafío de recuperación

El desafío de recuperación es propiedad de Persona 7, que recibe la resolución acordada con Motor, registra su idempotencia y coordina su transacción. Persona 7 invoca la operación contable interna de Persona 3; Persona 3 no consume el evento ni inserta otra idempotencia. El tipo y tópico concretos siguen pendientes según el desacuerdo documentado arriba; no se inventan.

La operación de Persona 3:

1. Recibe la identidad de alumno/cohorte del contrato real, el `challengeId` y la cuenta mediante el acceso transaccional de Persona 1.
2. Participa de la transacción coordinada por Persona 7 y bloquea la cuenta antes de leer o cambiar sus vidas. La recuperación no crea ni resuelve un `life_hold`.
3. Exige que la cuenta exista y esté activa y que `currentLives` sea exactamente cero. No sustituye esa condición por `currentLives - reservedLives = 0`.
4. Lee una instantánea coherente de PAR-12 y verifica que la configuración permita acreditar una vida. Si la configuración no permite el crédito, falla explícitamente; no acredita cero como sustituto.
5. Actualiza `currentLives` de cero a uno mediante el handle de Persona 1 y registra `CHALLENGE_RECOVERY_CREDIT`, cantidad `+1`, `livesAfter` igual al resultado y `sourceReferenceId` igual al `challengeId` de entrada.
6. Registra `LIFE_CREDITED` por el outbox común, en la misma transacción.

Persona 3 no modifica `reservedLives` ni disminuye `totalLivesLost`. Si `currentLives` es mayor que cero, no hay asiento ni cambio de contador; Persona 7 trata el rechazo de negocio con el patrón común de idempotencia y rechazo. Ante fallo de ledger u outbox, se revierte el crédito completo y no se confirma como exitoso el evento.

## Contrato: `appendDebitEntry`

### Dueño de la invocación

Durante una liquidación, Persona 7 coordina el evento de resultado y su idempotencia, e invoca `resolveLifeHold(eventId, accountId, challengeId, lifeResolution)` de Persona 6 con la resolución decidida por Motor. Persona 6 llama al escritor de Persona 3 únicamente para `CHALLENGE_FAILED`, después de resolver el hold y actualizar los contadores.

### Precondiciones

- Hay una transacción activa de liquidación; Persona 6 y Persona 3 participan de esa misma transacción.
- La cuenta ya está bloqueada y el `life_hold` se bloquea después, respetando el orden cuenta → hold.
- Persona 6 ya validó el hold pendiente y el resultado de pérdida.
- Persona 6 ya descontó una unidad de `reservedLives` y `currentLives`, e incrementó `totalLivesLost`.
- La magnitud de pérdida del modelo vigente es exactamente una vida.

### Efecto y resultado esperado

1. Persona 3 recibe la identidad de la cuenta, el `challengeId` validado y el `livesAfter` ya actualizado por Persona 6. La pérdida del modelo vigente es exactamente una vida.
2. Registra el `livesAfter` informado, que corresponde al `currentLives` ya actualizado por Persona 6; no toma un bloqueo nuevo ni modifica contadores.
3. Registra un asiento `CHALLENGE_DEDUCT` con `quantity = -1`, `livesAfter` igual al `currentLives` resultante y `sourceReferenceId` igual al `challengeId` real.
4. El asiento genera `LIFE_DEBITED` mediante el outbox común. El tipo de retorno del método interno no está acordado; el puerto propuesto por Persona 6 no requiere un valor de retorno.

### Interfaz Java con Persona 6

La PR #17 define en su lado un puerto propio, `LivesLedgerDebitPort.appendChallengeDeduct(UUID accountId, String challengeId, int livesAfter, String description)`, y solicita que Persona 3 publique la firma Java de `appendDebitEntry`. Ese puerto de Persona 6 no es por sí mismo la firma del servicio de Persona 3. Esta Entrega A define el comportamiento contable, pero no fija aún nombre de tipo de retorno ni parámetros Java definitivos; Persona 3 y Persona 6 deben acordarlos antes de conectar el adaptador. La firma acordada debe permitir registrar `CHALLENGE_DEDUCT` con `livesAfter` ya aplicado, sin volver a modificar los contadores.

La review de #17 está aprobada, pero la PR sigue abierta. Entre sus comentarios para resolver antes de las entregas B y C están el orden de locks de cuenta/hold/ítems y la falta de `deleted_datetime` en `life_holds` pese a que `CLAUDE.md` lo exige; son pendientes de Persona 6 y del modelo, y no alteran la responsabilidad de Persona 3 de escribir únicamente el asiento después de la resolución.

Este método **no** vuelve a descontar `currentLives`, no cambia `reservedLives`, no vuelve a incrementar `totalLivesLost`, no confirma el hold y no registra idempotencia. Si falla el asiento o el outbox, deben revertirse en conjunto el cambio de contadores y la transición del hold.

Si se invoca fuera de la transacción o del contexto de cuenta protegida requeridos, debe fallar explícitamente; no puede continuar como si la operación se hubiera registrado.

## Matriz de actualización de contadores

| Flujo | `currentLives` | `reservedLives` | `totalLivesLost` | Ledger de vidas |
|---|---|---|---|---|
| Primera alta | Persona 3, llamada por Persona 1 | Persona 1 lo inicializa en cero | Persona 1 lo inicializa en cero | Persona 3 registra `INITIAL_CREDIT` |
| Desafío de recuperación aprobado | Persona 3, invocada internamente por Persona 7 | Sin cambios | Sin cambios | Persona 3 registra `CHALLENGE_RECOVERY_CREDIT` |
| Compra confirmada de vidas | Persona 3 | Sin cambios | Sin cambios | Persona 3 registra `LIFE_PURCHASE_CREDIT`, incluso con delta cero |
| Pérdida confirmada del desafío | Persona 6 | Persona 6 | Persona 6 | Persona 3 registra `CHALLENGE_DEDUCT` sin volver a modificar los contadores |
| Liberación, escudo o baja | Sin cambio de vidas actuales | Persona 6 / ciclo de cuenta, según el flujo | Sin cambios | No se registra asiento |
| Reversión de una pérdida | Sin cambio bajo las reglas vigentes | Sin cambio | Baja en 1 (PR #356, `CHALLENGE_REVERSED`) | `LIFE_REVERSAL` de hasta +1 vida, truncado en el máximo de PAR-12 (ver `persona-3-entrega-f.md`) |

## Contrato de lectura de PAR-12

- Persona 1 conserva la propiedad del consumo, almacenamiento y actualización de PAR-12.
- Persona 3 obtiene los valores exclusivamente mediante el proveedor/contrato de parámetros de Persona 1; no consume `PARAMETER_UPDATED`, no crea una caché paralela y no usa valores fijos.
- Cada operación recibe una única instantánea coherente que contiene al menos `initialLives`, `maxLives` y la versión correspondiente. No combina el `initialLives` de una versión con el `maxLives` de otra.
- La PR #18 propone `LifeParametersProvider.current()` y el snapshot `LifeParameters(version, initialLives, maxLives)`. En esa rama `version` es `long`, `initialLives` y `maxLives` son `int`, y la instantánea valida valores no negativos y `maxLives >= initialLives`. El tipo y las reglas definitivas de versión siguen sujetos al contrato de BackOffice.
- Si la configuración falta o es incoherente, la operación falla explícitamente; no se supone un valor alternativo.
- La activación concurrente de cambios del máximo debe respetar el mecanismo acordado por Persona 1. Persona 3 no modifica cuentas en lote ni altera asientos históricos cuando cambian los parámetros.

## Matriz de eventos e idempotencia

| Entrada / hecho | Tópico o ruta | Dueño de recepción e idempotencia | Responsabilidad de Persona 3 |
|---|---|---|---|
| `STUDENT_ENROLLED` | Contrato de Cursos (`course-events`) | Persona 1, con la infraestructura común de Persona 8 | Servicio interno de inicialización; no es consumidor del evento |
| Resolución del desafío de recuperación (`RECOVERY_CHALLENGE_APPROVED` en #16 / `ATTEMPT_CORRECTED` en #17 y #13; pendiente de unificación) | Motor; tipo y tópico por confirmar | Persona 7 | Operación interna de crédito; no registra idempotencia ni posee un listener propio |
| `LIFE_PURCHASE_CONFIRMED` | `market.events` | Persona 3, mediante la infraestructura común de Persona 8 | Procesa el crédito; usa `orderId` como `sourceReferenceId` |
| Liquidación general aprobada/desaprobada | Despacho común de liquidación de desafíos | Persona 7 | No instala consumidores independientes de `CHALLENGE_APPROVED` / `CHALLENGE_DISAPPROVED`; los efectos de vidas se ejecutan por la llamada interna a Persona 6/3 que corresponda |
| Evento de pérdida de vida ya resuelto | Llamada interna Persona 6 → Persona 3 | Persona 7 es dueña de la idempotencia del evento de liquidación | `appendDebitEntry` solo registra el asiento y su outbox |

`market.events` también contiene `ITEM_CONFIRMED`, que pertenece a Persona 5. El despacho común debe dirigir cada `eventType` a su responsable; el consumidor de Persona 3 no debe capturar ni mandar a fallidos mensajes ajenos. Cuando Motor y Persona 7 acuerden el evento de recuperación, el despacho lo enruta a Persona 7, que coordina la llamada contable interna a Persona 3.

### Eventos contables de salida

El evento contable nace una sola vez desde el registro del asiento. El mapeo acordado para vidas es:

| Tipo de movimiento | Evento de salida |
|---|---|
| `INITIAL_CREDIT` | `LIFE_CREDITED` |
| `CHALLENGE_RECOVERY_CREDIT` | `LIFE_CREDITED` |
| `LIFE_PURCHASE_CREDIT` | `LIFE_CREDITED` |
| `CHALLENGE_DEDUCT` | `LIFE_DEBITED` |
| `LIFE_REVERSAL` | `LIFE_MOVEMENT_REVERSED` (PR #344; lo dispara `CHALLENGE_REVERSED` desde la PR #356) |

El contenido debe informar el delta realmente aplicado, el valor de vidas resultante y la referencia de negocio correcta. Una compra usa `orderId`; recuperación y pérdida usan el `challengeId` real; la inicialización usa la referencia de matrícula acordada. Un crédito de compra con delta cero conserva cantidad cero tanto en el asiento como en el evento.

Persona 3 utiliza el puerto/outbox común de Persona 8 para persistir el evento en la misma transacción del asiento. Persona 8 es responsable del despacho compartido, la persistencia de idempotencia y la publicación efectiva; Persona 3 no implementa una tabla outbox, un relay ni consumidores Kafka propios.

### Compatibilidad con las PR #10 y #11 de Persona 8

La PR #10 define `OutboxEventPort.append(OutboxMessage)` y el repositorio común de eventos procesados. La PR #11 agrega el relay y el transporte Kafka, sin cambiar esos contratos. Para las salidas del ledger de vidas, el contrato se alinea así:

- `append` se invoca dentro de la transacción de negocio ya abierta; su implementación exige esa transacción (`MANDATORY`).
- El mensaje de outbox contiene `eventId`, `aggregateType`, `aggregateId`, `partitionKey`, `eventType` y el payload JSON.
- `aggregateType` será `LIVES_LEDGER`. La PR #10 ya tiene ese agregado enrutado por defecto; no hace falta solicitar una ruta especial por cada `LIFE_*`. Desde la PR #35 (contrato de Kafka v3) todo sale por `accounting.events` (antes, `accounting.ledger.events`).
- `partitionKey` seguirá la forma `studentId:courseId` del contrato P8, usando para el segundo componente el identificador de curso/cohorte confirmado por Persona 1.
- El relay usa `partitionKey` como clave Kafka, marca `published_at` después de la confirmación del broker y conserva el mismo `eventId` en los reintentos. Por eso el `eventId` de salida se genera una sola vez al guardar el outbox. No se reutiliza para ello el `eventId` de entrada ni el `sourceReferenceId` del asiento.
- Para las entradas que Persona 3 posea, `registerIfAbsent(eventId, eventType, sourceService)` también requiere la transacción del llamador y devuelve 1 para mensaje nuevo o 0 para duplicado. `LIFE_PURCHASE_CONFIRMED` es un evento de consecuencia: no guarda `resultPayload`. La idempotencia de recuperación queda en Persona 7.

La PR #11 deja configurados el grupo consumidor `accounting-service`, el ack por registro después del procesamiento transaccional, y los reintentos/DLT comunes. Esas capacidades se aplican al conectar listeners; no reemplazan el despacho por `eventType` que necesita el tópico compartido.

La PR #10 llama `aggregateId` al identificador del agregado, pero no establece si para un evento de ledger de vidas debe ser el `accountId` o el `id` del asiento. Ese valor debe confirmarse con Persona 8 antes de conectar la escritura real del outbox.

## Contrato de registro para el despacho común

Esta sección define las rutas que Persona 3 necesita entregar a Persona 8. El despachador común para tópicos compartidos aún es trabajo de la infraestructura de Persona 8; esta entrega no finge que ya quedó conectado ni agrega oyentes propios para suplirlo.

- Cuando el despachador esté disponible, registrar `LIFE_PURCHASE_CONFIRMED` para su ruta de Persona 3.
- Mantener `ITEM_CONFIRMED` en la ruta de Persona 5 aunque use el mismo tópico.
- Registrar la resolución del desafío de recuperación bajo la responsabilidad de Persona 7. Persona 3 expone la operación interna de crédito que Persona 7 invoca; no reclama la propiedad del mensaje ni su idempotencia.
- No crear un listener separado que pueda descartar otros tipos válidos del tópico compartido.
- El tópico concreto para recuperación queda pendiente del contrato real Motor/Persona 7; este documento no lo inventa.

Las PR #10 y #11 confirman que el despacho compartido de `market.events` queda fuera de esas entregas y sigue pendiente como D2 de Persona 8. Hasta que se publique ese punto de extensión, Persona 3 y Persona 5 no deben conectar listeners Kafka independientes para el mismo grupo.

## Acuerdos pendientes para completar la integración

1. **Persona 1:** estabilizar las interfaces de la PR #18 después de resolver su review; confirmar con BackOffice el contrato definitivo de `version`, con Cursos la referencia `enrollmentId`, y el UUID de auditoría para registros originados por consumers. El código actual pasa `event.producer()` como `createdUser`, pero esa decisión sigue pendiente en `CLAUDE.md`.
2. **Personas 1 y 6:** confirmar si `AccountKey.courseCohortId` representa el mismo valor que `course_id` guardado por `life_holds`, como pregunta la PR #17.
3. **Personas 3 y 6:** acordar y publicar la firma Java de `appendDebitEntry` y su adaptación a `LivesLedgerDebitPort`; Persona 6 la invoca solo después de modificar `reservedLives`, `currentLives` y `totalLivesLost` en la misma transacción.
4. **Personas 6, 7 y Motor:** unificar el evento de recuperación entre `RECOVERY_CHALLENGE_APPROVED` (supuesto de esta PR) y `ATTEMPT_CORRECTED` (PR #17/#13), incluyendo dueño de idempotencia y ruta de despacho, antes de conectar el orquestador.
5. **Persona 6, quien mantiene el modelo y Motor:** resolver el orden de locks de reserva conjunta propuesto en #17 (`cuenta → life_hold → ítems`) y su efecto en qué motivo de rechazo prevalece cuando fallan varias validaciones.
6. **Persona 6 y quien mantiene el modelo:** resolver la falta de `deleted_datetime` en `life_holds`; que V6 no lo tenga no constituye una excepción a la normativa vigente.
7. **Persona 8:** las PR #10 y #11 definen el puerto outbox, `OutboxMessage`, idempotencia común, relay Kafka y ruta `LIVES_LEDGER` → `accounting.events` (`accounting.ledger.events` hasta la PR #35). Falta el punto de extensión y calendario del dispatcher D2 para `market.events`, y confirmar si `aggregateId` de un movimiento de vidas identifica la cuenta o el asiento.
8. **Motor y Mercado:** confirmar los esquemas y garantías de los eventos de recuperación y compra antes de conectar sus manejadores reales. No se consultan bases ajenas ni se deshace localmente un cobro ya confirmado por Mercado.

Estos acuerdos no impiden publicar ahora el contrato de la Entrega A. La integración se considera completa solo cuando las llamadas usan las interfaces reales, comparten las transacciones descritas y sus eventos tienen un único dueño de idempotencia y publicación.
