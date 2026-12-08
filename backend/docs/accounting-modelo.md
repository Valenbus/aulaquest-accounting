# **ACCOUNTING: nuevo modelo** 

**Accounting** es el microservicio responsable de la **tenencia y gestión de los objetos de valor** vinculados a la cuenta de un estudiante dentro de una cohorte: **monedas, vidas e ítems** . Responde a la pregunta: pregunta central: _¿cuánto tiene el alumno, y por qué llegó a tener exactamente eso?_ 

##### **ALCANCE Y RESPONSABILIDADES** 

- **Custodia el estado actual** de cada StudentAccount (una por combinación alumno + curso): saldo de monedas, vidas actuales, vidas perdidas totales, y el inventario de ítems ( inventory_items ) que el alumno ya adquirió. 

- **Gestiona el ciclo de vida de la cuenta según lo que le informa Cursos.** No decide matricular ni desmatricular, pero sí ejecuta la apertura de la cuenta al matricularse el alumno y la baja (reversible o definitiva) cuando Cursos avisa desmatriculación o archivado de curso, liberando los holds pendientes en el proceso. 

- ● **Lleva el historial inmutable** ( coins_ledgers , lives_ledgers ): todo movimiento confirmado — crédito, débito o reversión — queda asentado con su origen, motivo y el saldo resultante. 

- **Gestiona reservas en dos fases** (Hold → Commit/Release) tanto para monedas (compras y subastas con Mercado) como para vidas e ítems (durante un desafío, coordinando con Motor de Desafíos). Esto evita que un saldo "en tránsito" pueda gastarse dos veces. 

- **Administra el ciclo de vida de los ítems** , no solo su reserva. Accounting también gestiona la acreditación de los ítems, su equipado y desequipado, así como la reserva y consumo.

- **Da visibilidad al propio alumno y al staff sobre su situación, más allá del ranking: el estudiante puede consultar su saldo actual, su historial de movimientos (monedas y vidas) e inventario; admin y profesor pueden consultar lo mismo de un alumno puntual.** 

- **Expone vidas perdidas** para el ranking y vidas y monedas para el detalle anónimo de estudiantes. 

- **Procesa reversiones administrativas** : un admin puede solicitar revertir un asiento, lo que genera un nuevo asiento compensatorio — nunca se edita ni borra el original. 

##### **FUERA DEL ALCANCE** 

- **No calcula cuánto vale nada.** No decide cuántas monedas otorga un desafío, ni el precio de un ítem, ni el monto de una puja. Recibe esos valores ya resueltos por quien los calculó (Motor de Desafíos, Mercado) y se limita a validarlos y registrarlos. 

- **No define el catálogo de ítems.** No sabe qué ítems existen, qué efectos tienen disponibles ni cuánto cuestan (eso es dominio exclusivo de Mercado). Accounting solo administra las instancias que un alumno ya compró. 

- **No decide reglas de subasta.** Duración, puja mínima, quién gana (todo eso lo define Mercado y el profesor, al lanzar el asset). Accounting solo bloquea y libera monedas según se lo piden. 

- **No matricula ni desmatricula alumnos.** La cuenta del alumno nace y muere como consecuencia de decisiones de Cursos (matriculación, baja, archivado de curso). Accounting nunca decide por su cuenta dar de alta o de baja a nadie. 

- **No maneja XP.** 

- **No evalúa desafíos ni corrige con IA.** Accounting solo recibe el resultado final de un desafío (aprobado/desaprobado), ya decidido por otro componente. 

- **No entrega insignias.** 

- **No expone el ranking completo** , **solo el insumo para desempatarlo** : vidas perdidas por alumno. El armado del ranking en sí (posiciones, niveles, promoción) es responsabilidad de otro dominio. 

- **No corrige errores por su cuenta.** Un movimiento lo revierte un admin o, para un intento ya liquidado, un profesor a través de Motor (ver 4.b.b.f); Accounting nunca decide ajustar un saldo por iniciativa propia. 

# **ESPECIFICACIONES Y FLUJOS** 

## **<mark>1. ALMACENAMIENTO INICIAL</mark>** 

### **1.a. StudentAccount** 

##### **Invariantes** 

- Debe existir como máximo una **StudentAccount** para cada combinación studentId + courseId . Un alumno matriculado en tres cursos tiene tres AccountingAccount independientes, y ninguna consulta del sistema debería poder sumarlas. 

- totalBalance, currentLives y totalLivesLost son editables, no derivados del ledger, por razones de performance. **Es denormalización con fines de performance, no una violación de 1FN/2FN/3FN en sentido estricto.** 

- reservedBalance nunca puede superar a totalBalance . Si ocurre, es un error crítico de consistencia y no se corrige en silencio. 

- availableBalance no se persiste: se deriva como to talBalance − reservedBalance al construir la respuesta. 

- totalLivesLost nunca puede decrecer, excepto en caso de reversión. Si una vida que se descontó tiene que ser revertida, está habilitada la resta en este campo a fin de no impactar en RF-RNK-05 y RF-RNK-11 . 

- Ningún crédito puede llevar currentLives por encima del máximo configurado (PAR-12 de la cohorte, que resuelve Cursos), ni siquiera el desafío de recuperación de vida. Si se baja el máximo, las cuentas que queden por encima conservan sus vidas (decisión 2026-09-27): currentLives > maxLives es un estado válido, solo se bloquean los créditos siguientes. Una reversión tampoco: el asiento compensatorio de una pérdida devuelve como mucho lo que falta hasta el máximo (puede valer 0), porque las vidas tienen un tope duro que las monedas no tienen (ver 4.b.b.f). 

- Si is_active = false , reservedBalance = 0 y reservedLives = 0. totalBalance y currentLives y totalLivesLost se mantienen en su último estado. 

- totalBalance puede ser negativo por las reversiones. 

- reservedBalance, currentLives, totalLivesLost y reservedLives nunca negativo. 

- currentLives inicial/máximo se define por PAR-12 de la cohorte, que resuelve Cursos (override de la cohorte o valor global de BackOffice); ver "PAR-12 por cohorte, desde Cursos". 

##### **ALTA DE CUENTA DE ESTUDIANTE** 

- La creación de una **StudentAccount** tiene un único origen → EVENTO que publica Cursos cuando un estudiante se matricula. 

- **Evento Alta de matrícula:** cubre tanto la creación por primera vez como la rematriculación: es el mismo evento en los dos casos, y es Accounting quien decide internamente cuál de las dos operaciones ejecutar, mirando si ya existe una fila para ese (student_id, course_id) 

- No hay endpoint de alta. No existe POST /accounts ni nada equivalente: la cuenta es un efecto de la matriculación de un alumno en una materia, nunca un pedido explícito. 

- Estado inicial de **StudentAccount:** totalBalance = 0,  reservedBalance = 0, totalLivesLost = 0, reservedLives = 0 y currentLives = vidas iniciales de PAR-12 para esa cohorte, como las resuelve Cursos (override de la cohorte o valor global de BackOffice; ver "PAR-12 por cohorte, desde Cursos"). 

- **Solo las vidas iniciales se deben asentar en el Ledger de vidas.** 

   - **CASO REMATRICULACIÓN (después de una baja; no se crea una nueva** 

- **cuenta):** 

   - Llega como evento de matriculación. Se valida siempre si la cuenta ya existe. 

   - Si existe StudentAccount para ese par student_id, course_id, **en el caso de que sí,** is_active = true , deletion_reason = null , deleted_datetime = null , sin tocar saldo/vidas/inventario que quedan como en la última edición. 

   - Se reactivan los ítems asociados de la tabla inventory_itmes. 

#### **student_accounts** 

|Campo|Tipo|
|---|---|
|id|CHAR(36) (PK)|
|student_id|CHAR(36)  NOT NULL|
|course_cohort_id|CHAR(36)  NOT NULL|
|enrollment_id(matricula)|CHAR(36)  UNIQUE|



|total_balance|Bigdecimal(12,2)|
|---|---|
|reserved_balance|Bigdecimal(12,2)|
|current_lives|INT|
|reserved_lives|INT|
|total_lives_lost|INT (sirve para desempatar el ranking, tiene<br>que estar disponible)|
|is_active|BOOL|
|deletion_reason|ENUM('STUDENT_UNENROLLED',<br>'COURSE_ARCHIVED')  NULL|
|deleted_datetime|Timestamp NULL|
|created_datetime|Timestamp|
|last_updated_datetime|Timestamp|
|created_user|CHAR(36) (UUID del proceso o usuario que<br>la abre)|



La base de datos debe imponer **UNIQUE(student_id, course_id)** , de modo que exista como máximo una cuenta por alumno y curso: las monedas y vidas son locales a cada cohorte académica. 

enrollment_id va como agregado y no como reemplazo del par **student_id, course_id** : poblado desde el evento de matriculación. 

La PK es id, un UUID propio. Es lo que referencian inventory_items, las tablas de ledgers y holds a través de account_id. El par (student_id, course_id) no es la clave primaria: es la restricción de unicidad. 

deletion_reason es la razón por la cual se dio de baja la cuenta, si fue por el archivado de curso o por desmatriculación del alumno. 

##### **BAJA DE CUENTA DE ESTUDIANTE** 

**Política de borrado lógico:** queda prohibido el uso de DELETE en las tablas del dominio Accounting. Todo registro "eliminado" debe conservar la columna deleted_datetime con fines de auditoría histórica. 

Accounting no decide la baja: la dispara Cursos cuando desmatricula al alumno o archiva el curso, porque archivar es la acción equivalente a eliminar un curso (RF-CUR-08). La solicitud de baja siempre pasa por Cursos, aunque la baja sea a nivel plataforma que implica la desmatriculación de un estudiante en todos sus cursos (baja de usuario). 

Las consultas siguen respondiendo. **Un curso archivado sigue siendo visible en modo lectura para sus participantes** (RF-CUR-09), así que saldo e historial se devuelven igual. 

La baja **no implica cambios en las monedas, vidas o ítems** que el estudiante tiene en ese momento. 

Hay dos eventos de baja que no se procesan igual: 

- **Baja de matrícula** : toca una sola cuenta y es reversible ( is_active = false , deletion_reason = STUDENT_UNENROLLED , con posibilidad de reactivarse). 

- **Curso archivado** : baja masiva y definitiva, todas las cuentas de ese curso a la vez (( is_active = false , deletion_reason = COURSE_ARCHIVED ). Se procesa por lotes, tomando el lock por una cuenta a la vez y no uno global para todos, porque un curso puede tener 120 alumnos (RF-NFR-03) y bloquear todo junto no aporta nada. 

Cuando se procesa la baja, se atiende a: 

- Lock por cuenta 

- Liberar todos los holds: Accounting libera los holds en estado PENDING de las cuentas alcanzadas, con estado RELEASED y el releasedReason que corresponda. Recién después de la liberación, is_active = false **.** 

- Pasar a AVAILABLE el estado de los items asociados a la cuenta si están como EQUIPPED o RESERVED y modificar el estado de la tabla inventory_items por cada registro asociado: is_active = false 

- Las bajas no generan asiento en ledger. 

#### **EVENTOS DE ALTA/BAJA → CURSOS** 

**Tópico: courses.events** (configurable con `COURSES_EVENTS_TOPIC`). Lo consume `CoursesEventsListener`: `STUDENT_ENROLLED` abre la cuenta, `STUDENT_UNENROLLED` la da de baja y `COURSE_COHORT_ARCHIVED` acepta el archivado en `cohort_archive_jobs` (desde ahi el guard rechaza altas en esa cohorte). El resto de los eventos de Cursos se ignora. Los puertos reales de holds de monedas, holds de vidas e inventario liberan los recursos dentro de la transacción de baja o archivado. Si la baja falla, se revierte y el evento va a `courses.events.DLT`; si falla el archivado de una cuenta, las demás se siguen procesando, el trabajo queda `PENDING` y se reintenta al arrancar y cada `app.accounts.archive-retry-fixed-delay` (300000 ms por defecto). En el contrato real de Cursos todos los ids son UUID en texto (los números de los ejemplos de abajo son ilustrativos). No hay consulta sincrónica a Cursos: el evento es la fuente de verdad (`EventStreamCurrentEnrollment`).

##### **ALTA DE MATRÍCULA** 

{ 

"event_id":   "3c27427f-e190-4d15-bc76-a110de54b14f", 

"event_type":   "STUDENT_ENROLLED", "timestamp":   "2026-09-13T23:35:00Z", "producer":   "tema-XX-cursos-matricula", 

"payload": { 

"enrollment_id":   987, 

"course_cohort_id":   125, 

"student_id":   452, "validation_type":   "ROSTER_VALIDATED", 

"enrolled_at":   "2026-09-13T23:35:00Z" 

} 

} 

##### **BAJA DE MATRÍCULA** 

{ 

"event_id":   "26fb98a5-25df-4c33-961d-f52610875648", "event_type":   "STUDENT_UNENROLLED", "timestamp":   "2026-09-13T23:40:00Z", "producer":   "tema-XX-cursos-matricula", "payload": { "enrollment_id":   987, "course_cohort_id":   125, "student_id":   452, "reason":   "Baja solicitada por el alumno", "performed_by_user_id":   84, "unenrolled_at":   "2026-09-13T23:40:00Z" } } 

##### **CURSO ARCHIVADO** 

{ 

"event_id":   "199fa3c2-ddf5-4cf2-8754-45589fe40b55", "event_type":   "COURSE_COHORT_ARCHIVED", "timestamp":   "2026-12-20T20:00:00Z", "producer":   "tema-XX-cursos-matricula", "payload": { "course_cohort_id":   125, "course_base_id":   20, "archived_at":   "2026-12-20T20:00:00Z" } } 

##### **EVENTO COMPLEMENTARIO → BACKOFFICE**

Actualiza el parámetro de cantidad de vidas iniciales y máximas según la configuración del Admin. 

##### **PAR-12 por cohorte, desde Cursos (decisión 2026-10-20)**

PAR-12 dejó de ser global para Accounting: cada cohorte puede tener un override, y **Cursos** es el único que resuelve el valor efectivo (override de la cohorte o, si no hay, el global vigente de Backoffice, que Cursos recibe por `GLOBAL_CONFIGURATION_CHANGED`). Accounting no consulta a Backoffice, no lee el evento y no combina valores por su cuenta. Fuente: documento de integración de Cursos "Integración de parámetros desde Courses".

- **Lectura:** `GET /api/course/course-cohorts/{courseCohortId}/parameters/PAR-12` por el `GatewayClient`, como servicio (`ServiceTarget.COURSE_PARAMETERS`: audiencia `course-service`, scope `course.parameters.read`, que tiene que estar en los `needs` de `accounting-service` en `tpi-system-compose`). Lo hace `CourseLifeParametersClient`. La ruta `/parameters/{key}` llegó con tpi-course#178, mergeada el 2026-10-20; antes, en el `develop` de Cursos solo existía `/configuration/{key}`, con el mismo contrato. Se usa siempre `value` (`initial_lives` → `initialLives`, `max_lives` → `maxLives`: Cursos devuelve el valor tal cual lo valida Backoffice para PAR-12; el ejemplo del documento de Cursos con `initial`/`maximum` no es la respuesta real); `mode` y `overridden` son solo diagnóstico. `configuration_revision` queda como versión del snapshot (0 si no viene) y no se usa para ordenar. Se valida que `key` sea PAR-12, que `course_cohort_id` sea la cohorte pedida y que los dos valores sean enteros no negativos con `initial <= maximum`.
- **Quién lo usa:** `LifeParametersProvider` recibe la cohorte. El alta (`STUDENT_ENROLLED`) usa `freshForCohort`, contra Cursos, porque el `INITIAL_CREDIT` es permanente. Desde la decisión 2026-11-19 (#510, SCALE-01) acepta un valor leído para esa misma cohorte hace menos de `app.lives.course-parameters.fresh-window` (10 s; `PT0S` pide en cada alta), y si no hay uno hace una sola llamada en vuelo por cohorte: las demás altas de esa cohorte esperan su respuesta, o su falla. Así una matriculación masiva pide PAR-12 una vez por cohorte y ventana, no una por alumno. Nunca usa la caché de 60 s de `forCohort`. Un override que cambia en esos 10 s puede no verse en las altas de ese momento. Quien espera esa llamada la espera como mucho `app.lives.course-parameters.fresh-wait` (30 s, el límite de la llamada misma); si se cumple, falla y su evento se reintenta. El listener de `courses.events` sigue con un hilo (`accounting.messaging.courses-concurrency`, 1) hasta que entre COIN-01 de #510: Cursos usa `enrollmentId` como key, y con más hilos una rematriculación corre a la par de la baja anterior. Con COIN-01 se sube a 3, uno por partición. El tope de los créditos (recuperación `LIVES`, compra de vidas) y `maxLives` en la consulta de estado usan `forCohort`, que reutiliza el valor de esa cohorte durante `app.lives.course-parameters.cache-ttl` (60 s por defecto; `PT0S` la apaga). Como Cursos no publica un evento de override, un cambio puede tardar hasta ese tiempo en verse en los créditos. La caché es local a cada instancia.
- **Sin respuesta de Cursos no hay valor (decisión 2026-10-20):** si Cursos no responde, rechaza la llamada (403: cohorte inexistente, inactiva o sin scope) o devuelve algo inutilizable, es `LifeParametersUnavailableException`. No hay default ni se usa un valor vencido de la caché. En el alta no se crea la cuenta: el evento se reintenta y termina en `courses.events.DLT`. En una compra o una recuperación no se acredita nada: el evento se reintenta y va al DLT de su tópico. En la consulta de estado responde 503 `ACCOUNTING_LIFE_PARAMETERS_UNAVAILABLE`.
- **La llamada a Cursos nunca va con una transacción abierta (revisión de la PR #333):** así una respuesta lenta de Cursos (hasta el read timeout de 5 s) no deja filas bloqueadas ni una conexión tomada. **Alta:** `AccountLifecycleServiceImpl.enroll` valida el evento, mira sin lock si la cuenta ya existe y, si no, pide `freshForCohort` **antes** de abrir la transacción (READ COMMITTED, con un `TransactionTemplate`); el valor entra a la transacción como parámetro. Sin respuesta de Cursos no se abre la transacción ni se registra la idempotencia, y una reactivación o un evento repetido no le preguntan nada a Cursos. **Compra y recuperación `LIVES` aprobada:** `LifePurchaseConfirmedHandlerImpl` y `ChallengeEventsInboundHandler` llaman a `prefetch` antes de la transacción, que guarda el valor **para ese hilo** hasta que se cierra el handle (try-with-resources); adentro, `LivesPurchaseServiceImpl` y `LifeCreditServiceImpl` leen con `prefetched`, que **nunca llama a Cursos**: si no hay valor (Cursos falló en el prefetch), lanza `LifeParametersUnavailableException`, la operación se revierte y se reintenta. No depende de la caché, así que vale también con `cache-ttl=PT0S`, y no hay carrera de vencimiento entre el prefetch y la transacción. `prefetch` no lanza ante una falla de Cursos, así que los rechazos de negocio (cuenta inexistente o inactiva, intento ya cerrado) salen en el mismo orden que antes. Costo asumido: el prefetch va antes de la idempotencia, así que un mensaje repetido con la caché fría también consulta a Cursos. **Consulta de estado:** `getMyState` y `getStateForStaff` corren sin transacción (`Propagation.NOT_SUPPORTED`; `open-in-view` está apagado), así que ni la autorización ni el PAR-12 de Cursos retienen una conexión. Lo prueba `CohortLivesOutsideTransactionMySqlIntegrationTest`, con el proveedor real y la caché apagada.
- **El camino de Backoffice se borró (2026-10-30, PR #418):** estuvo apagado con flags desde el 2026-10-20 y ningún flujo de cuentas lo leía. Se borraron `LifeParametersService`, `BackofficeLifeParametersClient`/`Bootstrap`, `AdministrationEventsListener`, `app.lives.default-*` y las tablas `life_parameters` y `life_parameters_audit` (`V20261101120000__drop_life_parameters.sql`). Lo que sigue en esta sección es solo historia: describe ese camino como era hasta el 2026-10-20.

##### **Tópico** 

Contrato acordado con Tema 12 (2026-09-27): PAR-12 es **global para todos los cursos**. Tópico `administration.events` (compartido por Backoffice, partition key `"PAR-12"`). El payload es el de `contratos-kafka` v10, sección 4.10 (tpi-accounting#229). La v10 volvió a sumar `value` y `version`, que Backoffice publica desde tpi-backoffice#186 (2026-10-16); el ejemplo de abajo es el formato de la v8, que también sirve: 

{"event_id": "uuid", "event_type": "GLOBAL_CONFIGURATION_CHANGED", "event_version": 1, "timestamp": "2026-10-13T18:00:00Z", "producer": "tema-12-backoffice-service", "payload": 

{ "param_key": "PAR-12", "old_value": "{\"initial_lives\":3,\"max_lives\":3}", "new_value": "{\"initial_lives\":2,\"max_lives\":5}", "changed_by": "uuid", "changed_at": "2026-10-13T18:00:00Z" } } 

- Lo consume `AdministrationEventsListener` (tópico configurable con `ADMINISTRATION_EVENTS_TOPIC`). Los demás parámetros globales del tópico se ignoran.
- **El evento es solo un aviso (decisión 2026-10-14, revisada el 2026-10-18):** aunque desde la v10 el evento trae `value` y `version`, de este payload Accounting solo usa `param_key`, porque el `GET` se corrige solo (un evento repetido, fuera de orden o con `value` o `new_value` mal tipados igual termina en el valor vigente). Leer el valor del evento lo permite el contrato, pero no está decidido. Ante un cambio de PAR-12 pide el valor vigente con el mismo `GET` de la carga inicial (`BackofficeLifeParametersClient`) y lo aplica con el mismo control de versiones. Un evento repetido o fuera de orden trae el valor vigente y queda `ALREADY_APPLIED` (o `STALE`, si la versión del `GET` es menor que la aplicada). Sirven el formato de la v8 (sin `value` ni `version`) y el de la v10 (con ellos), porque los dos traen `param_key`. Es lo mismo que hizo Motor (tpi-engine-challenge#262). No se ordena por `changed_at` ni se lee `new_value`.
- El `GET` va antes de la transacción. Si falla, el evento se reintenta y termina en `administration.events.DLT` sin registrar la idempotencia: se conserva el valor anterior hasta el próximo evento o reinicio. Si Backoffice responde algo que no es PAR-12, o valores inválidos, va al DLT sin reintentos. Un sobre inválido también va al DLT.
- El campo del parámetro en el evento es `param_key`; la respuesta del `GET` usa `key`. 

- `initialLives` se usa solo al abrir una cuenta (no retroactivo). `maxLives` se lee de la configuración vigente en cada operación y en `GET /me`: no se copia a cada cuenta. 
- **(Apagada desde el 2026-10-20.)** Carga inicial: al arrancar, Accounting hace un intento de `GET /api/backoffice/parameters/PAR-12` por el `GatewayClient`, con el token de servicio. No hay una solicitud entrante: `par12-startup-load` crea una traza propia, que propaga `traceparent` en el GET, pero no `X-Request-Id` de una persona. Aplica la respuesta con el mismo control de versiones que los eventos, que usan este mismo `GET`. Si no hay credenciales o falla el GET, el arranque continúa sin reintentar: conserva el valor persistido o usa el default 3/3 hasta recibir un evento o reiniciarse. En un arranque en frío puede crear cuentas con 3/3 antes de que Backoffice esté disponible.
- La consulta usa `GATEWAY_URL`, `APP_CLIENT_ID` y `APP_CLIENT_SECRET`, igual que las demas integraciones por Gateway. El scope y la audiencia de Backoffice estan en `ServiceTarget.BACKOFFICE_PARAMETERS`.
- Fallback: mientras `life_parameters` esté vacía, se usa el default del PRD (3/3) configurado en `app.lives.default-initial-lives` / `app.lives.default-max-lives`, con un `WARN` en el log (una sola vez por proceso). No se guarda en la tabla y nunca reemplaza un valor de Backoffice: el primer valor real se inserta tal cual, aunque sea menor. 
- La versión persistida de PAR-12 se guarda en una caché local de una entrada. Las consultas de cuenta (`AccountQueryServiceImpl`) pueden leerla sin consultar `life_parameters` y sin abrir una transacción: solo un miss abre una de solo lectura (medición en `docs/observability/metrics.md`, "Caché de PAR-12"); los flujos de crédito, ciclo de vida y compra de vidas leen la tabla porque participan en transacciones de escritura. Tanto el evento como la carga inicial refrescan la caché después de confirmar la transacción; un rollback no cambia el valor cacheado. Una lectura dentro de una transacción de escritura consulta la tabla sin usar ni poblar la caché. El default 3/3 no se cachea mientras la tabla está vacía. La caché es local a cada instancia y solo se refresca en la que aplica el evento: con varias réplicas, las demás podrían conservar una versión anterior. La plataforma ejecuta una sola instancia; antes de usar varias, se debe resolver la propagación del refresh o desactivar la caché con `app.lives.parameters.cache-enabled=false`, para consultar la tabla en cada lectura.
- Backoffice manda siempre: cualquier versión nueva se aplica, también si baja `maxLives`. Las cuentas por encima del nuevo máximo conservan sus vidas; solo se bloquean los créditos siguientes. 
- `maxLives=0` es válido en el contrato; con ese valor el crédito fijo de recuperación falla con `IllegalStateException`. El intento hace rollback, se reintenta y termina en el DLT; no se publica `LIQUIDATION_REJECTED`. Este comportamiento es anterior a la carga inicial de PAR-12.

### **1.b. InventoryItems** 

Mercado define el catálogo de ítems. 

La tabla i nventory_items almacena, por instancia física, el equipamiento que un alumno ya adquirió (comprado en Mercado) y gestiona su estado operativo completo dentro de Accounting. 

**CICLO DE VIDA DEL ITEM EN SECCIÓN TRANSACCIONES** . 

Cada fila es una unidad individual con identidad propia (no un contador agregado), vinculada a la cuenta (con FK a student_account) del alumno en ese curso puntual. 

Un registro en inventory_items se crea en una transacción, a partir de una compra o una subasta. Se dispara por pedido de Mercado. 

#### **inventory_items** 

|Campo|Tipo|
|---|---|
|id|CHAR(36)  (PK)|
|account_id|CHAR(36), NOT NULL, FK →<br>student_accounts.id|
|catalog_item_id|CHAR(36) , NOT NULL|
|item_name|VARCHAR(50), NOT NULL|
|item_type|VARCHAR(50), NOT NULL, texto libre (hoy SHIELD, BOOST_XP, BOOST_COINS, LIFE; no es un ENUM de base)|
|consumption_rule|ENUM('ALWAYS_CONSUME','CONSUME_ON_PASS_ONLY') NULL (tpi-accounting#148, `V20261101235411`). Cuándo un boost gasta una carga al cerrar un intento: siempre, o solo si se aprueba. Llega en `ITEM_CONFIRMED`; NULL en los escudos y en los ítems acreditados antes del cambio, y se lee como ALWAYS_CONSUME. No cambia después de la compra|
|max_charges, remaining_uses|INT NULL desde `V20261105143000` (tpi-accounting#447): nulos en un boost por tiempo, que no tiene cargas. Un CHECK obliga a una de dos formas: cargas (con `duration_minutes` y `expires_datetime` nulos) o duración (los dos no nulos y `duration_minutes` > 0).|
|duration_minutes, expires_datetime|INT NULL, DATETIME(6) NULL (tpi-accounting#447). Boost por tiempo: minutos que dura y `expires_datetime` = `created_datetime` + duración, calculado al persistir con la misma marca. NULL en un ítem con cargas.|
|multiplier|DECIMAL(6,2) NULL (tpi-accounting#439). Factor por el que multiplica un boost (`item_effect` `BOOST_XP` o `BOOST_COINS`). Llega en `ITEM_CONFIRMED` y se devuelve en `reserved_items`; NULL en lo que no es boost y en los boosts acreditados antes del cambio, sin backfill. No cambia después de la compra|
|item_effect|VARCHAR(50), NOT NULL, texto libre. Valores que emite Mercado en `ITEM_CONFIRMED` (`ItemConfirmedPayloadDto.effectCodeFor`): ABSORB_FAILURE (escudo), BOOST_XP, BOOST_COINS y EXTRA_LIFE. La HU de Motor menciona `PROTECT_LIFE`, que Accounting no publica. No hay un catálogo validado al recibir `ITEM_CONFIRMED`|
|status|ENUM:<br>'AVAILABLE','EQUIPPED','RESERVED','CO<br>NSUMED', NOT NULL, default AVAILABLE|
|order_id|CHAR(36)  (es el id de la compra del ítem a<br>Mercado, se asienta en ledger como|



||source_reference_id, permite trazabilidad)|
|---|---|
|reserved_challenge_id|CHAR(36)  NULL (es el challengeId del<br>desafío para el que se reservó el ítem.<br>Vuelve a NULL si fue consumido o liberado.|
|consumed_challenge_id|CHAR(36)  NULL (es el challengeId del<br>desafío en el que se consumió el ítem. Pura<br>trazabilidad). Un boost por tiempo que venció sin desafío (job de vencimiento, #447 PR C) queda `CONSUMED` con este campo en NULL, y `consumed_datetime` es cuando Accounting lo registró, no cuando terminó (eso es `expires_datetime`); `chk_inventory_items_consumed` lo admite solo con `remaining_uses` NULL y una duración. Un ítem con cargas lo lleva siempre.|
|consumed_datetime|Timestamp|
|is_active|bool|
|created_datetime|Timestamp|
|last_updated_datetime|DATETIME|
|deleted_datetime|Timestamp NULL|
|created_user|CHAR(36) (UUID del proceso o usuario que<br>la abre)|



#### **inventory_item_transitions**

Registro append-only de lo que un desafío le hace a un ítem (2026-10-18, issue #302), y desde el 2026-10-27 también de su alta y su revocación: es el ledger de ítems que lee el historial de movimientos del alumno: sin él no se puede saber qué intento gastó cada carga mientras el ítem sigue con cargas, porque `inventory_items` solo guarda `consumed_challenge_id` al llegar a `CONSUMED`. Es el prerrequisito de la reversión de ítems de un intento ya liquidado; la reversión en sí no está implementada.

|Campo|Tipo|
|---|---|
|id|CHAR(36)  (PK)|
|account_id|CHAR(36), NOT NULL, FK → student_accounts.id|
|item_id|CHAR(36), NOT NULL, FK → inventory_items.id|
|challenge_id|CHAR(36), NULL solo en `ACQUIRED` y `REVOKED` (es el attemptId de Motor, como en el resto)|
|transition_type|ENUM: 'RESERVED','RELEASED','RESOLVED','CHARGE_RESTORED','RECTIFICATION_SPENT','RECTIFICATION_RESTORED','ACQUIRED','REVOKED', NOT NULL|
|from_status, to_status|ENUM: 'AVAILABLE','EQUIPPED','RESERVED','CONSUMED','REVOKED'. `to_status` NOT NULL; `from_status` NULL solo en `ACQUIRED` (el ítem no tenía estado anterior). `transition_type` suma `EXPIRED` (`V20261106160147`): un boost por tiempo que venció sin desafío, `AVAILABLE`/`EQUIPPED → CONSUMED`, sin `challenge_id`, `charge_spent = 0` y `remaining_uses_after` NULL|
|charge_spent|TINYINT(1), NOT NULL, 1 en una resolución que gastó una carga y en `RECTIFICATION_SPENT`|
|remaining_uses_after|INT, NOT NULL, las cargas que le quedan después de la transición|
|result_revision|INT, NULL: la revisión de la rectificación que la causó; solo en `RECTIFICATION_SPENT` y `RECTIFICATION_RESTORED`|
|created_datetime, created_user, last_updated_datetime, last_updated_user, is_active|campos de auditoría de siempre|

- Se registran las transiciones que pasan por un desafío: reservar (`EQUIPPED → RESERVED`), liberar sin gastar carga (`RESERVED → AVAILABLE`, por la anulación, por la liberación de la vida o por la baja de la cuenta) y resolver (`RESERVED → AVAILABLE` o `CONSUMED`, con o sin carga gastada). Además, sin desafío, el alta (`ACQUIRED`, `NULL → AVAILABLE`, al acreditar `ITEM_CONFIRMED`) y la revocación (`REVOKED`, `AVAILABLE`/`EQUIPPED → REVOKED`). Equipar y desequipar no. Un `CHECK` exige que `ACQUIRED` y `REVOKED` sean las únicas filas sin `challenge_id`.
- Índice único `(item_id, COALESCE(challenge_id, ''), transition_type, COALESCE(result_revision, 0))`: un ítem tiene a lo sumo un `ACQUIRED` y un `REVOKED`, se reserva, libera o resuelve una vez por intento, una rectificación puede gastar y devolver la carga una vez por revisión, y un reintento no escribe una fila nueva. Índice por (`account_id`, `challenge_id`) para buscar los usos de un intento, y por (`account_id`, `created_datetime`) para el historial.
- La fila se escribe en la misma transacción de la transición, con la cuenta y el ítem ya bloqueados (insert nativo `ON DUPLICATE KEY UPDATE id = id`, `Propagation.MANDATORY`). Si la transacción se revierte, la fila también. Solo lleva el trigger de INSERT, como `challenge_settlements`. Las transiciones de desafío anteriores a la tabla no tienen filas. `V20261027120000` sí agregó un `ACQUIRED` por cada ítem existente (con su `created_datetime`); un ítem ya revocado antes de esa migración no tiene su `REVOKED`.
- No reemplaza a la línea de auditoría `ITEM_CONSUMED`, que es un log: esta tabla es la fuente de verdad.

#### **ESTADOS DE UN ÍTEM** 



<!-- Start of picture text -->
ESTADOS DE UNA INSTANCIA DE ITEM<br><!-- End of picture text -->

#### **<u>Diagrama de estado</u>** 

**AVAILABLE** ⇄ **EQUIPPED** (se equipa y desequipa antes del inicio del desafío)

**EQUIPPED → RESERVED** (cuando inicia un desafío, Motor avisa para que los ítems se reserven) 

**RESERVED → CONSUMED** (se usó) 

**RESERVED → AVAILABLE** (no se usó, se libera) 

#### **Invariantes para instancias de ítem** 

- account_id debe existir en students_accounts (FK). 

- CONSUMED es terminal: ninguna fila que llegue a CONSUMED puede volver a cambiar de estado, nunca. Esto no lo garantiza el tipo de columna; tiene que estar en el código que ejecuta la transición. Excepción: la devolución de una carga de escudo, que lleva `CONSUMED → AVAILABLE` cuando se revierte el intento que la gastó (`CHARGE_RESTORED`) o cuando una rectificación de nota vuelve a aprobado (`RECTIFICATION_RESTORED`); ver 4.b.b.g y `docs/app_doc/inventory-reference.md`, 4.2. 

- CONSUMED solo se alcanza desde RESERVED . Excepción (decisión de equipo, 2026-10-23, regla provisoria): la rectificación de nota a desaprobado puede gastar la última carga de un escudo `AVAILABLE`, `EQUIPPED` o `RESERVED` por otro intento sin reservarlo (`RECTIFICATION_SPENT`), porque la reserva del intento ya se liberó al liquidarlo. Si otro intento lo tenía reservado, sale de esa reserva y ese intento sigue sin escudo (2026-11-05, ver 4.b.b.g). 

- Ninguna transición fuera de las cinco flechas del diagrama es válida: cualquier otro salto (por ejemplo, EQUIPPED `→` CONSUMED directo, sin pasar por RESERVADO ) es un error de aplicación, no un caso a tolerar en silencio. Las únicas excepciones son las de la rectificación de nota y la devolución de cargas descritas arriba (`RECTIFICATION_SPENT`, `RECTIFICATION_RESTORED`, `CHARGE_RESTORED`) y el vencimiento de un boost por tiempo que nadie reservó (`EXPIRED`, `AVAILABLE`/`EQUIPPED → CONSUMED` sin desafío ni cargas, #447 PR C; lo hace `InventoryExpirationScheduler`, también en una cuenta inactiva, y nunca toca un `RESERVED`), que son transiciones propias con su registro en `inventory_item_transitions`. 

- consumed_challenge_id IS NOT NULL ⟺ status = 'CONSUMIDO' — no puede haber una instancia consumida sin ese dato, ni el dato presente sin que el estado sea CONSUMED . 

- No puede haber una instancia con status = RESERVED sin reserved_challenge_id poblado, ni una instancia con reserved_challenge_id poblado en cualquier estado que no sea RESERVED . 

- catalog_item_id , item_name, item_effect, item_type, order_id de origen 

## **<mark>2. LEDGER DE MOVIMIENTOS</mark>** 

#### **2.a. Descripción** 

El ledger de movimientos es el registro histórico, ordenado e inmutable de todo evento que afecta el saldo (monedas y vidas) de un alumno dentro de la plataforma. No es el saldo en sí: es la secuencia completa de hechos a partir de la cual ese saldo puede reconstruirse y auditarse. 

Todo movimiento CONFIRMADO (acreditación o débito de monedas/vidas, reversión de saldo) se asienta en el Ledger y, **en la misma transacción** , actualiza **totalBalance/currentLives** en la cuenta del alumno para ese curso: SET total_balance = total_balance + 100 

**totalBalance y currentLives es un contador editable, no una relectura del historial** en cada operación por una razón de performance.  Permite tener disponibles los saldos actuales sin recalcular los ledgers en cada lectura. 

Este enfoque sostiene dos capacidades que Accounting necesita ofrecer sí o sí: 

- **Historial exportable:** cada cambio confirmado queda asentado como un evento propio en el Ledger, por lo que siempre es posible reconstruir y exportar la secuencia completa de lo que le pasó al saldo de un alumno 

- **Reversión con traza** : revertir una operación no significa borrar ni deshacer un dato existente, sino generar un movimiento nuevo que anula al anterior, dejando registro de que la reversión ocurrió, cuándo y por qué la ordenó. 

El ledger solo se limita a **asentar, con fecha y motivo, lo que otro componente del dominio ya validó y ejecutó.** 

**Qué debe tener en cuenta cualquier área que interactúa con Accounting** 

`1.` **Todo movimiento debe declarar su origen y motivo.** Ningún movimiento aparece "porque sí": cada uno explica de dónde viene (un desafío, una compra, una puja, una reversión), lo que permite auditar y justificar cualquier cambio de saldo sin tener que confiar a ciegas en un número. 

`2.` **Trazabilidad ante todo.** Cualquier discrepancia sobre un saldo se resuelve mirando la secuencia de movimientos, nunca confiando en un número aislado. Esto es crítico porque Accounting se relaciona fuertemente con Mercado (compras, subastas) y con Curso/Cohorte (matriculación, archivado). 

#### **Propuesta para mantener sincronizado el Ledger y totalBalance/currentLives** 

Como totalBalance,currentLives y totalLivesLost son editables para que estén disponibles en cada momento sin ejecutar consultas complejas, se debe garantizar su **sincronización con el Ledger** . Que sean un contador mutable en el camino caliente no exime a la plataforma de sostener el principio de que el Ledger es la fuente de verdad. Exige, en cambio, un mecanismo aparte que verifique esa correspondencia sin interferir con la performance transaccional. 

**Mecanismo propuesto:** un proceso en segundo plano ( hoy son `CoinsReconciliationJob`, que usa `BalanceReconciliationService` (implementado en `BalanceReconciliationServiceImpl`), y `LivesReconciliationJob`, que usa `LivesReconciliationService` ), corriendo a intervalos regulares (a definir, por ejemplo, diario o cada pocas horas, fuera de los picos de uso), que para cada cuenta 

#### **2.b. Tratamiento de entidades** 

Se considerarán los movimientos de monedas y vidas como flujos separados. El historial de ítems se maneja desde la tabla inventory_items. 

### **<mark>2.b.a. MOVIMIENTOS DE MONEDAS</mark>** 

Todo lo que llega al ledger de monedas entra por cuatro puertas, nunca por otra: 

1. **Un crédito directo** : cuando el alumno gana monedas por completar un desafío, sostener una racha o cumplir una misión. 

2. **Un débito confirmado** : cuando una compra o una puja de subasta se resuelve a favor de Mercado. Este movimiento no nace en el ledger: nace en el protocolo de reservas de Transacciones (Hold → Commit/Release) y el ledger solo asienta el momento exacto en que ese compromiso se vuelve definitivo. Todo lo que pasa _antes_ de ese instante — reservar, incrementar una puja, liberar una reserva perdida — es saldo en tránsito y no le pertenece al ledger. 

3. **Una reversión** : cuando una acreditación o un débito ya asentado necesita corregirse por error administrativo o disputa. La reversión no toca ni borra el asiento original: agrega uno nuevo, de signo contrario, con motivo obligatorio.

4. **Un ajuste por rectificación de nota** : cuando un profesor cambia el veredicto de un intento ya liquidado y Motor avisa cuántas monedas vale ahora (`CHALLENGE_ADJUSTMENT_CREDIT` o `CHALLENGE_ADJUSTMENT_DEBIT`, ver 4.b.b.g). Tampoco toca el asiento original: agrega uno por la diferencia.

**CASO BORDE** : El saldo de totalBalance puede ser negativo. Este estado se origina cuando se revierte un crédito ya consumido mediante holds confirmados, o cuando el ajuste de una rectificación de nota a desaprobado quita monedas que el alumno ya gastó (4.b.b.g), y representa una deuda del alumno hacia la plataforma. El ledger no impide ni corrige este estado; su responsabilidad es registrar fielmente los movimientos. (Fase 2) 

#### **INVARIANTES** 

- El asiento original nunca se edita ni se elimina: la reversión es siempre un INSERT nuevo, nunca un UPDATE / DELETE sobre el existente. 

- reversion_of_id de un asiento de reversión debe apuntar a un asiento que exista en transaction_ledgers (FK estándar dentro de la misma tabla). 

- Un mismo asiento original no puede revertirse más de una vez. Necesita una restricción de unicidad sobre reversion_of_id (no nulo), para que dos reversiones concurrentes del mismo asiento no generen dos compensaciones. 

- El monto del asiento de reversión es exactamente el opuesto del original: misma magnitud, signo invertido. No se contempla reversión parcial. 

- Reversión de COIN : puede dejar total_balance negativo, y solo aplica sobre un crédito ya consumido (holds confirmados sobre ese crédito), no sobre cualquier movimiento. El otro movimiento que puede hacerlo es el ajuste de una rectificación de nota (`CHALLENGE_ADJUSTMENT_DEBIT`, 4.b.b.g), con el mismo límite: nunca por debajo de `reserved_balance`. 

- La actualización del campo cacheado ( total_balance ± amount) ocurre en la misma transacción que el INSERT del asiento: NUNCA EN UN PASO SEPARADO. 

- Idempotencia: la instrucción que dispara una reversión lleva su propio event_id / operation_id ; procesarla dos veces (reintento, entrega duplicada) no debe generar dos asientos compensatorios. 

- **●** balance_after del asiento de reversión refleja el saldo resultante de aplicarla, calculado bajo el lock de la cuenta en ese momento, no un valor precalculado fuera de la transacción. 

- El source_reference_id de un asiento COINS_REVERSAL es siempre el mismo source_reference_id del asiento que revierte ( original.getsourceReferenceId() , nunca un valor nuevo ni el id del asiento original. Esto preserva la trazabilidad: consultando el historial por sourceReferenceId , se ve la operación original y su reversión agrupadas bajo la misma referencia de negocio. 

- performed_by_actor_id / performed_by_actor_role solo poblados cuando el movement_type es una reversión (COINS_REVERSAL) o un movimiento a mano (MANUAL_GRANT_CREDIT, MANUAL_GRANT_DEBIT): los hizo una persona. Nulos en cualquier otro caso. 

- is_active siempre true en esta tabla 

- Es responsabilidad de cada dominio productor no reutilizar un mismo orderId o challengeId entre eventos de distinto tipo de negocio. 

- Una reversión de un asiento la pide el profesor, a través de Motor (`CHALLENGE_REVERSED`), para el asiento de un intento liquidado; queda la opción de que la pida un ADMIN (pedido directo, apagado). 

#### **coins_ledgers** 

|Campo|Tipo|Key / Constraint|
|---|---|---|
|id|CHAR(36)|PK|
|account_id|CHAR(36)|NOT NULL, FK→ student_accounts.id|
|amount|DECIMAL(12,2)|NOT NULL**con signo**(positivo créditos,<br>negativo débitos).|
|balance_after|DECIMAL(12,2)|NOT NULL|
|movement_type|ENUM|NOT NULL, CHECK IN<br>ENUM: CHALLENGE_CREDIT,<br>DIRECT_PURCHASE_DEBIT,<br>AUCTION_WIN_DEBIT, COINS_REVERSAL,<br>CHEST_REWARD_CREDIT,<br>COLLECTIVE_PURCHASE_DEBIT,<br>COLLECTIVE_FORFEIT_DEBIT,<br>CHALLENGE_ADJUSTMENT_CREDIT,<br>CHALLENGE_ADJUSTMENT_DEBIT,<br>MANUAL_GRANT_CREDIT,<br>MANUAL_GRANT_DEBIT,<br>AUCTION_LOSING_BID_DEBIT,<br>CHEST_COIN_PRIZE_CREDIT,<br>CASINO_BUY_IN_DEBIT,<br>CASINO_PAYOUT_CREDIT|
|source_reference_id|CHAR(36)|NOT NULL → identifica de dónde viene el<br>movimiento (acreditación o transacción). Es<br>el**orderId**o el**challengeId**|
|reversion_of_id|CHAR(36)|NULL, FK→coins_ledgers(id), UNIQUE|
|performed_by_actor_id|CHAR(36)|NULL — solo poblado cuando<br>movement_type=COINS_REVERSAL,<br>MANUAL_GRANT_CREDIT o MANUAL_GRANT_DEBIT|
|performed_by_actor_role|ENUM|ENUM: ADMIN, GESTOR, PROFESSOR,<br>STUDENT|
|||NULL — solo poblado cuando<br>movement_type=COINS_REVERSAL,<br>MANUAL_GRANT_CREDIT o MANUAL_GRANT_DEBIT|
|description|VARCHAR(100)|NULL|
|result_revision|INT|NULL. Revisión de la rectificación a la que pertenece un ajuste<br>(`CHALLENGE_ADJUSTMENT_CREDIT` o `_DEBIT`), 1 o más; nula en todo otro<br>movimiento y en los ajustes anteriores a `V20261107153842` (#456)|
|created_datetime|TIMESTAMP(6)|NOT NULL, DEFAULT<br>CURRENT_TIMESTAMP(6)|
|last_updated_datetime|DATETIME(6)|NOT NULL, DEFAULT<br>CURRENT_DATETIME(6)|



|deleted_datetime|DATETIME(6)|NULL|
|---|---|---|
|created_user|CHAR(36)|NOT NULL|
|is_active|BOOL|NOT NULL, siempre true|



Agregar ON DELETE RESTRICT ON UPDATE RESTRICT de forma explícita en ambas foreign keys del DDL (fk_ledger_account y fk_ledger_reversion) 

Ambas FKs usan RESTRICT explícito — nunca debe ser posible eliminar una cuenta o un asiento que tenga historial o reversiones asociadas; el intento debe fallar de forma ruidosa (error de FK), no en silencio. 

<u>Inmutabilidad reforzada a nivel BD: La capa de aplicación (repository sin método</u> update/delete) ya lo garantiza, pero como es la tabla contable más sensible del sistema, conviene blindarla también en la BD. 

**Implementado (2026-11-17, `V20261117184244__ledgers_db_immutability.sql`), en `coins_ledgers` y `lives_ledgers`:** un trigger `BEFORE UPDATE` rechaza siempre; uno `BEFORE DELETE` rechaza salvo que la conexión prenda la variable de sesión `@accounting_ledger_cleanup = 1`, que solo usan los tests de integración para limpiar (`LedgerCleanup`) y que el código de producción nunca nombra (`LedgerCleanupVariableTest`); y uno `BEFORE INSERT` exige que una reversión apunte a un asiento de su misma cuenta. En monedas se suman `chk_coins_ledgers_amount_sign` (nunca 0, créditos positivos, débitos negativos, `COINS_REVERSAL` en cualquier sentido, igual que `CoinsLedgerEntryEntity.validateSign`) y `chk_coins_ledgers_reversion_link` (`reversion_of_id` si y solo si es `COINS_REVERSAL`). Límites: la variable frena un error, no a alguien con acceso a la base que la prende a propósito; y `TRUNCATE` y `DROP TABLE` no disparan el trigger de `DELETE`, así que frenarlos depende de los permisos del usuario de la base, no de los triggers. Antes de desplegarla en una base con datos: `runbooks/ledgers-precheck-inmutabilidad.md`. 

#### **Enum MovementType** 

- CHALLENGE_CREDIT: Crédito por desafío resuelto con éxito. 

- DIRECT_PURCHASE_DEBIT: Débito por confirmación de compra a precio fijo en Mercado. 

- AUCTION_WIN_DEBIT: Débito por adjudicación definitiva de ítem en subasta. 

- AUCTION_LOSING_BID_DEBIT: Débito de la oferta perdedora en una subasta donde pagan las ofertas perdedoras (`losing_bids_pay` de Mercado). Mercado confirma el hold del perdedor con `settlement = AUCTION_LOST` en HOLD_CONFIRM_REQUESTED (#453); mismo monto y flujo que AUCTION_WIN_DEBIT. Monto negativo, sale como BALANCE_DEBITED. 

- COLLECTIVE_PURCHASE_DEBIT: Débito del aporte de un alumno a una meta colectiva que se cumplió. Monto negativo, sale como BALANCE_DEBITED. 

- COLLECTIVE_FORFEIT_DEBIT: Débito del aporte de una meta colectiva que falló, cuando el profesor configuró que las monedas se pierden. Monto negativo, sale como BALANCE_DEBITED. 

- CHEST_COIN_PRIZE_CREDIT: Crédito de las monedas que dio un cofre comprado en la tienda de Mercado (#419). Mercado lo pide con `CHEST_REWARD_CREDIT` en `market.events` después de cobrar el cofre y no espera respuesta. Monto positivo, sale como BALANCE_CREDITED, y `source_reference_id` es el `order_id` del cofre, el mismo de su DIRECT_PURCHASE_DEBIT. Un premio por cuenta y orden (`uq_coins_ledgers_chest_coin_prize`); uno que no se puede acreditar va a `market.events.DLT`. No es CHEST_REWARD_CREDIT, el premio del minijuego del cofre (#417). Detalle en `app_doc/coins-reference.md`, 14. 

- CASINO_BUY_IN_DEBIT: Heredado (el casino de Mercado se retiró; ya no se asienta, el valor se conserva para leer asientos históricos). Débito de la entrada de un alumno a una sala del casino de Mercado (#503): la confirmación de un hold `CASINO_BUY_IN`. Monto negativo, sale como BALANCE_DEBITED, y `source_reference_id` es el `order_id` del hold. 

- CASINO_PAYOUT_CREDIT: Heredado (el casino de Mercado se retiró; ya no se asienta, el valor se conserva para leer asientos históricos). Crédito del retiro de una sesión del casino, las fichas que le quedaron al alumno (#503). Monto positivo, sale como BALANCE_CREDITED, y `source_reference_id` es el `session_id` de Mercado. Uno por cuenta y sesión (`uq_coins_ledgers_casino_payout`). 

- COINS_REVERSAL: Asiento compensatorio auditado por corrección o anulación formal. 

#### **EVENTOS DE LEDGER de MONEDAS →** los que publicamos 

Todos los créditos (independientemente de su origen) publican BALANCE_CREDITED ; todos los débitos publican BALANCE_DEBITED ; solo COINS_REVERSAL publica MOVEMENT_REVERSED . La distinción fina de origen queda disponible para el consumidor a través del campo movementType dentro del propio payload del evento, no a través de un eventType distinto por cada caso. 

#### **Mapeo movementType** **`→` eventType** 

|movementType<br>**CHALLENGE_CREDIT**|eventType publicado<br>**BALANCE_CREDITED**|
|---|---|



|**DIRECT_PURCHASE_DEBIT**|**BALANCE_DEBITED**|
|---|---|
|**AUCTION_WIN_DEBIT**||
|**AUCTION_LOSING_BID_DEBIT**||
|**COINS_REVERSAL**|**MOVEMENT_REVERSED**|



### **SERVICIOS y MÉTODOS** 

### **LedgerQueryService** 

|**Método**|**Parámetros**|**Algoritmo y Reglas de Negocio**|
|---|---|---|
|**getLedgerForAcco**<br>**unt ()**<br>Tiene que prever el<br>uso por parte del<br>ADMIN|studentId, courseId,<br>pageable<br>→<br>Page<LedgerEntryR<br>esponseDto>|**1**. Busca la cuenta por(studentId, courseId)— sin<br>lock, lectura pura.*<br>**2**. Ejecuta la consulta paginada contra<br>transaction_ledgers, con elLEFT JOINcontra sí<br>misma para resolverreversedByEntryIden la misma<br>pasada.<br>**3**. Ordena porcreatedAtdescendente por defecto.<br>**4**. Mapea cada fila aLedgerEntryResponseDto.|
|**getEntryForAccou**<br>**nt()**|ledgerEntryId||
|Se podría usar<br>cuando sea<br>necesario revisar<br>una entrada para<br>hacer una<br>reversión|||



* Si la resolución de accountId no encuentra cuenta, el controller devuelve **Page.empty()** sin invocar a **getLedgerForAccount ()** ni propagar ninguna excepción. 

### **LedgerWriteService** 

● Su única responsabilidad es tomar la foto ( balanceAfter ) y persistir el asiento. 

|**Método**|**Parámetros**|**Algoritmo y Reglas de Negocio**|
|---|---|---|
|**appendDebitEntry**<br>**()**<br>Lo invoca<br>confirmHold() al<br>confirmar una<br>compra, una<br>subasta ganada o<br>una meta colectiva,<br>y HoldSweepService<br>en el forfeit<br>colectivo.|accountId,<br>amountMagnitude,<br>type (CoinDebitType),<br>orderId,<br>description<br>→LedgerEntry|**1**. Valida que`type`no sea nulo y que`amountMagnitude`sea<br>positivo (es la magnitud: el signo lo pone este método).<br>**2**. Toma`lockById(accountId)`(`FOR UPDATE`, reentrante si<br>quien lo llama ya bloqueó la cuenta en esa transacción).<br>**3**. Toma`balanceAfter`del`totalBalance`ya<br>actualizado por el flujo que lo llama. Si ese saldo<br>es negativo, lanza`NegativeBalanceDebitException`y no<br>escribe el asiento.<br>**4**. Arma el`LedgerEntry`:`id`generado,`amount`con<br>signo negativo (`amountMagnitude.negate()`),`movementType`<br>que corresponde al`type`(`DIRECT_PURCHASE_DEBIT`,<br>`AUCTION_WIN_DEBIT`, `COLLECTIVE_PURCHASE_DEBIT` o<br>`COLLECTIVE_FORFEIT_DEBIT`),`sourceReferenceId = orderId`,<br>`reversionOfId = null`,`createdAt = now()`.<br>**5**. Delega en`recordEntry(entry)`, que persiste el<br>asiento.<br>**6**. Devuelve el asiento persistido.|
|**appendCreditEntry**<br>**()**<br>Se invoca desde<br>**applyChallenge**<br>**Credit()**|accountId, amount,<br>sourceReferenceId,<br>description<br>→LedgerEntry|**1**. Valida que`amount`sea positivo; si no, lanza`InvalidLedgerAmountException`.<br>**2**. Toma`lockById(accountId)`(`FOR UPDATE`, reentrante dentro<br>de la transacción abierta por`CoinsCreditService`).<br>**3**. Toma`balanceAfter`del`totalBalance`ya<br>actualizado por`CoinsCreditService`en ese flujo. No valida<br>el saldo: solo el importe.<br>**4**. Arma el`LedgerEntry`:`movementType =`<br>`CHALLENGE_CREDIT`(fijo),`sourceReferenceId`,<br>`reversionOfId = null`,<br>`createdAt = now()`.<br>**5**. Delega en`recordEntry(entry)`, que persiste el<br>asiento.<br>**6**. Devuelve el asiento persistido.|
|**recordEntry()**|**LedgerEntry→**<br>**LedgerEntry**|**Persistencia directa**: actúa como un componente<br>atómico y pasivo. Su función exclusiva es asentar el<br>LedgerEntrydefinitivo, delegando la lógica de cálculo y<br>validación de campos al orquestador que lo invoca.<br>1. Insertar elLedgerEntryrecibido (igual que<br>antes).<br>2. Resolver eleventTypecorrespondiente según el<br>movementTypedel asiento.<br>3. Insertar la fila correspondiente en<br>outbox_eventscon el payload armado, en la<br>**misma transacción**.|



|**Método**|**Parámetros**|**Algoritmo y Reglas de Negocio**|
|---|---|---|
|||4. Devolver elLedgerEntrypersistido (igual que<br>antes).|



**REVERSIÓN DE ASIENTOS →** se realiza por solicitud explícita del ADMIN 

**EVENTO DE SOLICITUD DE REVERSIÓN** → BackOffice 

> Nota (2026-10-08, issue #136): el handler de este comando está apagado por defecto (`app.coins.reversal-handler.enabled=false`) hasta que haya un requisito del PRD. El código se conserva.

##### **Tópico:** 

{ "event_id": "uuid", "event_type": " **COIN_LEDGER_REVERSAL_REQUESTED** ", "timestamp": "2026-09-19T22:30:00Z", "producer": "tema-12-backoffice", 

"payload": { "ledger_entry_id": "7c1e5b0a-3d2f-4c6e-9a1b-0f8d2e4a6b31", "expected_amount": 300.00, 

"description": "Compra duplicada por error de doble click", 

"actor_id": "b2f4a6c8-1d3e-4f5a-8b7c-9e0d1c2b3a4f", "actor_role": "ADMIN" } } 

`ledger_entry_id` y `actor_id` son UUID y `expected_amount` es un número. Los tres son obligatorios en el evento: si falta uno o no tiene esa forma, el mensaje se considera mal formado y va a la DLT, sin respuesta ni reintentos (`CoinReversalInboundHandler`). `description` y `actor_role` pueden faltar sin que el mensaje sea inválido: sin descripción el pedido se rechaza con `INVALID_REASON`, y sin rol, o con uno desconocido, con `NOT_AUTHORIZED`. El servicio `reverseTransaction`, en cambio, sí acepta `expectedAmount` nulo y entonces no compara el monto.

**EVENTOS DE RESPUESTA** → BackOffice. El handler contesta cada pedido con uno de estos dos eventos, que salen por el outbox y llevan en `correlation_id` el `event_id` del pedido. Los nombres y el payload son una propuesta que todavía no se probó contra un broker real (ver `coins-reference.md §7.3`).

- **COIN_LEDGER_REVERSAL_COMPLETED** → la reversión se asentó. Payload: `correlation_id`, `ledger_entry_id` (el asiento original), `reversal_entry_id` (el nuevo asiento compensatorio), `student_id`, `course_id`, `amount` (el importe compensatorio, con signo) y `total_balance` (el saldo de la cuenta después de la reversión).
- **COIN_LEDGER_REVERSAL_REJECTED** → el pedido no se pudo aplicar y no escribió nada. Payload: `correlation_id`, `ledger_entry_id`, `reason` y `message` (el texto fijo del motivo, sin ids ni importes). Motivos: `LEDGER_ENTRY_NOT_FOUND`, `ALREADY_REVERSED`, `REVERSAL_OF_REVERSAL_NOT_ALLOWED`, `INVALID_REASON` (la descripción es obligatoria y tiene hasta 100 caracteres), `EXPECTED_AMOUNT_MISMATCH`, `NOT_AUTHORIZED` (solo un ADMIN puede pedirla), `ACCOUNT_STATE_NOT_ALLOWED` (la cuenta del asiento no está activa) y `REVERSAL_BLOCKED_BY_PENDING_HOLDS` (el saldo quedaría por debajo de lo reservado por holds pendientes).

### **LedgerReversalService** 

|**Método**|**Parámetros**|**Algoritmo y Reglas de Negocio**|
|---|---|---|
|**reverseTransaction()**<br>Se separa en `LedgerReversalService` porque orquesta lock pesimista, validaciones de negocio y actualización de `totalBalance`, mientras que `LedgerWriteService` se mantiene enfocado únicamente en persistir asientos ya validados.<br><br>NOTA DE DISEÑO: este método NO valida `balance_after >= 0`. Un saldo negativo post-reversión es un estado de dominio válido (deuda del alumno por crédito ya gastado), siempre que no quede por debajo de lo reservado por holds pendientes.|ledgerEntryId,<br>actorId, actorRole,<br>reason,<br>expectedAmount<br>→LedgerEntry|**1.** No abre transacción propia: se une a la del llamador (`MANDATORY`). Quien la abre es el handler del pedido, que además se ocupa de la idempotencia y de la respuesta.<br>**2.** Valida el actor y las precondiciones del asiento y de la cuenta bajo lock pesimista (ver el orden exacto de validaciones abajo).<br>**3.** Calcula el importe compensatorio de signo contrario al del asiento original (`compensatingAmount = originalEntry.getAmount().negate()`) y el nuevo saldo (`resultingBalance = totalBalance + compensatingAmount`).<br>**4.** Construye el `LedgerEntryDraft` con `movementType = COINS_REVERSAL`, `amount = compensatingAmount`, `balanceAfter = resultingBalance`, `sourceReferenceId = original.getSourceReferenceId()`, `reversionOfId = ledgerEntryId`, `performedByActorId = actorId`, `performedByActorRole = actorRole` y `description = reason`, y delega su persistencia en `recordEntry(draft)` de `LedgerWriteService`.<br>**5.** Recién después de persistir el asiento actualiza la cuenta (`totalBalance = resultingBalance`, `saveLocked(account)`), dentro de la misma transacción del llamador.<br>**6.** Devuelve el nuevo `LedgerEntry` (el de la reversión, no el original). El commit y la liberación del lock los hace el llamador.|

**Orden real de las validaciones de `reverseTransaction`**. Cualquiera que falle rechaza el pedido y no escribe nada:

1. El actor tiene que existir y ser ADMIN (`UnauthorizedReversalActorException`). `reverseChallengeTransactions` acepta además PROFESSOR.
2. El asiento original existe (`LedgerEntryNotFoundException`).
3. Se bloquea la cuenta, que tiene que estar activa, y el asiento no puede ser a su vez una reversión (`ReversalOfReversalNotAllowedException`).
4. El asiento no tiene ya una reversión (`DuplicateReversalException`); el chequeo toma lock, y la restricción única de `reversion_of_id` queda solo como última defensa.
5. `reason` no puede estar vacío ni pasar de 100 caracteres (`InvalidReversalReasonException`).
6. Si viene `expectedAmount`, tiene que coincidir con el importe del asiento original en valor absoluto (`ExpectedAmountMismatchException`); si viene en `null`, no se compara.
7. Si hay monedas reservadas, el saldo resultante no puede quedar por debajo de ellas (`ReversalBlockedByPendingHoldsException`). Un saldo negativo sin reservas sí es válido. Solo se controla cuando la reversión quita monedas: la de un débito suma y nunca se bloquea, igual que el ajuste (#530).

Recién entonces se escribe el asiento compensatorio y después se actualiza el saldo; si el insert falla, el saldo no se toca. El commit y la liberación del lock los hace el llamador, no este método. El motivo libre (`reason`) no se publica ni se registra en la auditoría, porque puede traer datos personales: queda solo en el asiento.

**Reversión de un intento de desafío.** `LedgerReversalService` tiene otros dos métodos que usa `CHALLENGE_REVERSED` (ver 4.b.b.f). La reversión aplica las mismas reglas que `reverseTransaction`, con una diferencia: acepta también el rol PROFESSOR, que es el que informa Motor, y `reverseTransaction` nunca lo acepta. La versión de un solo asiento (`reverseChallengeTransaction`) se borró en la #490: siempre se revierte el neto del intento.

- `reverseChallengeTransactions(ledgerEntryIds, actorId, actorRole, reason)` → revierte varios asientos de una misma cuenta: el `CHALLENGE_CREDIT` de un intento y los ajustes de sus rectificaciones. Escribe un `COINS_REVERSAL` por asiento y chequea una sola vez, antes del primero, que el neto no deje el saldo por debajo de lo reservado. O se escriben todos o ninguno.
- `findChallengeAcreditations(accountId, challengeId)` → busca los asientos que acreditaron monedas a un intento (el `CHALLENGE_CREDIT` y los ajustes de sus rectificaciones; no incluye reversiones), del más viejo al más nuevo.


**Devolución de una compra confirmada sin entrega (#435).** Mercado la pide con `PURCHASE_REFUND_REQUESTED` cuando LLM no entregó una compra de Créditos de IA ya cobrada. `reversePurchaseDebit(ledgerEntryId, producer, reason)` revierte por el total el `DIRECT_PURCHASE_DEBIT` o `AUCTION_WIN_DEBIT` de la orden, con el rol `SERVICE` y el id fijo de `SystemActor`, porque no hay una persona detrás. No pasa por la regla de actor: las mismas validaciones 2 a 5 y 7, y el monto lo compara antes el caso de uso. **Reglas provisorias, a confirmar con el PO:** lo pide un servicio, y una cuenta inactiva no recibe la devolución (`requireRefundableAccount`). `findOrderEntries(accountId, orderId)` y `findReversalOf(originalId)` sirven para encontrar el débito y una devolución anterior. El caso de uso, los motivos y el contrato están en `docs/app_doc/coins-reference.md`, 13, y en el AsyncAPI.


### **<mark>2.b.b. MOVIMIENTOS DE VIDAS</mark>** 

Todo lo que llega al ledger de vidas entra por 6 puertas: 

**1.** Un crédito por superar un desafío de recuperación: cuando el alumno gana una vida: típicamente al superar el desafío de recuperación (RF-REC-04), que otorga exactamente 1, sin superar el máximo configurado. 

**2.** Un crédito por compra de vidas: se realiza por compra directa en Mercado. 

**3.** Un débito confirmado: cuando Motor informa que el estudiante no ha superado el desafío realizado, la vida reservada se pierde. 

**4.** La cantidad inicial de vidas al crear studentAccount. 

**5.** La reversión de un asiento, pedida por el profesor a través de Motor (o, en el pedido directo, apagado, por un ADMIN). Si el intento es una recuperación `LIVES` que no dejó asiento, la reversión no tiene original (ver 4.b.b.f). 

**6.** El ajuste por la rectificación de la nota de un intento ya liquidado (`CHALLENGE_RESULT_RECTIFIED`, ver 4.b.b.g): cuatro asientos, `CHALLENGE_LOSS_ADJUSTMENT_DEBIT` y `_CREDIT` (la pérdida de vida de un intento, que mueven `total_lives_lost`) y `CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT` y `_CREDIT` (la vida de una recuperación `LIVES`, que no lo mueven). Pueden tener cantidad 0. 

#### **INVARIANTES** 

- Ningún asiento se edita ni se elimina: solo INSERT , nunca UPDATE / DELETE sobre uno existente. 

- Las vidas iniciales al crear la cuenta se deben asentar. 

- account_id debe existir en student_accounts (FK, ON DELETE RESTRICT ON UPDATE RESTRICT explícito. 

- reversion_of_id apunta a un asiento existente dentro de la misma tabla ( lives_ledgers ), FK con el mismo RESTRICT explícito. Única excepción: la reversión de una recuperación `LIVES` que no dejó asiento (el alumno estaba en el máximo) no tiene original, así que `reversion_of_id` es nulo y el vínculo es el intento por `source_reference_id`; solo se permite en `LIFE_REVERSAL`, y un índice único funcional por cuenta e intento impide repetirla. 

- Un mismo asiento original no puede revertirse más de una vez: unicidad sobre reversion_of_id no nulo. 

- El quantity del asiento de reversión es el cambio efectivo de vidas: va en sentido contrario al original y no mueve más que él. Una pérdida revertida devuelve 1 vida, o 0 si la cuenta está en el máximo de PAR-12 (nunca queda por encima: las vidas tienen un tope duro que las monedas no tienen, decisión 2026-10-21); una recuperación revertida es -1. Lo calcula quien llama a `LivesLedgerEntryEntity.reversal` y la fábrica lo valida. 

- source_reference_id de un asiento de reversión hereda el mismo source_reference_id del asiento que revierte (en la reversión sin original, el `id_attempt` del intento) 

- performed_by_actor_id / performed_by_actor_role solo poblados cuando el movement_type es el de reversión — nulos en cualquier otro caso. 

- is_active siempre true en esta tabla 

- **lives_after nunca puede ser negativo. Una reversión que lo dejaría en negativo, o por debajo de reserved_lives, se rechaza con REVERSAL_BLOCKED_BY_PENDING_HOLDS y no escribe nada: no se trunca en 0.** 

- **lives_after nunca puede superar el máximo vigente de PAR-12:** ni siquiera con un crédito por compra o por recuperación; un crédito que llevaría a lives_after por encima del máximo debería **truncarse en el máximo** . Si la cuenta ya está por encima (el máximo bajó después), el crédito aplica 0; nunca se debitan vidas por una baja del máximo. 

- La actualización de current_lives en student_accounts ocurre en la misma transacción que el INSERT del asiento; nunca en paso separado (idéntico a como quedó para total_balance ). 

- Idempotencia vía event_id / operation_id : un mismo evento de liquidación o de compra no genera dos asientos. 

- total_lives_lost se incrementa en +1 en la misma transacción que un asiento con movement_type = **CHALLENGE_DEDUCT** o **CHALLENGE_LOSS_ADJUSTMENT_DEBIT**, y baja en 1 con un **CHALLENGE_LOSS_ADJUSTMENT_CREDIT** y con la reversión de una pérdida (las únicas excepciones a "nunca baja"; ver 4.b.b.f y 4.b.b.g). 

- Una reversión de un asiento la pide el profesor, a través de Motor (`CHALLENGE_REVERSED`), para el asiento de un intento liquidado; queda la opción de que la pida un ADMIN (pedido directo, apagado). 

- Lo que NO se asienta en el ledger de vidas: 

   - RELEASE del hold: la vida reservada se libera sin pérdida, el intento no la consumió. No deja rastro en el ledger, igual que un hold liberado en monedas. 

   - APPLY_SHIELD: se libera la vida y se consume el ítem escudo. Tampoco genera asiento de vida, porque el resultado neto sobre currentLives es cero. El consumo del ítem sí queda registrado, pero en inventory_items, no en el 

ledger de vidas. 

#### **lives_ledgers** 

|Campo<br>id|Tipo<br>CHAR(36)|Key / Constraint<br>PK|
|---|---|---|
|account_id|CHAR(36)|NOT NULL,FK →student_accounts.id|
|quantity|INT|NOT NULL, con signo (positivo créditos,<br>negativo débitos)|
|lives_after|INT|NOT NULL|
|movement_type|VARCHAR(40)|NOT NULL, CHECK IN (enum<br>LifeMovementType)|
|source_reference_id|CHAR(36)|NOT NULL → identifica de dónde viene el<br>movimiento (acreditación o transacción). Es<br>el**orderId**o el**challengeId**|
|reversion_of_id|CHAR(36)|NULL,FK → lives_ledgers(id), UNIQUE|
|performed_by_actor_id|CHAR(36)|NULL — solo poblado cuando<br>movement_type= LIFE_REVERSAL|
|performed_by_actor_role|ENUM|ENUM ADMIN, GESTOR, PROFESSOR,<br>STUDENT<br>NULL — solo poblado cuando<br>movement_type=LIFE_REVERSAL|
|description|VARCHAR(100)|NULL|
|result_revision|INT|NULL. Revisión de la rectificación a la que pertenece un ajuste<br>(`CHALLENGE_LOSS_ADJUSTMENT_*` o `CHALLENGE_RECOVERY_ADJUSTMENT_*`), 1 o más;<br>nula en todo otro movimiento y en los ajustes anteriores a<br>`V20261107153842` (#456)|
|created_datetime|DATETIME(6)|NOT NULL, DEFAULT<br>CURRENT_TIMESTAMP(6)|
|last_updated_datetime|DATETIME(6)|NOT NULL, DEFAULT<br>CURRENT_DATETIME(6)|
|created_user|CHAR(36)|NOT NULL|
|last_updated_user|CHAR(36)|NOT NULL|
|deleted_datetime|DATETIME(6)|NULL|
|is_active|BOOL|NOT NULL, siempre true|



#### **LifeMovementType** 

- **CHALLENGE_RECOVERY_CREDIT** → crédito por desafío de recuperación (RF-REC-04) 

- **LIFE_PURCHASE_CREDIT** → crédito por compra directa en Mercado (PAR-06) 

- **CHALLENGE_DEDUCT** → débito por desafío desaprobado 

- **LIFE_REVERSAL** → asiento compensatorio 

- **INITIAL_CREDIT** → asiento inicial 

- **CHALLENGE_LOSS_ADJUSTMENT_DEBIT** → rectificación a desaprobado sin escudo: se pierde la vida (−1, o 0 sin vidas; `totalLivesLost` +1)

- **CHALLENGE_LOSS_ADJUSTMENT_CREDIT** → rectificación a aprobado: vuelve la vida perdida, truncada en el máximo de PAR-12 (0 o +1; `totalLivesLost` −1)

- **CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT** → rectificación de una recuperación a desaprobado: se quita su vida (−1)

- **CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT** → rectificación de una recuperación a aprobado: se acredita una vida truncada en el máximo (0 o +1)

### **EVENTOS DEL LEDGER DE VIDAS** → lo que publicamos 

**Mapeo movementType** **`→` eventType** 

|movementType|eventType publicado|
|---|---|
|**CHALLENGE_RECOVERY_CREDIT**|**LIFE_CREDITED**|
|**LIFE_PURCHASE_CREDIT**|**LIFE_CREDITED**|
|**CHALLENGE_DEDUCT**|**LIFE_DEBITED**|
|**LIFE_REVERSAL**|**LIFE_MOVEMENT_REVERSED**|
|**INITIAL_CREDIT**|**LIFE_CREDITED**|
|**CHALLENGE_LOSS_ADJUSTMENT_DEBIT**|**LIFE_DEBITED**|
|**CHALLENGE_LOSS_ADJUSTMENT_CREDIT**|**LIFE_CREDITED**|
|**CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT**|**LIFE_DEBITED**|
|**CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT**|**LIFE_CREDITED**|



### **SERVICIO y MÉTODOS** 

**LivesLedgerQueryService** getLedgerForAccount(studentId, courseId, pageable) → Page<LivesLedgerEntryResponseDto> 

getEntryForAccount(ledgerEntryId) → LivesLedgerEntryResponseDto 

**LivesLedgerWriteService** 

appendDebitEntry(accountId, quantity, sourceReferenceId, description) → LivesLedgerEntry 

- equivalente a appendDebitEntry() de monedas 

- movementType fijo = CHALLENGE_DEDUCT (mismo criterio que appendCreditEntry de monedas, que ya dejó movementType fijo en vez de parámetro variable) 

appendCreditEntry(accountId, quantity, movementType, sourceReferenceId, description) → LivesLedgerEntry 

- vidas tiene tres créditos distintos: CHALLENGE_RECOVERY_CREDIT, LIFE_PURCHASE_CREDIT, INITIAL_CREDIT 

recordEntry(LivesLedgerEntry) → LivesLedgerEntry 

- idéntico en estructura a recordEntry() de monedas: inserta, resuelve 

- eventType según movementType, escribe outbox, todo en la misma transacción 

### **REVERSIÓN DE ASIENTOS DE VIDAS (ver 4.b.b.f)** 

- Asiento: `LivesLedgerWriteService.recordReversal` (`Propagation.MANDATORY`) inserta el `LIFE_REVERSAL` y publica `LIFE_MOVEMENT_REVERSED` en la misma transacción. Solo asienta: quien lo llama bloquea la cuenta, comprueba con `findReversalOfForUpdate` que el original no se revirtió y actualiza `currentLives` y `totalLivesLost`, en READ COMMITTED (el `FOR UPDATE` sobre una reversión que todavía no existe toma un gap lock en REPEATABLE READ). 
- Cantidad: el cambio efectivo de vidas, con signo, no el opuesto exacto del original. Una pérdida revertida devuelve 1 vida, o 0 si la cuenta ya está en el máximo de PAR-12 (nunca por encima); una recuperación revertida quita 1 vida entera. `reversal` rechaza una cantidad que mueva más que el original o en su mismo sentido. 
- La pide la reversión de un intento ya liquidado (`CHALLENGE_REVERSED` de Motor); el diseño completo está en 4.b.b.f. 

## **<mark>3. CONSULTAS</mark>** 

Regla de arquitectura: "El API Gateway es la única puerta de entrada HTTP al microservicio" y "Ningún servicio debe acceder directamente a la base de Accounting. Las comunicaciones sincrónicas pasan por el API Gateway y los hechos consumados se comunican mediante eventos." 

Las consultas sìncronas serán REST, vía APIGATEWAY. Requieren disponer de endpoints en cada caso. 

#### **Contratos REST de consulta** 

Todos los endpoints tendrán como base “/api/accounting” el cual se establecerá como propiedad de configuración en el archivo de application.properties de esta manera: 

### **app.api.private-path=/api/accounting** 

Se utilizará únicamente el “private-path” debido a que el microservicio Accounting no tendrá ningún endpoint público dentro del sistema, y se mantiene la palabra private en caso de una modificación futura. 

#### **ENDPOINTS PROPUESTOS** 

> **JSON en snake_case (2026-10-05):** los cuerpos HTTP migrados viajan en snake_case (ver `CLAUDE.md`, "Normas de la cátedra — Backend"). Los ejemplos de esta sección que corresponden a esos endpoints ya están convertidos. Desde el 2026-10-11 no queda ningún cuerpo HTTP en camelCase: `equip-summary`, `lives-availability`, `public-detail`, el ranking masivo y las consultas de un hold de monedas y de un life hold también viajan en snake_case (Roadmap y Mercado ya leen las dos formas). En el texto, los nombres en camelCase nombran el campo Java. La reserva de desafío viaja solo en snake_case (ver 4.b.b.b). Los eventos de Kafka también viajan en snake_case desde el 2026-10-11 (`contratos-kafka` v8, issue #219): Accounting publica y lee solo snake_case, sin alias (ver `CLAUDE.md`, "Mensajería"). En el texto de este documento, un nombre en camelCase (`eventId`, `activeItem`) nombra el campo Java; en el cable es su forma snake_case.

#### **Para perfil del estudiante:** 

**GET /api/accounting/courses/{courseId}/accounts/me  →** muestra el estado general de su studentAccount. 

studentId resuelto por X-User-Id , nunca por parámetro — evita ID spoofing. 

**GET /api/accounting/courses/{courseId}/accounts/{studentId}** → para ADMIN, PROFESSOR 

##### **StudentAccountResponseDto** 

{ "available_balance": 1100.00, → calculado "total_balance": 1200.00, "reserved_balance": 100.00 "current_lives": 2, "max_lives": 3, "reserved_lives": 1, "total_lives_lost": 3, "is_active": true } 

En `GET /accounts/me`, Accounting confirma primero con Cursos que el alumno pertenece a la cohorte mediante una llamada de servicio a membership. Si no pertenece, o el id de cohorte no es un UUID, responde 403 `ACCESS_FORBIDDEN`. Si Cursos no responde, devuelve 503 `DEPENDENCY_UNAVAILABLE`. Con la autorización concedida, si la cuenta todavía no existe responde 404 `ACCOUNT_NOT_YET_PROVISIONED`; si existe pero está inactiva responde 409 `ACCOUNT_INACTIVE`, sin devolver saldos ni vidas. La cuenta activa responde 200. Por este orden, luego de una baja completa que revoca la pertenencia en Cursos prevalece el 403; el 409 cubre el intervalo en que Cursos aún autoriza al alumno. `ACCOUNT_NOT_FOUND` queda para la consulta de staff `GET /accounts/{studentId}`. Una cuenta existente con monedas y vidas en 0 se devuelve normalmente; sus valores en 0 no indican que esté en proceso de creación. `ACCOUNT_NOT_YET_PROVISIONED` puede persistir si el evento de alta no se publica o no se procesa (por una falla del bus, un consumidor apagado o un evento en DLT), o si se crea una matrícula sin evento; no garantiza que la cuenta aparezca sin intervención.

**GET /api/accounting/courses/{courseId}/accounts/me/coin-holds** → El propio alumno consultando sus holds de monedas activos (compras directas y pujas de subasta). studentId resuelto por X-User-Id 

**GET /api/accounting/courses/{courseId}/accounts/{studentId}/coin-holds** → ADMIN 

**ActiveCoinsHoldsDTO** { "active_holds": [ { "hold_id": "h-9f21", "order_id": "ord-1123", "order_type": "AUCTION_BID", "amount": 1800.00, "expires_at": "2026-09-06T15:00:00Z" } ] } 

##### **GET** 

**/api/accounting/courses/{courseId}/accounts/me/coins-movements?page=0&size=20& from=&to=** → muestra historial de movimiento de las monedas al alumno 

##### **GET** 

**/api/accounting/courses/{courseId}/accounts/{studentId}/coins-movements?page=0&s ize=20&from=&to=** → ADMIN 

Paginado obligatorio ( Pageable / Page<> ), orden fijo createdDatetime DESC sin que el cliente lo pueda cambiar, apoyado en índice compuesto (account_id, created_at) 

> Tamaño de página del historial de monedas (`LedgerHistoryQuery`): `page` arranca en 0 y no puede ser negativo; `size` vale **20** si el cliente no lo manda, va de **1 a 100** y un valor fuera de ese rango se rechaza (no se recorta). Si `from` y `to` vienen juntos, `from` tiene que ser anterior a `to`.

**CoinLedgerEntryResponseDto** 

{ "content": [ { "id": "le-3301", "amount": 100.00, "balance_after": 1100.00, "movement_type": "CHALLENGE_CREDIT", "source_reference_id": "chl-450", "description": null, "created_datetime": "2026-09-19T20:22:00Z", "reversion_of_id": null, "reversed_by_entry_id": null } ], "page": 0, "size": 20, "total_elements": 47, "total_pages": 3 } 

##### **GET** 

**/api/accounting/courses/{courseId}/coins-reconciliation?batchSize=200** → ADMIN. Conciliación de monedas de toda la cohorte, con cuentas activas e inactivas: compara el `totalBalance` de cada cuenta con la suma de los importes firmados de su ledger. Solo lectura: una diferencia se informa, nunca se corrige. `batchSize` son las cuentas por lote; vale 200 si no se manda y va de 1 a 500. Es el mismo cálculo que corre el job diario `CoinsReconciliationJob`.

**CohortReconciliationReport** { "course_cohort_id": "…", "results": [ { "account_id": "uuid", "student_id": "…", "course_cohort_id": "…", "observed_balance": 80859.00, "reconstructed_balance": 80859.00, "difference": 0.00, "checked_at": "2026-10-27T04:29:38Z" } ], "failures": [ { "account_id": "uuid", "code": "ACCOUNTING_RECONCILIATION_FAILED", "reason": "…" } ], "checked_at": "2026-10-27T04:29:38Z" } 

`difference` es observado menos reconstruido: 0 significa consistente. `failures` lista las cuentas que no se pudieron verificar, con un motivo técnico corto. La conciliación de vidas tiene su propio endpoint.

##### **GET** 

**/api/accounting/courses/{courseId}/accounts/me/lives-movements?page=0&size=20&f rom=&to=** → muestra historial de movimiento de las vidas 

**GET/api/accounting/courses/{courseId}/accounts/{studentId}/lives-movements?page= 0&size=20&from=&to= →** ADMIN consulta el historial de vidas 

**LiveLedgerEntryResponseDto** 

{ "content": [ { "id": "lle-1102", "quantity": -1, "lives_after": 2, "movement_type": "CHALLENGE_DEDUCT", "source_reference_id": "chl-450", "description": null, "created_datetime": "2026-09-15T14:20:00Z", "reversion_of_id": null, "reversed_by_entry_id": null } ], "page": 0, "size": 20, 

"total_elements": 12, "total_pages": 1 } 

**GET /api/accounting/courses/{courseId}/accounts/me/items** → estudiante consulta su inventario de ítems 

**GET /api/accounting/courses/{courseId}/accounts/{studentId}/items →** ADMIN consulta inventario de ítems de un estudiante 

Las dos rutas listan los ítems en cualquier estado menos `REVOKED`. Con `status` (opcional y repetible: `?status=AVAILABLE&status=EQUIPPED`, o separado por comas) listan solo esos estados, para que el front no reciba los `CONSUMED` que no muestra (plan de paginación del servidor, P1). Valores aceptados: `AVAILABLE`, `EQUIPPED`, `RESERVED` y `CONSUMED`; cualquier otro, también `REVOKED`, es 400 `INVALID_QUERY` con `status` en `errors`. Sin `status`, la respuesta es la de siempre. No se pagina: la mochila necesita todas las unidades libres. `equip-summary` no tiene el filtro.

**InventoryItemResponseDto** 

{ "items": [ { "item_instance_id": "item-901", "catalog_item_id": "42", "item_name": "Escudo", "item_type": "SHIELD", "item_effect": "ABSORB_FAILURE", "applicable_challenge_scope": "PRACTICAL_ONLY", "status": "EQUIPPED", "created_datetime": "2026-09-10T09:00:00Z", "max_charges": 2, "remaining_uses": 2, "duration_minutes": null, "equipped_row": "PRACTICAL", "icon_shape": 3, "icon_variant": "azure", "expires_at": null } ] } 

`max_charges` es el tope de usos con el que nació la instancia y `remaining_uses` los que le quedan (`CONSUMED` exige `remaining_uses = 0`). Los dos vienen `null` en un boost por tiempo (#447), que no tiene cargas e informa en cambio `duration_minutes` y `expires_at`. `expires_at` nace `null` (no activado todavía) y se fija como `ahora + duration_minutes` en el primer equipar (`EQUIPPED`). Una vez activado, el reloj nunca se pausa ni reinicia (desequipar, mover o reservar mantienen `expires_at`). `expires_at` y `duration_minutes` son `null` en un ítem con cargas. `icon_shape` e `icon_variant` son la forma y el color del ícono que el profesor eligió en Mercado para la oferta (tpi-accounting#390): se guardan al acreditar la unidad y no cambian si después se edita la oferta. Vienen `null` en los ítems acreditados antes de ese cambio o cuando Mercado no los manda. Los devuelven las dos rutas, la del alumno (`/me/items`) y la del ADMIN (`/{studentId}/items`).

`catalog_item_id` es la oferta de Mercado de la que sale la instancia, `item_effect` lo que hace el ítem (`ABSORB_FAILURE`, `BOOST_XP`, `BOOST_COINS`, `EXTRA_LIFE`) y `applicable_challenge_scope` a qué desafíos aplica (`ALL`, `THEORETICAL_ONLY` o `PRACTICAL_ONLY`). El alcance es obligatorio (2026-11-07): todo ítem es `ALL`, `PRACTICAL_ONLY` o `THEORETICAL_ONLY`, y la columna es `NOT NULL` (`V20261108003100` pasó a `ALL` los que tenían `NULL`). `usable_in_exams` (tpi-market#352, 2026-11-06) dice si además entra en un examen: `true` es "también en exámenes", nunca "solo en exámenes". Reemplaza al viejo alcance `NO_EXAMS`, que se eliminó. El front lo usa para saber si un ítem es general o de un tipo de desafío. 

**GET /api/accounting/courses/{courseId}/accounts/me/items-movements** (STUDENT) y **.../{studentId}/items-movements** (ADMIN) → historial de movimientos de ítems (el ledger de ítems, `inventory_item_transitions`): compra (`ACQUIRED`), cargas gastadas y devueltas, y revocación (`REVOKED`). Misma forma que `coins-movements` y `lives-movements`. Detalle en `docs/app_doc/inventory-reference.md`, 4.7.

**GET /api/accounting/courses/{courseId}/accounts/{studentId}/items-history** → solo el ADMIN puede acceder al historial de ítems del estudiante 

Con @RolesAllowed("ROLE_ADMIN") 

##### **ItemHistoryResponseDTO** 

{ "content": [ { "item_instance_id": "item-901", "item_name": "Escudo", "item_type": "SHIELD", "status": "CONSUMED", "order_id": "ord-2305", "consumed_challenge_id": "chl-450", "consumed_datetime": "2026-09-19T20:22:05Z", "created_datetime": "2026-09-10T09:00:00Z" } ], "page": 0, "size": 20, "total_elements": 8, "total_pages": 1 } 

#### **Autorización por curso para endpoints de PROFESSOR** 

El Gateway valida que quien envía la solicitud es quien dice ser. No resuelve si un profesor 

dicta un curso puntual: eso es responsabilidad nuestra, con los datos que estos headers por sí solos no alcanzan a darnos. 

Accounting sabe que quien pregunta es un profesor real, pero no sabe si dicta _este_ curso. Hace falta pedirle a Cursos un endpoint de consulta ( GET studentId o equivalente) al que le mandemos courseId + el studentId / X-User-Id del profesor, y que responda si esa matrícula/vínculo corresponde al mismo curso del profesor que hace la solicitud — con un booleano alcanza, no necesitamos el resto de los datos del alumno. 

**Esta validación aplica a GET .../accounts/{studentId} (el estado actual de la cuenta) y al resumen económico de la cohorte (GET .../courses/{courseId}/economy/summary y /timeline, ver "Resumen económico por cohorte") — los únicos endpoints a los que PROFESSOR tiene acceso.** 

**COMUNICACIÓN CON OTROS SERVICIOS** : se resuelve mediante un token interno. 



<!-- Start of picture text -->
X-Service-Id —_— the sub (client id)<br>X-Service-Scopes —_— roles( MS ) first, then scopes<br><!-- End of picture text -->

**ENDPOINTS PARA BACKOFFICE** <mark>→ Fase 2</mark> 

#### **Resumen económico por cohorte (tpi-accounting#373, 2026-10-23)**

Lo pide Backoffice para el dashboard docente (referencia A1 de tpi-backoffice#244). Solo agregados: nunca devuelve un `studentId`. Rol: `ADMIN`, o `PROFESSOR`/`GESTOR` asignados a la cohorte según Cursos (`CourseAccessScope.TEACHING`, la misma regla que `GET .../accounts/{studentId}`). Flag: `app.accounts.queries-enabled`, como el resto de las consultas de cuenta; apagado, la ruta no existe (404). Cada consulta deja la línea `COURSE_ECONOMY_QUERY`.

- `GET .../courses/{courseId}/economy/summary?from&to` → `course_id`, `generated_at`, `from`, `to`, `status`, `accounts`, `coins`, `lives`, `items`.
- `GET .../courses/{courseId}/economy/timeline?granularity=day|week|month&from&to` → lo mismo por período, en `points` (`period`, `coins_earned`, `coins_spent`, `lives_lost`), del más viejo al más nuevo. `week` es la semana ISO (`2026-W43`) y es el valor por defecto. Los períodos sin movimientos entre el primero y el último van con ceros: un período sin movimientos es un cero real.

Reglas de cálculo (decididas al tomar la issue):

- `earned` también incluye las monedas movidas a mano (`MANUAL_GRANT_CREDIT` y `MANUAL_GRANT_DEBIT`, con su signo; ver `app_doc/coins-reference.md`, 12).
- `earned`: lo que valen los desafíos, `CHALLENGE_CREDIT` más los dos ajustes por nota rectificada (`CHALLENGE_ADJUSTMENT_CREDIT` suma y `CHALLENGE_ADJUSTMENT_DEBIT` resta: corrige lo ganado, no es un gasto), más las recompensas del cofre (`CHEST_REWARD_CREDIT` del minijuego y `CHEST_COIN_PRIZE_CREDIT` de la tienda) y el retiro del casino heredado (`CASINO_PAYOUT_CREDIT`, solo asientos históricos), menos sus reversiones. `CourseEconomyMovementClassificationTest` falla si aparece un tipo de movimiento que no está ni en `earned` ni en `spent`. `spent`: los débitos de Mercado (`DIRECT_PURCHASE_DEBIT`, `AUCTION_WIN_DEBIT`, `COLLECTIVE_PURCHASE_DEBIT`, `COLLECTIVE_FORFEIT_DEBIT`), la oferta perdedora (`AUCTION_LOSING_BID_DEBIT`) y la entrada al casino (`CASINO_BUY_IN_DEBIT`) menos sus reversiones, en positivo. Una `COINS_REVERSAL` cuenta del lado del asiento que revierte y en su propia fecha.
- **Las monedas reservadas no cuentan como gastadas:** un hold `PENDING` se puede liberar y recién `confirmHold` asienta el débito. Van aparte, en `reserved`.
- `in_circulation` = suma de `total_balance`, y sin ventana es igual a `earned − spent` (la misma base que la conciliación de monedas). El saldo disponible del curso es `in_circulation − reserved`.
- `from`/`to` (ISO-8601 con zona, `from` incluido y `to` excluido, como los historiales) acotan solo lo que sale del ledger: `earned`, `spent` y `lost_total`. `in_circulation`, `reserved`, los promedios, `students_without_lives` e `items` son la foto de ahora.
- `items` (pantalla Movimientos del docente, 2026-11-01): las instancias de ítems de las cuentas **activas**, contadas por su estado actual (`available`, `equipped`, `reserved`, `consumed`, `revoked`; un boost por tiempo vencido cuenta como `consumed`). No es un movimiento del período: el front lo muestra como "hoy".
- `lost_total`: las pérdidas (`CHALLENGE_DEDUCT` y `CHALLENGE_LOSS_ADJUSTMENT_DEBIT` de una nota rectificada a desaprobado) menos las que se deshacen (`CHALLENGE_LOSS_ADJUSTMENT_CREDIT` y la reversión de una pérdida), con la regla de la conciliación de vidas: cada una cuenta 1, nunca la cantidad del asiento, que vale 0 en el máximo o sin vidas. Los ajustes de una recuperación (`CHALLENGE_RECOVERY_ADJUSTMENT_*`) no son pérdidas. `CourseEconomyMovementClassificationTest` falla si aparece un tipo de movimiento de monedas o de vidas sin clasificar.
- **Cuentas inactivas:** sus movimientos entran en los totales (para que cuadren con el ledger) y se informan en `accounts.total`; los promedios y `students_without_lives` usan solo las activas (`accounts.active`).
- `status`: `NO_DATA` si la cohorte no tiene cuentas (o, en la serie, si la ventana no tiene movimientos); si no, `AVAILABLE`. Sin cuentas activas los promedios van `null`, nunca `0`.
- Los días se cuentan en UTC, el huso de la sesión de MySQL: monedas guarda un `Instant` y vidas un `LocalDateTime` del reloj de la JVM, y los dos pasan por la sesión en UTC al escribirse, así que un movimiento cerca de la medianoche cae el mismo día en los dos (`bothLedgersCountTheDayInUtcAroundMidnight`).
- **Una sola foto por respuesta:** la autorización contra Cursos corre sin transacción y después todas las lecturas de la respuesta van en una transacción de solo lectura en REPEATABLE READ, así que `earned`, `spent` e `in_circulation` (y, en la serie, monedas y vidas) salen del mismo instante aunque haya escrituras en curso.
- **Relleno de la serie:** solo entre el primer y el último período con movimientos, no sobre todo `from..to`; los bordes los completa quien la muestra. La cantidad de puntos depende de los datos de la cohorte, no del rango pedido.

Pendiente de acordar con Backoffice en la #373 (review de la PR #386):

- **Muestra mínima (regla 9 de la issue):** PAR-18 existe en Backoffice como el umbral mínimo de respuestas anónimas de las encuestas; falta decidir si también es la muestra mínima de este resumen (promedios en `null` con `INSUFFICIENT_SAMPLE`). Hoy no se aplica. No expone nada nuevo: quien pasa la capa 2 ya puede leer cada cuenta de la cohorte con `GET .../accounts/{studentId}`.
- **Forma de la serie:** el A1 la pide como un array suelto; acá es un objeto con `points`, para llevar `course_id`, `generated_at` y `status` como el resumen.
- **Base de la igualdad:** el criterio 1 dice `earned − spent = Σ available_balance`; acá es `Σ total_balance` (`in_circulation`), la base de la conciliación, y el disponible es `in_circulation − reserved`.
- **Organización (`X-Organization-Id`):** el Gateway ya lo manda (tpi-api-gateway#68, mergeada el 2026-10-28) y Accounting lo adopta en tpi-accounting#352; el resumen se acota a la organización del pedido, además de la cohorte.


#### **Movimientos de una cohorte (pantalla Movimientos del docente, 2026-11-01)**

Lo pide la pantalla "Mercado › Movimientos" del docente, que reemplaza a la pestaña Análisis de Mercado (Mercado dio el OK). Es de **solo lectura**: el docente ve cada asiento, cuándo, por qué y de qué desafío fue, pero no corrige nada desde ahí (una reversión sigue siendo `CHALLENGE_REVERSED` por Motor, y la reversión directa de monedas sigue apagada).

- `GET .../courses/{courseId}/economy/movements?page&size&from&to&resource&movement_type&student_id` → `content`, `page`, `size`, `total_elements`, `total_pages`. Cada fila: `resource` (`COINS`, `LIVES` o `ITEMS`), `student_id` y **la misma entrada que devuelve el historial de ese alumno**: `coins` (`LedgerEntryView`), `lives` (`LivesLedgerEntryView`) o `item` (`ItemMovementEntryResponse`), una sola, la del `resource`. Así el front la lee con el mismo mapeo que la vista del alumno. `requested_by_role` (`PROFESSOR` o `ADMIN`) va en una reversión (`COINS_REVERSAL`, `LIFE_REVERSAL`) y en un movimiento a mano (`MANUAL_GRANT_CREDIT`, `MANUAL_GRANT_DEBIT`), que además trae `requested_by`, el UUID de la persona; el motivo es la `description` del asiento, como en el historial del alumno.
- Rol y flag: los mismos que el resumen (`accounting.cohort-economy.read`, legado `ADMIN`/`PROFESSOR`/`GESTOR`, asignación en la cohorte según Cursos, `app.accounts.queries-enabled`). Decisión del 2026-11-01: se reusa ese permiso y no se crea uno nuevo. Deja la línea `COURSE_ECONOMY_QUERY` con `view = MOVEMENTS`.
- Orden fijo: `created_datetime` descendente y, a igual fecha, `id` descendente, como los historiales. Las tres tablas guardan la fecha en UTC (sesión UTC), así que un solo orden y una sola ventana sirven para todas.
- Ítems: los mismos tipos que el historial de ítems del alumno (compra, carga gastada o devuelta, revocación, ajustes de rectificación); las reservas, las liberaciones y los cierres que no gastaron carga no son movimientos.
- Filtros, todos opcionales y repetibles, que se suman: `resource`; `movement_type` (cualquier tipo de monedas, de vidas o de ítems; un ledger sin ninguno de los tipos pedidos no se lee); `student_id` (hasta 100: el front manda los alumnos que coinciden con la búsqueda por nombre). Un valor desconocido es 400 `INVALID_QUERY` con el parámetro; página, tamaño (máximo 100) y ventana se validan como en los historiales.
- Cuentas inactivas: sus movimientos se listan (son parte del historial de la cohorte).
- Implementación (`JpaCourseMovementsRepository`): un `UNION ALL` nativo elige la página (ledger, id y alumno) y cada ledger carga sus filas por id con el mapeo de su historial; la página y su total se leen en la misma foto de solo lectura. Nunca suma montos ni mezcla cohortes, y respeta la organización del pedido.
- **Por transacción (`group=transaction`, tpi-accounting#456, decisiones del 2026-11-07).** Cada fila trae `transaction_ref`: la fase de su tipo (`TransactionPhase`: `order`, `attempt`, `fix`, `undo`), la orden o el intento en minúsculas y, en una rectificación, su revisión (`result_revision`, `V20261107153842`): `order:<orden>`, `attempt:<intento>`, `fix:<intento>:<revisión>`, `undo:<orden o intento>`. Un asiento que no se une con nada (`INITIAL_CREDIT`, los movimientos a mano, el premio del minijuego del cofre, una rectificación sin referencia) lo trae en `null`. Una transacción es `(student_id, transaction_ref)`: la cuenta entra en la clave porque el `goal_ref` de una meta colectiva lo comparten los alumnos que aportaron. La referencia de un ítem comprado o revocado es la orden del ítem; la de los demás movimientos de ítems, el intento. Con `group=transaction`:
  - `page`, `size`, `total_elements` y `total_pages` cuentan transacciones, y una transacción nunca se parte entre dos páginas.
  - La transacción toma la fecha de su **primera parte**, que decide la ventana y el orden (de la más nueva a la más vieja, y a igual fecha por cuenta y clave). Una compra de Mercado son dos transacciones de base unidas por Kafka (ítem primero y cobro después en una compra directa; cobro primero y vida o ítem después en una compra de vida, subasta o meta), así que su segunda parte puede caer fuera del período: la transacción viene completa igual, y nunca aparece en dos períodos.
  - Una transacción se lista si alguna de sus partes cumple los filtros (también `requested_by`: una reversión pedida por esa persona trae su transacción entera, con las cargas devueltas, que no tienen persona), y viene con todas sus partes, contiguas y de la más nueva a la más vieja.
  - Costo asumido: para fechar por la primera parte se lee todo el historial de la cohorte y no solo la ventana.
  - Sin el parámetro la respuesta es la de siempre, más `transaction_ref`. Un valor distinto de `transaction` es 400 `INVALID_QUERY` con `group`. Las rectificaciones anteriores a `V20261107153842` no tienen revisión y quedan juntas como `fix:<intento>`.

#### **Resumen económico de la organización (tpi-accounting#374, 2026-10-24; por organización desde el 2026-10-24, tpi-accounting#352)**

Lo pide Backoffice para el dashboard global (referencia A2 de tpi-backoffice#244). `GET .../economy/summary?from&to` → `generated_at`, `from`, `to`, `status`, `cohorts` (`with_accounts`), `accounts`, `coins`, `lives`: los mismos bloques y las mismas reglas de cálculo que el resumen por cohorte, sumados sobre las cohortes de la organización del pedido (`OrganizationContext`): no hay un total de toda la plataforma. No lleva `course_id` ni ningún id. Mismo flag (`app.accounts.queries-enabled`), misma foto única por respuesta y línea de auditoría `PLATFORM_ECONOMY_QUERY`.

- **Solo `ADMIN`** de la organización del pedido (capa 1 y `AccountAuthorizationService.authorizePlatformAdmin`, sin consultar a Cursos). La issue pide también `GESTOR`, pero en Accounting un `GESTOR` solo lee las cohortes donde Cursos confirma su asignación (ver `docs/account-security.md`), y un total de todas no tiene cohorte que confirmar. Un `GESTOR` ve sus cohortes con el resumen por cohorte.
- **Suma exacta:** `earned`, `spent`, `in_circulation`, `reserved`, `lost_total`, `students_without_lives` y los conteos de `accounts` son la suma de los resúmenes por cohorte con la misma ventana (`thePlatformTotalsAreTheExactSumOfEveryCohort`). Los promedios no: se calculan sobre todas las cuentas activas de la plataforma (un promedio de promedios pesaría igual una cohorte de 5 que una de 200).
- `cohorts.with_accounts`: cohortes con al menos una cuenta, activa o no (una cohorte archivada entra, porque sus movimientos están en los totales).
- `status`: `NO_DATA` si ninguna cohorte tiene cuentas.
- **Es una operación legítima que suma cohortes:** como el archivado o el ranking, no es "la cuenta de un alumno". Suma todas las cuentas de su organización, pero nunca devuelve un valor por alumno ni por cohorte.
- Muestra mínima (PAR-18): el mismo pendiente que el resumen por cohorte. Con todas las cohortes de la organización la muestra casi nunca es chica. La organización sale del `OrganizationContext` que abre el filtro con el `X-Organization-Id` del Gateway, y una persona sin organización no llega al endpoint (404 de ruta inexistente).

#### **ENDPOINTS PARA ROADMAP** 

**GET /api/accounting/courses/{courseId}/accounts/{studentId}/equip-summary** → para mostrar vidas, saldo e ítems 

**Actualización (2026-09-25, acordado con Roadmap):** suma `availableBalance` y los campos de ítem que ya usa `nueva-entidad` (`catalogItemId`, `itemEffect`, `applicableChallengeScope`, `maxCharges`, `remainingUses`), antes ausentes acá. Se mantiene el nombre `EquipSummaryResponseDTO` — no se adopta el nombre `StudentAccountResponse` de la propuesta de Roadmap porque ya existe un `StudentAccountResponseDto` distinto (línea 623) para `GET .../accounts/{studentId}`, y usar el mismo nombre para dos formas distintas sería confuso. 

**EquipSummaryResponseDTO** 

(En snake_case desde el 2026-10-11: Roadmap y Mercado ya leen las dos formas. **Implementado (2026-10-07):** el código devuelve todos los campos del ejemplo.)

- `availableBalance`: saldo total menos reservado de la cuenta, calculado al armar la respuesta. No se guarda ni se recorta: puede ser cero o negativo. Nunca es nulo.
- `applicableChallengeScope`: `null` cuando el ítem no tiene restricción (hoy todos; Mercado recién va a empezar a mandarlo, solo en escudos). Viaja como `null` explícito, no como clave ausente.
- En un ítem con cargas, `maxCharges` es mayor que 0 y `remainingUses` mayor o igual que 0 (restricciones de `inventory_items`). Un boost por tiempo (#447) no tiene cargas: en `GET .../inventory` viajan `max_charges` y `remaining_uses` en `null` y se suma `expires_at` (en la base la columna es `expires_datetime`). `equip-summary` **omite** los ítems por tiempo (también desde la PR B, hasta que Roadmap acepte cargas nulas), porque Roadmap rechaza el resumen entero si un ítem trae cargas nulas (`HttpInventoryClient` de tpi-roadmap: `valid()` exige `maxCharges` y `remainingUses` no nulos).
- `itemType` e `itemEffect` son los de `inventory_items`, tal como los emite Mercado (`ItemType` y `effectCodeFor`, leídos en su `develop` el 2026-10-18): `SHIELD`→`ABSORB_FAILURE`, `BOOST_XP`→`BOOST_XP`, `BOOST_COINS`→`BOOST_COINS` y `LIFE`→`EXTRA_LIFE`. Accounting los guarda como texto, sin catálogo. El cliente de Roadmap los lee como texto libre, así que un valor nuevo no lo rompe.

{ "current_lives": 2, "reserved_lives": 0, "available_balance": 850.00, "items": [ { "item_instance_id": "item-901", "catalog_item_id": "SHIELD-001", "item_name": "Escudo", "item_type": "SHIELD", "item_effect": "ABSORB_FAILURE", "applicable_challenge_scope": "ALL", "status": "EQUIPPED", "max_charges": 2, "remaining_uses": 2, "equipped_row": "PRACTICAL" }, { "item_instance_id": "item-902", "catalog_item_id": "BOOST-007", "item_name": "Multiplicador de XP", "item_type": "BOOST_XP", "item_effect": "BOOST_XP", "applicable_challenge_scope": null, "status": "AVAILABLE", "max_charges": 3, "remaining_uses": 3, "equipped_row": null } ] 

} 

`equip-summary` no devuelve `icon_shape` ni `icon_variant` (tpi-accounting#390): se suman si Roadmap los necesita.

**GET /api/accounting/courses/{courseId}/accounts?page=0&size=500** → página de cuentas activas del curso, solo totalLivesLost / neverLostALife, para el algoritmo de RANKING. Los parámetros son opcionales: `page=0` y `size=500` por defecto; `size` admite de 1 a 1000. El consumidor debe recorrer las páginas hasta `has_next=false`.

##### **RankingAccountSummaryResponseDto** 

{ "content": [ { "student_id": "stu-8821", "total_lives_lost": 0, "never_lost_a_life": true },
  { "student_id": "stu-7734", "total_lives_lost": 3, "never_lost_a_life": false } ],
  "page": 0, "size": 500, "has_next": false }

**Performance (G12-HU14 T03, actualizado en Sprint 3):** una consulta por página (`WHERE course_cohort_id = ? AND is_active = TRUE ORDER BY id LIMIT ? OFFSET ?`), con proyección de solo `studentId` y `totalLivesLost`. Se lee una fila adicional para calcular `has_next`, sin consulta de conteo ni carga de entidades. El orden por `id` es determinista para un conjunto sin cambios; el índice `idx_student_accounts_course` evita `filesort` en MySQL. `RankingSummaryPerformanceIntegrationTest` verifica en el build el plan (el índice, sin `filesort`); la medición del tiempo del repositorio y mapper con 120 alumnos en la primera página corre solo con `-Dbenchmark=true`, porque el tiempo de pared falla en una máquina cargada sin que nada empeore (#530). Con `OFFSET`, MySQL debe recorrer y descartar las filas de páginas anteriores, por lo que el costo crece con el número de página. `RankingSummaryBenchmark` lo midió (`docs/observability/metrics.md`, "Ranking paginado"): hasta 500 alumnos no cambia nada; con 5000, leer todas las páginas cuesta 102 ms contra 17 ms de la cohorte entera, y con 20.000, 1117 ms contra 65 ms. Si se inscribe o desinscribe un alumno entre peticiones, el desplazamiento puede repetir u omitir una cuenta. Esta limitación queda aceptada para el contrato `page`/`size` que Roadmap ya implementó; una migración a cursor requiere coordinar otro contrato con ese equipo. El sobre usa `has_next` en lugar de `total_elements` y `total_pages` para evitar el conteo. Cada página vuelve a autorizar `RANKING_READ` contra Cursos; con 3000 alumnos y `size=500` son seis verificaciones, y una falla intermedia puede dejar al consumidor con datos parciales. La comprobación de Cursos de la capa 2 todavía requiere medición en la mesh. Roadmap confirmó el tamaño por defecto de 500 y el sobre paginado en [tpi-roadmap#221](https://github.com/2026-P4-BE/tpi-roadmap/issues/221); el máximo de 1000 es un límite local de Accounting. **Orden obligatorio de despliegue:** integrar y desplegar primero el cliente retrocompatible de [tpi-roadmap#228](https://github.com/2026-P4-BE/tpi-roadmap/pull/228), y solo después integrar y desplegar esta PR. El cliente actual de Roadmap todavía espera un array y no interpreta el nuevo objeto. La integración de punta a punta se verifica después de ambos despliegues.

**Decisión (2026-10-06, revertida el 2026-10-10):** la ruta individual `public-detail` se eliminó (PR #132) con el argumento de que "un endpoint individual no sirve al caso de uso" del ranking. Ese argumento no contemplaba la pantalla de detalle de Roadmap. El 2026-10-10 Roadmap pidió el §3.6 del acta para el detalle que se abre al hacer click en la fila de otro alumno, que el resumen masivo no cubre porque no devuelve saldo ni vidas actuales, así que se repuso. El resumen masivo sigue devolviendo solo datos de desempate y filtrando las cuentas inactivas; la XP pertenece a otro dominio.

**GET /api/accounting/courses/{courseId}/accounts/{studentId}/public-detail** → la fila de otro alumno, expandida en el ranking (acta §3.6, implementado 2026-10-10).

`{ "total_balance": 850.00, "current_lives": 2, "total_lives_lost": 1, "never_lost_a_life": false }`

- **Solo llamadas de servicio:** `MS` con el scope `accounting.account.read`. Un `ADMIN` no entra por acá: para el estado completo tiene `GET .../accounts/{studentId}`. Quien decide qué alumno ve esta fila es Roadmap, que es el dueño de la pantalla.
- **Sin identificadores en el cuerpo:** quien pregunta ya sabe de quién es la fila que abrió. Es la regla opuesta a la del resumen masivo, que sí devuelve `studentId` en cada fila.
- **Misma puerta que el resumen masivo** (`RANKING_READ`): se valida contra Cursos que la cohorte esté `ACTIVE`. Una cuenta **inactiva** es `404` `ACCOUNT_NOT_FOUND`, igual que una inexistente: el masivo filtra las inactivas, así que su fila no existe en el ranking.
- `totalBalance` es el **total**, no el disponible: incluye monedas ya reservadas por una compra en curso, y puede ser negativo por reversiones. Se devuelve tal cual, sin recortar.
- En snake_case desde el 2026-10-11 (`neverLostALife` viaja como `never_lost_a_life`). El DTO anterior (3 campos, snake_case) nunca sirvió un pedido: tenía `@PreAuthorize("denyAll()")` antes de que lo borraran.

**GET /api/accounting/courses/{courseId}/accounts/{studentId}/lives-availability** → consulta liviana de disponibilidad de vidas, para Roadmap (nuevo, 2026-09-25) 

##### **LivesAvailableResponse** 

{ "current_lives": 2, "reserved_lives": 1 } 

**Implementado (2026-10-10, acta §3.1).** `LivesAvailabilityController` sobre `LivesAvailabilityServiceImpl`, con el flag `app.lives.availability.enabled`, prendido en todos los perfiles: a diferencia de las otras consultas no depende de Cursos ni del proveedor de identidad, solo lee la cuenta por el puerto de persona 1. El record se llama `LivesAvailabilityResponse` (el nombre `LivesAvailableResponse` del acuerdo del 2026-09-25 no se usó) y viaja en snake_case desde el 2026-10-11.

- Autorización: un servicio con `MS` y el scope `accounting.account.read` (`ServiceScopes.SERVICE_WITH_ACCOUNT_READ_OR_ADMIN`), o un `ADMIN` para soporte. Un alumno no entra por acá: para su propio dato está `GET .../accounts/me`.
- **No consulta a Cursos, a propósito:** esta lectura está en el camino caliente de iniciar un desafío y una caída de Cursos no puede pasar a bloquear desafíos. Si el alumno sigue matriculado lo decide quien es dueño de esa pregunta, con sus propios datos.
- No hay capa 2 ni línea de auditoría: el Gate la llama en cada inicio de intento y son los mismos dos valores que `equip-summary` ya devuelve a los mismos llamadores.
- Una cuenta inactiva se responde igual que cualquier otra: la baja deja `reservedLives` en 0 y conserva `currentLives`, y eso es lo que informa. Un alumno sin cuenta en esa cohorte es `404` `ACCOUNT_NOT_FOUND`, no un `200` con ceros.
- `freeLives` no viaja: la resta `currentLives - reservedLives` la hace Roadmap, que es quien decide con ella.

**GET /api/accounting/courses/{courseId}/accounts/{studentId}/coins-earned** → monedas ganadas históricamente, para Roadmap (nuevo, 2026-09-25) 

##### **CoinsEarnedSummaryResponse** 

{ "total_coins_earned": 1250.00 } 

`totalCoinsEarned` no se persiste: es `SUM(coins_ledgers.amount) WHERE account_id = :accountId AND movement_type = 'CHALLENGE_CREDIT'` — solo créditos, sin considerar reversiones (`COINS_REVERSAL` no se suma ni se resta acá, sea cual sea su signo). No es lo mismo que `totalBalance`, que sí refleja débitos y reversiones. 

**GET /api/accounting/courses/{courseId}/accounts/{studentId}/lives-progress** → vidas totales del estudiante, para Roadmap (nuevo, 2026-09-25) 

##### **TotalLivesSummaryResponse** 

{ "total_lives_earned": 8, "current_lives": 2, "total_lives_lost": 1, "never_lost_a_life": false } 

`totalLivesEarned` tampoco se persiste: es `SUM(lives_ledgers.quantity) WHERE account_id = :accountId AND movement_type IN ('CHALLENGE_RECOVERY_CREDIT', 'LIFE_PURCHASE_CREDIT', 'INITIAL_CREDIT')` — mismo criterio que `totalCoinsEarned`, sin reversiones (la reversión de vidas de un intento liquidado se asienta como compensatorio y tampoco entra en esta suma, ver 4.b.b.f). 

**GET /api/accounting/courses/{courseId}/accounts/progress-batch** → lote de monedas y vidas ganadas por curso, para Roadmap (nuevo, 2026-09-25) 

##### **ProgressBatchResponse** 

{ "students": [ { "student_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6", "total_coins_earned": 1250.00, "total_lives_earned": 8, "never_lost_a_life": false } ] } 

Mismas sumatorias que `coins-earned` y `lives-progress`, calculadas para todos los estudiantes del curso en una sola consulta — igual que el batch de ranking, pero con estos tres campos en vez de `totalLivesLost`. 

#### **EVENTOS PARA ROADMAP (nuevo, 2026-09-25, acordado con Roadmap)** 

> **Fuera de alcance (2026-10-10, confirmado por Roadmap).** Los dos eventos de esta sección, `LIVES_EXHAUSTED` y `LIVES_AVAILABLE`, **no se implementan**: Roadmap avisó que hoy no consume `accounting.events` y que no los necesita en este sprint, así que salen del acta en su v1.1. Nunca estuvieron en el código ni en `docs/contracts/accounting-service.asyncapi.yaml`. Se reabren con un issue cuando Roadmap tenga consumidor y acordemos el disparador, que es justo lo que quedó sin definir (ver el "Pendiente" del final). Lo que sigue se conserva como la forma acordada el 2026-09-25.

**Tópico: accounting.events** (antes `accounting.ledger.events`; ver "Convención de tópicos") — mismo tópico que `LIFE_CREDITED`, `ITEM_CREDITED` e `ITEM_CONSUMED`: son consecuencias del estado de la cuenta, no pedidos, y ya es donde Roadmap y cualquier otro interesado escuchan eventos de vidas. No se abre un tópico `accounting.lives.*` aparte para no fragmentar un dominio que ya se comunica por `ledger`.

##### **LIVES_EXHAUSTED → cuando el alumno se queda sin vidas disponibles** 

{ "event_id": "uuid", "event_type": "LIVES_EXHAUSTED", "timestamp": "2026-09-25T18:00:00Z", "producer": "tema-08-accounting-service", "payload": { "course_id": "crs-14", "student_id": "stu-8821", "current_lives": 0, "reserved_lives": 0 } }

##### **LIVES_AVAILABLE → cuando vuelve a tener una vida disponible** 

{ "event_id": "uuid", "event_type": "LIVES_AVAILABLE", "timestamp": "2026-09-25T18:10:00Z", "producer": "tema-08-accounting-service", "payload": { "course_id": "crs-14", "student_id": "stu-8821", "current_lives": 1, "reserved_lives": 0 } }

**Pendiente:** qué método exacto dispara cada uno (candidatos: el mismo que descuenta `currentLives` en `CHALLENGE_DEDUCT`, y el que la acredita en `CHALLENGE_RECOVERY_CREDIT`/`LIFE_PURCHASE_CREDIT`) no está definido en la propuesta de Roadmap ni en este modelo — falta confirmarlo antes de implementar. **Quedó así:** al no implementarse (ver el aviso del principio de la sección), el disparador no hace falta definirlo todavía. 

**ENDPOINTS PARA MERCADO y MOTOR** → solo como salvaguarda para consultar holds por si eventos fallan 

##### **GET /api/accounting/holds/{holdId}** 

##### **CoinHoldStatusResponseDto** 

{ "hold_id": "h-9f21", "order_id": "ord-1123", "order_type": "AUCTION_BID", "amount": 1800.00, "status": "PENDING", 

"expires_at": "2026-09-06T15:00:00Z", "release_reason": null } 

##### **GET /api/accounting/life-holds/{lifeHoldId}** 

##### **LifeHoldStatusResponseDto** 

{ "life_hold_id": "lh-501", "challenge_id": "chl-450", "status": "PENDING", "release_reason": null } 

Sin `expiresAt`, porque el hold no vence ([#97](https://github.com/2026-P4-BE/tpi-accounting/issues/97)). `releaseReason` toma los valores de 4.b.a. 

Los eventos de estado ( HOLD_CREATED/CONFIRMED/RELEASED/EXPIRED y equivalentes de vida) siguen siendo la vía normal por la que Mercado y Motor se enteran de cambios en un hold. Estos dos endpoints no reemplazan ese camino, son una **red de contingencia** : existen para que, si un servicio sospecha que un evento no le llegó o llegó corrompido (el riesgo que ya identificamos pueda verificar activamente el estado real en vez de operar sobre una suposición.No están pensados para uso frecuente ni para reemplazar la suscripción a eventos; su valor está en estar disponibles para el caso excepcional, no en el tráfico habitual. 

## **<mark>4. TRANSACCIONES</mark>** 

Todas las transacciones aplican **LOCK PESIMISTA** en la capa de datos: 

##### **Problema de concurrencia** 

Si dos operaciones tratan de escribir la misma fila en el mismo momento, se genera una <u>condición de carrera: ambas leen el mismo valor antes de que la otra lo actualice, y cada</u> una toma su decisión sobre un dato que ya está desactualizado apenas la otra escriba. Esto podría permitir que dos reservas simultáneas —sobre la misma cuenta— validen contra el mismo saldo disponible sin enterarse una de la otra y juntas superen el saldo real. 

La estrategia de LOCK PESIMISTA parte de la idea de que esta simultaneidad puede ocurrir, por ello se **bloquea la fila en StudentAccount** en cuestión hasta que la primera transacción que llega se resuelva. Cualquier otra operación que intente tocar la misma fila queda **en espera** ; recién puede avanzar cuando el lock se libera, y en ese momento lee el saldo ya actualizado. 

El lock opera sobre una misma cuenta, no a nivel de todas las cuentas **[NO RESUELVE RF-NFR-03 (120 sesiones concurrentes en picos de examen)].** Importa solo si _el mismo alumno_ generara dos operaciones simultáneas sobre su propia cuenta (por ejemplo, doble 

click accidental en confirmar una compra o compra en una pestaña y subasta en otra, por ej.). **Implementación** : SELECT... FOR UPDATE sobre la entidad **Student** Account. 

##### **LOCK PESIMISTA vs. LOCK OPTIMISTA** 

El mecanismo optimista funciona detectando que alguien más escribió la fila **_mientras_** la transacción actual todavía la tenía leída sin confirmar. Se realiza por medio del campo version dentro de la tabla. 

## **<mark>4.a ACREDITACIONES SIMPLES</mark>** 

## **<mark>4.a.a Acreditación de monedas</mark>** 

Nace como parte de la liquidación que hace Motor de Desafíos al resolver exitosamente un desafío. 

No tiene endpoint propio ni se dispara por pedido explícito: nace de un evento que publica Motor de Desafíos.

**Actualización de contrato (2026-09-23):** el evento de Motor pasó a ser uno solo, `CHALLENGE_COMPLETED` (reemplaza a los dos eventos viejos `CHALLENGE_APPROVED`/`CHALLENGE_DISAPPROVED`), con el resultado adentro del payload (`result.status`) en vez de en el `eventType`. El payload completo, el orquestador (`ChallengeResolutionService.resolveAttempt`) y el algoritmo entero están documentados en 4.b.b.c — acá solo queda la mecánica propia del método de acreditación.

El monto de monedas (`resources.coins` en el evento nuevo) llega ya calculado por Motor de Desafíos contra PAR-03. Accounting no vuelve a resolver ese cálculo: solo lo valida y lo asienta. 

No todo intento resuelto genera este movimiento. Solo corresponde `CHALLENGE_CREDIT` cuando `result.status = APPROVED` y el `challengeType` no es `LIVES` (ver 4.b.b.c). 

Un desafío de recuperación de vida (`challengeType = LIVES`) no toca `coins_ledgers` en absoluto, cae en el movimiento de vidas de 4.a.b — que también se dispara ahora desde `CHALLENGE_COMPLETED`, no desde un evento separado (ver 4.a.b.a). 

#### **SERVICIOS y MÉTODOS** 

#### **CoinsCreditService** 

**applyChallengeCredit(eventId, accountId, challengeId, coinsAwarded)** **`→` CoinsLedgerEntry** — invocado por `ChallengeResolutionService.handleChallengeApproved` dentro de la transacción que ya abrió el orquestador (ver 4.b.b.c). No tiene listener propio ni abre transacción propia.

**1.** Se une a la transacción ya abierta por el orquestador — no valida idempotencia por su cuenta: eso ya lo hizo el orquestador una sola vez, antes de llegar acá. 

**2.** Busca el StudentAccount por `accountId` (ya resuelto y bloqueado por el orquestador antes de invocar este método) — vuelve a tomar el lock sobre esa misma fila, lo cual es válido dentro de la misma transacción. Ya no puede lanzar `AccountNotFoundException`: ese chequeo lo hizo el orquestador al resolver `accountId`. Si la cuenta está inactiva ( is_active = false ), lanza `AccountInactiveException`. 

**3.** Antes de tocar el saldo, valida que `coinsAwarded > 0` . Si no se cumple, lanza `InvalidChallengeCreditAmountException` (motivo de rechazo `INVALID_COINS_AWARDED`, ver 4.b.b.c — solo aplica cuando el intento es aprobado). El orquestador no lo invoca para un LLM aprobado, con ningún monto (decisión 2026-10-13): un LLM otorga solo XP, así que se liquida sin acreditar. Tampoco lo invoca para un `NORMAL` aprobado con `coinsAwarded = 0` exacto (decisión 2026-10-15): es un valor válido del profesor y se liquida sin acreditar; `null` y negativo sí llegan y se rechazan. 

**4.** Con todo validado, calcula balanceAfter = totalBalance + amount y actualiza totalBalance en la cuenta — siempre dentro de la misma transacción, nunca en un paso aparte. 

**5.** Invoca a **appendCreditEntry ()** para asentar la entrada en el ledger de monedas. 

**6.** Ese asiento se persiste delegando en recordEntry() de LedgerWriteService . 

**7.** El commit, la confirmación del offset y la publicación efectiva de `BALANCE_CREDITED` los maneja el orquestador (`ChallengeResolutionService`) y el relay del outbox — este método no hace ninguno de los dos directamente. 

##### **EVENTO DE NOTIFICACIÓN DE MONEDAS ACREDITADAS → para que escuche Notifications**

**Tópico: accounting.events**

- { "event_id": "d4f2a891-3c6e-4b12-9e7a-8f1d2c9b5a03", "event_type": "BALANCE_CREDITED", 

- "timestamp": "2026-09-19T21:05:00Z", 

"producer": "tema-08-accounting-service", "payload": {

- "student_id": "stu-8821", 

- "course_id": "crs-14", 

- "amount": 100.00, "total_balance": 1100.00, 

- "movement_type": “CHALLENGE_CREDIT”, 

- "source_reference_id": "chl-450" 

- } 

} 

#### **INVARIANTES** 

- CHALLENGE_CREDIT es el único movementType que puede originarse directamente desde un evento de Motor de Desafíos. Los demás valores de coins_ledgers ( DIRECT_PURCHASE_DEBIT , AUCTION_WIN_DEBIT , COINS_REVERSAL ) nacen en Mercado o en una reversión de ADMIN. 

- amount no se recalcula ni se contrasta contra PAR-03 en Accounting: se confía en el valor recibido, salvo la validación de > 0 . 

- La actualización de total_balance en student_accounts ocurre en la misma transacción que el INSERT en coins_ledgers , nunca en un paso separado, igual que el resto de los movimientos del ledger. 

- Idempotencia vía eventId : la registra una sola vez el orquestador (`ChallengeResolutionService`), no este método — reprocesar el mismo evento de liquidación (reintento, entrega duplicada de Kafka) no debe generar dos asientos. 

- `coinsAwarded` `null` o negativo en el intento aprobado (el `0` no llega: el orquestador liquida sin acreditar, decisión 2026-10-15) lanza `InvalidChallengeCreditAmountException`, que el orquestador traduce a `LIQUIDATION_REJECTED` con `reason = INVALID_COINS_AWARDED` (ver 4.b.b.c). Excepción: un LLM aprobado no llega acá con ningún monto (decisión 2026-10-13). 

## **<mark>4.a.b Acreditación de vidas (recuperación de vida, compra directa)</mark>** 

La acreditación de vidas se puede realizar por dos caminos y las operaciones se agrupan en : LivesCreditService 

## **4.a.b.a Recuperación de vida mediante desafíos** 

Se trata de la  liquidación por la superación de un desafío de tipo LIFE_RECOVERY (RF-REC-04). 

Este desafío "no consume vidas por sí mismo" y "se puede reintentar un número indefinido de veces (no aplica el límite de reintentos de RF-DES-07)  (PDR). Solo los estudiantes con currentLives = 0 pueden realizarlo. Por eso, no hace falta realizar reservas de vida. 

No aplica el uso de ítems para este desafío: el SHIELD no tiene ninguna vida que proteger, no devuelve monedas ni XP respecto de los cuales utilizar ítems multiplicadores. 

**Límite conocido (B24, auditoría del 2026-11-04).** Accounting no se defiende de una reserva hecha por error para un intento `LIVES`: la reserva no rutea por tipo. Si Motor reservara, quedarían un hold `PENDING` (`reservedLives` +1) e ítems `RESERVED`; el cierre `LIVES` (`recover()`) no los libera y un `CHALLENGE_ABORTED` posterior se rechaza con `ATTEMPT_ALREADY_SETTLED`. Solo los libera la baja de la cuenta o el job de reservas trabadas, apagado por defecto. Hoy no se da: Motor no reserva para `RECOVERY` (tpi-engine-challenge `develop`, `PracticalProvisioningContinuation.reserveIfNeeded` usa una reserva vacía sin llamar a Accounting, 2026-11-06). Decisión del 2026-11-06: se documenta y no se agrega código; si Motor cambia cómo trata `RECOVERY`, se revisa.

**Actualización de contrato (2026-09-23):** ya no usa un evento propio. Motor unificó todo en `CHALLENGE_COMPLETED` (la misma forma que la liquidación de desafíos normal, ver 4.b.b.c), y este flujo se identifica por `payload.challengeType = LIVES`. Deja de ser un consumo directo de este servicio: ahora lo orquesta `ChallengeResolutionService.handleRecoveryChallenge` (4.b.b.c), que decide si corresponde llamar a `applyRecoveryCredit` — un solo lugar resuelve toda liquidación de desafío, en vez de tener un consumidor separado para este caso puntual.

Dentro de `CHALLENGE_COMPLETED` con `challengeType = LIVES`: si `result.status = DISAPPROVE`, la recuperación falló y no se invoca a `applyRecoveryCredit` — no hay efecto ni asiento, aunque el mensaje igual se idempotencia y se confirma. Solo `result.status = APPROVED` dispara la acreditación.

##### **MÉTODO ORQUESTADOR** 

**ChallengeResolutionService.handleRecoveryChallenge(eventId, studentId, courseId, challengeId, status)** **`→` void** 

**1.** Abrir transacción. 

**2.** Idempotencia por eventId. 

**3.** Obtener `accountId` vía la operación pública de cuentas (mismo paso que en 4.b.b.c).

**3.a.** Registrar el cierre en `challenge_settlements`, como en 4.b.b.c (2026-10-14): un segundo `CHALLENGE_COMPLETED` de `LIVES` del mismo intento, con otro `eventId`, se rechaza con `ATTEMPT_ALREADY_SETTLED` (ver "Duplicados" en 4.b.b.c.b). Antes terminaba en un fallo técnico, o en una segunda vida si el alumno había vuelto a 0.

**4.** Si `status == APPROVED`: `lifeCreditService.applyRecoveryCredit(eventId, accountId, challengeId)`, que acredita 1 vida truncada al máximo de PAR-12 (o no acredita nada si el alumno ya está en el máximo, ver los invariantes). Si `status == DISAPPROVE`: no hacer nada — no-op intencional, ningún colaborador se invoca. 

**5.** Commit. 

**6.** Confirmar el consumo del mensaje después del commit (aun cuando fue un no-op). 

##### **MÉTODO** 

applyRecoveryCredit(eventId, accountId, challengeId) `→` RecoveryCreditResult (el asiento si se acreditó, vacío si no; las vidas leídas bajo el lock y el máximo con el que se decidió) — invocado por `ChallengeResolutionService.handleRecoveryChallenge` dentro de la transacción que ya abrió el orquestador. No tiene listener propio ni abre transacción propia. 

#### **INVARIANTES** 

- No valida que la cuenta exista: `accountId` ya llega resuelto y bloqueado por el orquestador (que lo obtuvo de la operación pública de cuentas antes de invocar este método). Sí debe validar que esté activa — si no, `AccountInactiveException`. 

- No valida que `currentLives = 0` (decisión de Flor, 2026-10-13, confirmada el 2026-10-14; opción A): esa regla la aplica Roadmap al abrir el intento, no Accounting al liquidar. Con una recuperación aprobada acredita `delta = min(1, max(0, maxLives − currentLives))`. 

- Con `delta = 0` (el alumno ya está en el máximo, o sobre él porque Backoffice lo bajó, o `maxLives = 0`) no toca la cuenta ni escribe en el ledger: la liquidación igual deja la línea de auditoría `LIFE_RECOVERY_AT_MAXIMUM` y sale `LIQUIDATION_APPLIED` con `life_reason = RECOVERY_AT_MAXIMUM`, y cuenta como `recovered`. Ese aprobado no gana vida: rectificarlo o revertirlo no le quita ninguna (2026-11-08, #478). `currentLives` y `maxLives` se leen una sola vez bajo el lock y son los mismos de la auditoría. 

- Con `delta = 1` se actualiza currentLives y se asienta en el ledger de vidas con movementType = CHALLENGE_RECOVERY_CREDIT , sourceReferenceId = challengeId 

- Idempotencia vía eventId : la registra una sola vez el orquestador (`ChallengeResolutionService`), no este método. 

##### **EVENTO DE NOTIFICACIÓN DE VIDA ACREDITADA POR RECUPERACIÓN → para que escuche Notifications**

**Tópico: accounting.events**

{ "event_id": "a3f7...", "event_type": "LIFE_CREDITED", 

"timestamp": "2026-09-19T21:40:05Z", "producer": "tema-08-accounting-service", "payload": {

"student_id": "stu-8821", "course_id": "crs-14", "lives_awarded": 1, "current_lives": 1, "movement_type": "CHALLENGE_RECOVERY_CREDIT" "source_reference_id": "chl-998" } } 

## **4.a.b.b Compra directa de vidas** 

Una vida se puede comprar por medio de una operación de COMPRA DIRECTA con Mercado. 

Una vez que la compra ha sido confirmada y las monedas se han debitado, Mercado debe acreditar las vidas compradas mediante evento. 

No se trata de la compra de un ítem, por lo cual hay que separarla en una acreditación distinta. 

#### **EVENTO DE COMPRA DE VIDAS → Mercado** 

**Tópico:** market.orders.events { "event_id": "b91c...", "event_type": " **LIFE_PURCHASE_CONFIRMED** ", "timestamp": "2026-09-19T22:05:00Z", "producer": "tema-09-mercado", "payload": { "student_id": "stu-8821", "course_id": "crs-14", "order_id": "ord-2201" "quantity": 1 } } 

##### **MÉTODO** 

applyPurchaseCredit(eventId, studentId, courseId, orderId, quantity) `→` LivesLedgerEntry 

##### **EVENTO NOTIFICACIÓN DE VIDA ACREDITADA → para que escuche Notifications**

**Tópico:** accounting.events

{ "event_id": "a3f7...", "event_type": "LIFE_CREDITED", "timestamp": "2026-09-19T21:40:05Z", "producer": "tema-08-accounting-service", "payload": { "student_id": "stu-8821", "course_id": "crs-14", "lives_awarded": 1, "current_lives": 1, "movement_type": " **LIFE_PURCHASE_CREDIT** " "source_reference_id": "chl-999" } }

#### **INVARIANTES** 

- quantity recibida debe ser mayor a 0 — control de sanidad mínimo antes de tocar cualquier saldo. 

- El delta efectivamente aplicado a currentLives es min(quantity, max(0, maxLives vigente de PAR-12 − currentLives)) — nunca supera el máximo configurado, aunque la quantity comprada sea mayor. Si currentLives ya supera el máximo (porque Backoffice lo bajó), el delta es 0: no es una inconsistencia. 

- El asiento en lives_ledgers registra el delta efectivamente aplicado, no la quantity original de la compra — si el clamp redujo el crédito, el ledger refleja lo que realmente le pasó al saldo, nunca la intención de la compra. 

- La actualización de currentLives ocurre en la misma transacción que el INSERT en lives_ledgers — nunca en paso separado. 

- movementType = LIFE_PURCHASE_CREDIT , sourceReferenceId = orderId — nunca challengeId , porque este flujo no nace de un desafío (el error que encontramos en el ejemplo del evento de salida). 

- lives_after en el asiento coincide exactamente con el currentLives resultante de la cuenta tras aplicar el delta. 

- Si el delta efectivo da 0 (es decir, el estudiante ya tenía el máximo de vidas antes de procesar): se inserta igual un asiento con quantity = 0 ; no se toma como error del sistema: compró algo que no le sirve y listo. 

- applyPurchaseCredit no toca coins_ledgers ni coin_holds — el débito de monedas de esta misma compra ya se resolvió antes, por el protocolo de holds de Mercado. Esta función solo cubre la mitad de "acreditar la vida", nunca el cobro. 

#### **EVENTO DE RECHAZO DE COMPRA DE VIDAS → para Mercado** (propuesta, 2026-10-03)

Propuesta de Accounting enviada a Mercado el 2026-10-03, ya implementada (`LifePurchaseConfirmedHandlerImpl`), pendiente de que Mercado la confirme y escuche `accounting.events`, y de avisar a Notifications. Si la cuenta no existe o está inactiva, la compra (ya cobrada) no se acredita: el intento se revierte entero y, en una transacción nueva, se registra el mensaje y se publica el rechazo, sin reintentos (mismo patrón que `LIQUIDATION_REJECTED`). Una reentrega no publica un segundo rechazo.

**Tópico:** accounting.events { "event_id": "c51e...", "event_type": "LIFE_PURCHASE_REJECTED", "event_version": 1, "timestamp": "2026-10-03T15:00:00Z", "producer": "tema-08-accounting-service", "payload": { "correlation_id": "b91c...", "order_id": "ord-2201", "student_id": "stu-8821", "course_id": "crs-14", "quantity": 1, "reason": "ACCOUNT_INACTIVE", "message": "..." } } 

- `reason`: `ACCOUNT_NOT_FOUND`, `ACCOUNT_INACTIVE` o `TECHNICAL_FAILURE` (abajo). `correlationId` es el `eventId` del `LIFE_PURCHASE_CONFIRMED` rechazado. 
- `TECHNICAL_FAILURE` (#508): el mensaje agotó los reintentos por una falla técnica y no se acreditó nada. Es transitorio. El reenvío es de Mercado (tpi-market#436, mergeada a su `develop` el 2026-11-22, que cerró tpi-market#427): reenvía con otro `event_id` a 1, 5 y 15 minutos. Si llega un crédito de la misma orden (reentrega del mismo `eventId`, relay at-least-once o DLT reprocesado) gana el crédito, una sola vez (`uq_lives_ledgers_purchase_order`). Un reenvío posterior de una orden ya acreditada recibe `DUPLICATE_ORDER` y no publica nada: Mercado cierra la orden con el `LIFE_CREDITED`, por `order_id`. Se responde en una transacción propia y solo si `existsPurchaseCredit(orderId)` es falso; si la orden ya está acreditada, un WARN y nada más. El `eventId` de entrada no se marca como procesado y el de la respuesta se deriva del de entrada (`ReplyEventIds`), así un mismo mensaje deja un solo aviso. 
- La devolución de las monedas no es automática: la pide un ADMIN desde BackOffice como reversión del `DIRECT_PURCHASE_DEBIT` de la orden (`COINS_REVERSAL`), y solo se acepta con la cuenta activa. 
- Parte de la misma propuesta: Mercado valida el máximo de vidas antes de crear el hold. Mientras no lo haga, una compra con la cuenta en el máximo se cobra y acredita 0 (invariante de arriba). 

### **<mark>4.a.c Alta de instancia de ítem (compra/subasta en Mercado)</mark>** 

Mercado confirma la compra o la obtención del ítem subastado y publica un evento con el ítem a acreditar. 

#### **EVENTO DE ACREDITACÓN DE ÍTEM → Mercado** 

**Tópico:** market.events 

{ "event_id": "d81a...", "event_type": "ITEM_CONFIRMED", "event_version": 1, "timestamp": "2026-09-19T22:15:00Z", "producer": "market-service", "payload": { "student_id": "stu-8821", "course_id": "crs-14", "order_id": "3f2b8c1e-7a4d-4e9b-8c6a-1d2e3f4a5b6c", "catalog_item_id": "42", "item_name": "Escudo del Guardián", "item_type": "SHIELD", "effect": "ABSORB_FAILURE", "max_charges": 2, "applicable_challenge_scope": "PRACTICAL_ONLY", "icon_shape": 3, "icon_variant": "azure" } } 

`catalogItemId` es el id de la oferta que armó el profesor, no de una plantilla: Accounting acepta cualquiera y no lleva catálogo propio. `maxCharges` (entero positivo) es el tope de usos y también los usos iniciales; es obligatorio salvo en un boost por tiempo, que lo manda ausente o `null` junto con `durationMinutes` (#447). `applicableChallengeScope` (`ALL`, `THEORETICAL_ONLY` o `PRACTICAL_ONLY`) es **obligatorio** desde el 2026-11-07: ausente o `null` se responde `ITEM_CREDIT_FAILED` con `INVALID_ITEM`, nunca el DLT, porque la compra ya está cobrada. `NO_EXAMS` se eliminó (tpi-market#352, 2026-11-06, sin período de transición: los ítems anteriores quedan deprecados) y ahora es un alcance desconocido. `usableInExams` (`usable_in_exams` en el cable) es **obligatorio** y solo vale un booleano JSON: `true` es "también en exámenes", `false` deja el ítem afuera de una reserva con `is_exam = true`. Ausente, `null` o de otro tipo se responde `ITEM_CREDIT_FAILED` con `INVALID_ITEM`, nunca el DLT (se lee como nodo JSON, igual que `consumption_rule`). `consumptionRule` (#148) es opcional: `ALWAYS_CONSUME` o `CONSUME_ON_PASS_ONLY` se guardan por unidad, y ausente o `null` se guarda como `NULL` y se lee como `ALWAYS_CONSUME`; cualquier otro valor, texto o no, se responde `ITEM_CREDIT_FAILED` con `INVALID_ITEM` y nunca va al DLT (se lee como un nodo JSON, igual que el ícono). Un `maxCharges` ausente o `null`, o un scope con un valor que no está en la lista, van al `market.events.DLT` sin reintentos; uno en cero o negativo se responde `ITEM_CREDIT_FAILED` con `INVALID_ITEM`. Un boost por tiempo (`max_charges` nulo con `duration_minutes`, tpi-accounting#447, PR A) se acredita con `max_charges` y `remaining_uses` nulos, `duration_minutes` y `expires_datetime` = `created_datetime` + la duración. `duration_minutes` es un entero de 1 a 525.600 (un año); fuera de ese rango, decimal o texto se responde `INVALID_ITEM`. Solo `BOOST_XP` y `BOOST_COINS` con un `multiplier` válido pueden ser por tiempo, y su `consumption_rule` se ignora (se guarda `NULL`). Con `max_charges` y `duration_minutes` juntos es `INVALID_ITEM`. Un ítem por tiempo no va al DLT: o se acredita, o se responde `ITEM_CREDIT_FAILED` con `INVALID_ITEM` (la compra ya está cobrada y solo la devuelve una `COINS_REVERSAL` de un ADMIN). `UNSUPPORTED_ITEM_MODE` ya no se emite. **PR B (reserva y cierre):** un boost por tiempo equipado entra a la reserva solo mientras está vigente (`expires_datetime` posterior al reloj; el borde cuenta como vencido). Nunca descuenta cargas ni lee `consumption_rule` (D5): al cerrar el intento pasa a `CONSUMED` (D4) si ya venció, con una transición `RESOLVED` sin carga (`charge_spent = false`, `remaining_uses_after` nulo), y publica `ITEM_CONSUMED` con `reason = EXPIRED`; si no venció, vuelve a su fila. Al anular o liberar el intento vuelve siempre a su fila. `CHALLENGE_REVERSED` no lo revive (S2). Equipar uno vencido es `ITEM_EXPIRED`. Límite aceptado (D6): cada intento tiene su reserva hasta que cierra, así que un boost por tiempo reservado no sirve a otro intento abierto. El job que vence un TTL sin desafío (PR C, 2026-11-06) pasa a `CONSUMED` los `AVAILABLE` o `EQUIPPED` cuyo `expires_datetime` ya pasó, con la transición `EXPIRED`, sin desafío ni cargas. `iconShape` e `iconVariant` son opcionales (tpi-accounting#390, DEC-046 de Mercado): la forma va de 1 a 4 en `SHIELD` y de 1 a 3 en `BOOST_XP` y `BOOST_COINS` (otro `item_type` no lleva forma), y el color es uno de los seis de `GenericItemIcon` (`default`, `azure`, `amethyst`, `amber`, `emerald`, `crimson`), exacto. **Un valor que no sirve se guarda como `NULL` y el ítem se acredita igual**, con un log WARN que nombra el campo y nunca el valor: el ícono es cosmético, así que nunca va al DLT ni se responde `ITEM_CREDIT_FAILED`. Se leen como JSON crudo para que un tipo equivocado (por ejemplo `"2"` como texto) no haga fallar la lectura del mensaje.

**Factor de los boosts (tpi-accounting#439).** Un ítem con `effect` `BOOST_XP` o `BOOST_COINS` (texto exacto, no se mira `item_type`) exige `multiplier`: un número JSON mayor que 1, de hasta 2 decimales significativos y 9999.99 como máximo; los ceros finales no cuentan (`2.750` vale). Ausente, `null`, texto o cualquier otro valor no acredita el ítem y responde `ITEM_CREDIT_FAILED` con `INVALID_ITEM`, sin DLT. En cualquier otro efecto el campo se ignora y se guarda `NULL`. Accounting no calcula el factor ni consulta a Mercado: guarda lo que llega y se lo devuelve a Motor en la reserva. Límite conocido: el mapper común lee los decimales como `double`, así que un valor con más de 15 a 17 dígitos significativos llega redondeado y se acepta, igual que en `resources.coins`.

**Una orden se acredita una sola vez por cuenta (decisión 2026-10-11, issue #210).** La idempotencia del mensaje es por `eventId`, así que un `ITEM_CONFIRMED` con el mismo `orderId` y otro `eventId` ya no crea un segundo ítem. `creditItem` bloquea la cuenta, busca con una lectura bloqueante la instancia de esa orden y, si es del mismo ítem de catálogo, no crea nada y vuelve a publicar su `ITEM_CREDITED` (con `eventId` derivado del nuevo mensaje) para que Mercado pueda cerrar su compra. Si la orden ya tenía otro ítem de catálogo no acredita, deja un log `CRITICAL` y responde `ITEM_CREDIT_FAILED` con `ORDER_ITEM_MISMATCH` (desde el 2026-11-21, #521: antes no tenía respuesta y la orden de Mercado esperaba hasta vencer el hold). La orden se busca antes de mirar si la cuenta está activa, como en la compra de vidas: una orden ya acreditada recibe su `ITEM_CREDITED` también después de la baja. Segunda defensa en la base: índice único `uq_inventory_items_account_order` (cuenta y orden; por cuenta y no global, porque una compra colectiva puede acreditar la misma orden a varias cuentas).

#### **SERVICIO y MÉTODOS** 

**InventoryItemService** 

creditItem(eventId, confirmed) `→` ItemCreditResult 

**1.** Abrir transacción. 

**2.** Idempotencia por eventId . 

**3.** Buscar StudentAccount por (studentId, courseId) — 

AccountNotFoundException si no existe. 

**4.** Validar cuenta activa (sigue pendiente la respuesta a si se acredita igual en cuenta inactiva). 

**5.** Crear la fila en inventory_items : status = AVAILABLE , order_id = orderId , catalog_item_id = catalogItemId , item_name = itemName , item_type = itemType , item_effect = effect . 

**6.** Persistir, devolver la instancia creada. 

##### **EVENTO NOTIFICACIÓN DE ÍTEM ACREDITADO → para que escuche Notifications**

**Tópico:** accounting.events

{ "event_id": "f2c8...", "event_type": "ITEM_CREDITED", "timestamp": "2026-09-19T22:15:05Z", "producer": "tema-08-accounting-service", "payload": { "student_id": "stu-8821", "course_id": "crs-14", "item_instance_id": "item-1102", "item_name": "Escudo", "item_type": "SHIELD", "source_reference_id": "ord-2305" } }

## **<mark>4.b. DESAFÍOS</mark>** 

## **<mark>4.b.a RESERVA DE VIDAS DURANTE DESAFÍO</mark>** 

Motor requiere iniciar un desafío. Pide que se reserven los ítems equipados que aplican y, solo si el intento pone una vida en juego (`lifeAtStake`), 1 vida. La reserva **no vence por tiempo**: queda `PENDING` hasta que Motor la cierra con un evento.

**Nota (2026-09-26):** el inicio de desafío dejó de dispararse por un evento (`CHALLENGE_ATTEMPT_RESERVATION_REQUESTED` sobre `challenges.reservations`). A pedido de Motor de Desafíos pasó a ser un endpoint HTTP síncrono — ver 4.b.b.b.

**Actualización de contrato (2026-10-04, [issue #101](https://github.com/2026-P4-BE/tpi-accounting/issues/101) abierta por Motor; el refactor del lado de Accounting es la [issue #97](https://github.com/2026-P4-BE/tpi-accounting/issues/97)):** Motor quitó el TTL del inicio de desafío (`ttlSeconds`), porque no se puede estimar: la duración de un intento incluye la corrección, que hacen Teórico (Tema 04) o Práctico (Tema 05) y puede tardar desde un segundo hasta varias horas. Por eso un life hold **ya no vence por tiempo**: no hay `expires_at`, ni job de expiración, ni evento `LIFE_HOLD_EXPIRED`, ni motivo `TTL_EXPIRED`. Un hold `PENDING` solo sale de ese estado por un evento de Motor (`CHALLENGE_COMPLETED` lo resuelve; `CHALLENGE_ABORTED` lo libera, con cualquier `closure_reason`) o por la baja de la cuenta (`ACCOUNT_DEACTIVATED`, evento de Cursos). Esa baja es la única salida que no viene de Motor y se mantiene tal cual: es un cierre de cuenta, no un vencimiento. Esto no alcanza a los `coin_holds`, cuyo TTL decide Accounting (ver 4.c). El inicio además distingue si hay vida en juego: ver 4.b.b.b. **Riesgo asumido:** si Motor nunca cierra un intento, la vida y los ítems quedan reservados.


Para el manejo de las vidas, se plantea un **protocolo de reservas en dos fases** : para que el alumno pueda realizar un desafío de principio a fin, Accounting reserva 1 vida del total de vidas disponibles. Mientras dure el desafío, esa vida no podrá ser utilizada para otra instancia; queda reservada. 

El total de vidas del alumno ( currentLives ) no se modifica al reservar, se lleva aparte un contador de vidas reservadas ( reservedLives ), y las vidas disponibles surgen de restar una de la otra. 

Si se pierde la vida reservada, se realiza un asiento en el ledger de vidas registrando la pérdida y currentLives decrece. Si el alumno aprueba, la vida se libera sin costo y vuelve a estar disponible, sin asiento en el ledger. Si el ítem SHIELD protege la vida, la vida también se libera sin costo, pero además se consume la instancia de ítem que la protegió, dejando registrado ese consumo en inventory_items . 

> **Implementado (2026-10-04, [issue #97](https://github.com/2026-P4-BE/tpi-accounting/issues/97)).** Los life holds no vencen por tiempo. La migración `V20261007115809__life_holds_without_expiration.sql` sacó la columna `expires_at` y su índice (también de `life_holds_audit`), recreó los triggers de auditoría sin esa columna y dejó `release_reason` con `CHALLENGE_APPROVED`, `SHIELD_APPLIED`, `ACCOUNT_DEACTIVATED` y `CHALLENGE_ABORTED`: las filas que tenían `TTL_EXPIRED` o `CHALLENGE_CANCELLED` pasaron a `CHALLENGE_ABORTED`, en la tabla y en su espejo. Ya no existen el evento `LIFE_HOLD_EXPIRED`, `LifeHoldExpirationScheduler`, `expireLifeHold`, el parámetro `ttlSeconds` de `createLifeHold` ni el campo `expiresAt` de `LifeHoldStatusResponse`.

#### **life_holds** 

|**Campo**|**Tipo dato**|**Para qué sirve**|
|---|---|---|
|id|CHAR(36)|identificador único del hold|
|accountId|CHAR(36)|NOT NULL, FK →student_accounts.id|
|studentId|CHAR(36)|UUID, NOT NULL<br>Viaja en HOLD_CREATE_REQUESTED; se<br>persiste en el hold para poder incluirlo en los<br>eventos de salida posteriores, que ya no lo reciben<br>por comando|
|courseId|CHAR(36)|UUID, NOT NULL<br>Curso al que pertenece el intercambio.|
|challengeId|CHAR(36)|UUID, NOT NULL<br>Identificador del desafío para el cual se crea la<br>reserva|
|quantity|INT|NOT NULL, default 1|
|status|ENUM|NOT NULL, defaultPENDING<br>ENUM: PENDING, COMMITTED, RELEASED|



|**Campo**|**Tipo dato**|**Para qué sirve**|
|---|---|---|
|releaseReason|ENUM|ENUM: CHALLENGE_APPROVED,<br>SHIELD_APPLIED,<br>ACCOUNT_DEACTIVATED,<br>CHALLENGE_ABORTED,<br>STALE_RESERVATION|
|created_datetime|DATETIME(6)|NOT NULL, DEFAULT CURRENT_TIMESTAMP(6)|
|last_updated_datetim<br>e|DATETIME(6)|NOT NULL, DEFAULT CURRENT_DATETIME(6)|
|created_user|CHAR(36)|NOT NULL|
|last_updated_user|CHAR(36)|NULL|
|is_active|BOOL|NOT NULL|



#### **ESTADOS DE HOLDS** 

|**Estado**|**Significado**|**¿Terminal?**|
|---|---|---|
|**PENDING**|La vida está bloqueada mientras el estudiante realiza el<br>desafío|No|
|**COMMITTED**|Cuando esa vida reservada por alguna razón se pierde y<br>se descuenta de currentLives.|Sí|
|**RELEASED**|La reserva se canceló por algún motivo predefinido y se<br>libera.|Sí|



#### **ENUM releaseReason (life_holds)** 

- **CHALLENGE_APPROVED** → el alumno aprobó, la vida no se consumió 

- **SHIELD_APPLIED** → un desaprobado en el que un escudo (efecto `ABSORB_FAILURE`) absorbió la falla: la vida se conserva 

- **ACCOUNT_DEACTIVATED** → baja de cuenta 

- **CHALLENGE_ABORTED** → Motor cerró el intento sin liquidarlo, con el evento del mismo nombre y cualquier `closure_reason` (`CANCELLED`, `EXPIRED`, `ABANDONED`). Antes se llamaba `CHALLENGE_CANCELLED` 

### **SERVICIOS y MÉTODOS** 

##### **LifeHoldTransactionService** 

##### **createLifeHold(lockedAccount, challengeId) → LifeHold** 

Recibe la cuenta ya bloqueada por quien llama (2026-09-28, PR #55): no la vuelve a bloquear, así la transacción tiene un solo lock de cuenta. No recibe `ttlSeconds` (2026-10-04, [#97](https://github.com/2026-P4-BE/tpi-accounting/issues/97)): el hold no vence por tiempo. 

**findLifeHold(accountId, challengeId) → Optional<LifeHold>** — lectura sin lock del hold de un desafío, en cualquier estado. Se une a la transacción de quien llama (`MANDATORY`). La usan el orquestador de la reserva y la anulación, que no acceden al repositorio directamente. 

**resolveLifeHold(eventId, accountId, challengeId,** lifeResolution **) → LifeHold** — cambio de firma (2026-09-23): ya no recibe `lifeHoldId`, busca ella misma el `life_hold` `PENDING` de esa cuenta + `challengeId` (ver algoritmo e invariante 2).

// lifeResolution : CHALLENGE_APPROVED | CHALLENGE_FAILED | SHIELD_APPLIED 

##### **releaseAllPendingLifeHolds(accountId) → List<LifeHold>** 

**LifeHoldQueryService** 

##### **getLifeHold(lifeHoldId) → LifeHold** 

**LifeHoldExpirationScheduler** — **eliminado (2026-10-04, [#97](https://github.com/2026-P4-BE/tpi-accounting/issues/97)).** Los life holds no vencen por tiempo, así que no hay job de expiración ni `expireLifeHold`. Lo que sigue vigente de `CoinHoldExpirationScheduler` es solo para `coin_holds`. 

### **INVARIANTES** 

1. student_accounts (FK) debe existir y estar activa. 

2. A lo sumo un hold de vida por cuenta e intento (decisión 2026-11-19, issue #513: el protocolo de rondas de la PR #437 se descartó). La base lo garantiza con el índice único `uq_life_holds_account_challenge` (cuenta e intento). Un hold terminal no se reabre ni se reemplaza por otro del mismo intento.

3. quantity = 1 , siempre, sin variación posible. 

4. Desde PENDING se puede ir a cualquiera de los dos estados terminales ( COMMITTED , RELEASED ), y **solo** desde PENDING : un hold en estado terminal nunca vuelve a PENDING ni pasa a otro terminal. 

5. release_reason es NULL mientras status = PENDING , y NULL también cuando status = COMMITTED (la propia transición a COMMITTED ya explica el motivo: pérdida real, sin necesidad de un campo aparte). Solo se puebla cuando status es RELEASED . 

6. Si status = RELEASED, `release_reason` identifica la causa: `CHALLENGE_APPROVED`, `SHIELD_APPLIED`, `CHALLENGE_ABORTED`, `STALE_RESERVATION` o `ACCOUNT_DEACTIVATED`.

7. ACCOUNT_DEACTIVATED lo pone únicamente la baja de cuenta. 

8. reservedLives en student_accounts debe ser siempre reservedLives = Σ quantity de todos los life_holds PENDING de esa cuenta. 

9. La actualización de reservedLives (al crear) y de reservedLives / currentLives / totalLivesLost (al resolver) ocurre en la misma transacción que el cambio de status del hold, NUNCA en un paso separado. 

10. Cuando lifeResolution = CHALLENGE_FAILED , el asiento correspondiente en lives_ledgers es obligatorio y atómico con la transición del hold, no puede haber un hold COMMITTED sin su asiento, ni viceversa. 

11. Un life_hold no vence por tiempo (2026-10-04, #97): permanece PENDING hasta que lo cierra un evento de Motor (`CHALLENGE_COMPLETED` o `CHALLENGE_ABORTED`) o la baja de la cuenta. No existe ningún camino interno de Accounting que lo cierre por su cuenta. 

11. createLifeHold rechaza la operación si la cuenta no está activa (mismo criterio que AccountInactiveException en monedas). 

12. createLifeHold rechaza la operación si currentLives - reservedLives < 1 . 

##### **<mark>CASO ESPECIAL: DESAFÍO DE RECUPERACIÓN DE VIDAS  → Fase 2</mark>** 

Este tipo de desafío no consume vidas, por lo cual no es necesario realizar un hold. Además, "se ofrece únicamente a alumnos con 0 vidas vigentes" (PRD); esa regla la aplica Roadmap al abrir el intento, Accounting no la valida al liquidar. 

Corresponde un evento diferenciado porque tiene impactos distintos: 

## **<mark>4.b.b CICLO DE VIDA DE ÍTEMS DURANTE EL DESAFÍO</mark>** 

Cubre lo que le pasa a una instancia de inventory_items desde que el alumno la equipa hasta que el intento de desafío se resuelve. Es el mismo ciclo de reserva en dos fases que ya se usa para vidas (4.b.a): mientras el desafío está en curso, el ítem queda bloqueado; al liquidarse el intento, Motor de Desafíos le dice a Accounting qué hacer con cada ítem reservado. 

### **4.b.b.a Antes de iniciar el desafío: equipar ítems** 

Roadmap consulta, vía APIGATEWAY, las vidas y los ítems del estudiante en ese curso (ver sección 3). Cada vez que un estudiante abra la pantalla de Roadmap de un curso puede ver cuántas vidas y qué ítems tiene en ese momento. 

El equipado ocurre siempre antes de que el desafío arranque. Esto es simplemente la transición AVAILABLE `⇄` EQUIPPED del diagrama de estados (reversible en cualquier momento mientras el ítem no esté reservado): el alumno puede equipar y desequipar libremente. No genera ningún asiento en ningún ledger, es un cambio de estado puro sobre inventory_items .

> **Quién equipa (2026-10-10, confirmado por Roadmap).** Roadmap **quedó fuera de este flujo**: dejó de equipar el 2026-09-30, no tiene productor de `ITEM_EQUIP_REQUESTED` (su `app.kafka.topics.roadmap-events` está vacío) y su pantalla de inventario es de solo lectura. La decisión del 30/09 está escrita en su [tpi-roadmap#112](https://github.com/2026-P4-BE/tpi-roadmap/pull/112), mergeada el 2026-10-05, que registra que Roadmap ya no equipa y solo lee el inventario; en su `develop` no había productor de ese evento al 2026-10-10. Que este endpoint **reemplace al §5 de su acta** lo acordamos con ellos por chat el 2026-10-10: falta la constancia escrita de su lado, y hasta que llegue su §5 sigue vigente y sin marcar. Equipar ahora lo pide **el propio alumno por HTTP**, y el comando Kafka de abajo queda como camino alternativo, con su consumidor vivo y probado, por si alguien lo retoma. Era el corte del Sprint 2: la reserva de un desafío solo toma ítems `EQUIPPED` (`findEquippedItems`), así que sin nadie que equipe, un ítem comprado nunca entraba a un desafío.

**PUT /api/accounting/courses/{courseId}/accounts/me/items/equipped** → el alumno confirma su selección de equipamiento (implementado 2026-10-10).

- **El cuerpo es la selección completa**, no una orden de equipar: lo que viene listado queda `EQUIPPED` y lo que estaba equipado y no viene se desequipa. Una sola llamada hace las dos cosas y repetirla no cambia nada. Una lista vacía desequipa todo y es un pedido válido.
- Rol `STUDENT`; el `studentId` sale del `X-User-Id`, nunca de la ruta, como en toda ruta `/me`. Flag `app.inventory.equipment.enabled`, prendido en todos los perfiles.
- Cuerpos en **snake_case**, como el resto de los cuerpos HTTP. El consumidor es el front. Hasta 50 ítems por pedido.
- **Cada ítem va con su fila de la mochila (2026-10-25):** el cuerpo es `{"items": [{"item_instance_id": "...", "row": "PRACTICAL"}]}`, con `row` obligatoria (`PRACTICAL`, `THEORETICAL` o `ALL_CHALLENGES`; `EXERCISES_ONLY` se eliminó el 2026-11-06, tpi-market#352, y `ALL_CHALLENGES` se sumó el 2026-11-07 con el front). El cuerpo anterior (`item_instance_ids`, sin fila) ya no se acepta: es un `400`. La fila se guarda en `inventory_items.equipped_row` y es la que decide en qué desafíos entra el ítem (ver "Fila de la mochila" abajo). Un id repetido cuenta una vez, con la fila de su primera aparición. Un ítem ya equipado que viene en otra fila se mueve sin desequiparse.
- Una fila admite una sola instancia por `item_effect`. Un ítem `RESERVED` que conserva su fila también ocupa su efecto en ella, porque vuelve ahí al terminar el desafío. La que ya estaba equipada y permanece en esa fila conserva su lugar; una nueva instancia del mismo efecto sale en `rejected` con `DUPLICATE_EFFECT_IN_ROW` y `ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW`. Si se pide mover un ítem equipado a una fila ocupada por ese efecto, el traslado se rechaza y el ítem queda en su fila original. Si dos ítems ya estaban equipados en una fila por datos anteriores, el siguiente PUT conserva uno y desequipa el otro para restaurar la regla. El mismo efecto en otra fila sí se admite. El comando de Kafka aplica la misma regla.
- Si la selección completa omite un ítem `RESERVED`, la reserva sigue activa y conserva su fila: al cerrarse, anularse o liberarse sin gastarlo, el ítem vuelve a `EQUIPPED` en esa fila (decisión 2026-10-27). Listado en su misma fila no cambia nada y no se rechaza (por eso el front lo manda); en otra fila, `ITEM_NOT_AVAILABLE`.
- Respuesta `200`: `equipped` es **el conjunto en el que quedó la cuenta** (para pintar la pantalla), `items` es ese mismo conjunto con la fila de cada uno, `unequipped` lo que este pedido apagó, y `rejected` los ids de la selección que no se pudieron equipar, cada uno con su motivo (`ITEM_NOT_AVAILABLE` si está `RESERVED`, `CONSUMED` o `REVOKED`, `ITEM_NOT_OWNED_BY_STUDENT` si no es de esa cuenta, `PURCHASE_NOT_CONFIRMED` si el hold de su orden no está `COMMITTED`, `ROW_NOT_ALLOWED` si la fila no admite el alcance del ítem, `DUPLICATE_EFFECT_IN_ROW` si otra instancia ya ocupa ese efecto y fila). Un rechazo parcial no voltea el resto: es una operación parcial, igual que el comando. Un ítem ya equipado que viene en una fila que no admite queda en la que tenía, y sale en `equipped` y en `rejected`.

**Fila de la mochila (`equipped_row`, decisión 2026-10-25; sin `EXERCISES_ONLY` desde el 2026-11-06 y con `ALL_CHALLENGES` desde el 2026-11-07).** La fila donde el alumno equipa un ítem decide en qué desafíos se usa, y la reserva la respeta (`ChallengeItemSelector` elige por fila, no por alcance). Si además entra en un examen no lo decide la fila sino `usable_in_exams` del ítem (tpi-market#352): la fila `EXERCISES_ONLY`, que existía solo para los ítems `NO_EXAMS`, se eliminó junto con ese alcance. La migración `V20261108003000` pasó los `NO_EXAMS` a `ALL` con `usable_in_exams = false` y desequipó los que estaban en esa fila:

| Fila | Entra en | Alcances que la admiten |
|---|---|---|
| `PRACTICAL` | solo desafíos prácticos | `ALL`, `PRACTICAL_ONLY` |
| `THEORETICAL` | solo desafíos teóricos | `ALL`, `THEORETICAL_ONLY` |
| `ALL_CHALLENGES` | desafíos prácticos y teóricos | solo `ALL` (`V20261108003100`, `chk_inventory_items_all_challenges_row`) |

- Un ítem de "Todos los desafíos" (`ALL`) se pone en Prácticos, en Teóricos o en Todos los desafíos (`ALL_CHALLENGES`); en esa última entra en los dos tipos. El comando Kafka sin `row` lo manda a `ALL_CHALLENGES`. En cualquier fila, un examen lo reserva solo si `usable_in_exams = true`.
- La regla de un ítem por efecto (punto 9) sigue vigente: un desafío nunca recibe dos ítems del mismo efecto, por ejemplo dos multiplicadores de monedas, porque Motor los encadenaría. Se aplica en dos lugares: al equipar, que rechaza el mismo efecto dos veces en una fila (`DUPLICATE_EFFECT_IN_ROW`), y en la reserva, entre las dos filas que entran al desafío (la de su `content_type` y `ALL_CHALLENGES`): con el mismo efecto en las dos se reserva el más antiguo y el otro queda `EQUIPPED`. Un escudo de Teóricos no compite con uno de Prácticos en un desafío práctico porque Teóricos no entra.
- La fila se guarda mientras el ítem está `EQUIPPED` o `RESERVED` y vuelve a `NULL` en cualquier otro estado (`chk_inventory_items_equipped_row`). Cuando el desafío termina sin gastar el ítem, o lo gasta y le quedan cargas, vuelve a `EQUIPPED` en esa fila (decisión 2026-10-27); sin fila (reserva anterior a la fila, o una selección que lo omitió) vuelve a `AVAILABLE`. Pierde la fila cuando llega a `CONSUMED` o con la baja de la cuenta, y ahí el alumno lo vuelve a equipar.
- La migración `V20261031134916` le dio fila a los ítems ya equipados cuyo alcance admite una sola, y desequipó los `ALL` o sin alcance, que no tienen cómo saberla.
- `equip-summary` y el inventario del alumno devuelven `equipped_row` en cada ítem.
- El comando de Kafka acepta un `row` opcional para todos sus ítems. Sin él, cada ítem va a la fila de su alcance (`EquipmentRow.defaultRowFor`): `ALL` a `ALL_CHALLENGES`, `PRACTICAL_ONLY` a `PRACTICAL` y `THEORETICAL_ONLY` a `THEORETICAL` (desde el 2026-11-07; antes un `ALL` se rechazaba con `ROW_NOT_ALLOWED`).
- Un id ajeno **no se busca en la base**: la respuesta no dice si existe en otra cuenta. Es una de las tres diferencias con el comando de Kafka, que sí lo lee para distinguir el motivo. Las otras dos salen de que el HTTP contesta sobre una selección y el comando sobre una orden: un id ya `EQUIPPED` y listado queda en `equipped` por HTTP y se rechaza por Kafka (regla 4 de abajo), y desequipar algo que no estaba equipado se rechaza por Kafka y por HTTP simplemente se omite.
- Toma el lock de la cuenta y de todas sus instancias en orden de clave primaria (`lockByAccountId`), así dos pedidos a la vez del mismo alumno no se cruzan. Cuenta inactiva: `409` `ACCOUNT_INACTIVE`, no equipa nada.
- Corre en **READ COMMITTED**, por lo mismo que la reserva de desafío (4.b.b.b): `lockByKey` hace una lectura común antes del `FOR UPDATE`, y en `REPEATABLE READ` esa foto queda fijada mientras se espera el lock de la cuenta. Con la foto vieja, una reserva que confirmó en el medio se vería todavía `EQUIPPED` y el pedido la desequiparía, borrando en silencio una reserva que Motor ya recibió como confirmada. Además `lockByAccountId` recarga las filas con una lectura **con lock**, no común, así que el valor que devuelve es el último confirmado en cualquier aislamiento. Las dos mitades alcanzan por separado, así que `InventoryEquipmentConcurrencyMySqlIntegrationTest` tiene un caso para cada una, con dos sesiones contra MySQL real: la recarga con lock se prueba a propósito en `REPEATABLE READ`, que es el aislamiento con el que corre el ciclo de vida de la cuenta, y el pedido completo en su propio `READ COMMITTED`. Ninguno de los dos espera por reloj: fijan la foto de la transacción que lee con una lectura común explícita, que es la precondición real del error, y recién ahí dejan commitear la reserva. Se comprobó que los dos fallan si se revierten los arreglos (hallazgo de la revisión de Matías, PR #209).
- **No publica ningún evento**: no hay a quién responderle. Deja una línea de auditoría `ITEMS_EQUIPMENT_UPDATED` con los conteos, después del commit.

##### **EVENTO DE SOLICITUD PARA EQUIPAR ÍTEMS (hoy sin productor)**

**Tópico: accounting.events** (el 2026-09-25 se había acordado con Roadmap `accounting.inventory.commands`; contratos-kafka v3 lo reemplaza, ver "Convención de tópicos") — dominio nuevo, separado de `accounting.holds`: equipar un ítem no toca `coin_holds` ni `life_holds`. Es un pedido a Accounting (puede aceptarse o rechazarse), la misma dirección que `accounting.holds.commands`. **Hoy no tiene productor:** Roadmap no equipa ni envía equipamiento a Motor, y en su `src/` no hay nada que publique `ITEM_EQUIP_REQUESTED` ni `ITEM_UNEQUIP_REQUESTED`. Accounting mantiene el handler y la lógica de equipar y desequipar, que consume si alguien lo publica. El `producer` del ejemplo de abajo es solo ilustrativo del formato.

{ 

"event_id": "c4a1...", 

- "event_type": "ITEM_EQUIP_REQUESTED", 

- "timestamp": "2026-09-19T23:00:00Z", 

- "producer": "<producer del emisor>",

"payload": { 

"student_id": "stu-8821", "course_id": "crs-14", "item_instance_ids": ["item-901", "item-902"] } } 

#### **SERVICIO y MÉTODOS** 

**InventoryItemTransactionService** 

##### **equipItems(eventId, studentId, courseId, itemInstanceIds: List<UUID>) → EquipResult** 

**1.** Abrir transacción. 

**2.** Idempotencia por eventId . 

**3.** Validar cuenta activa. 

**4.** Deduplicar itemInstanceIds: si un mismo id aparece más de una vez en la lista, se procesa una sola vez. 

**5.** Para cada itemInstanceId de la lista: buscar con lock, validar pertenencia a la cuenta (studentId, courseId) , validar status = AVAILABLE . 

**6.** Los que pasan, transicionan a EQUIPPED y van a la lista equipped ; los que no, van a rejected con su motivo ( ITEM_NOT_AVAILABLE , ITEM_NOT_OWNED_BY_STUDENT , PURCHASE_NOT_CONFIRMED o ROW_NOT_ALLOWED si la fila no admite el alcance del ítem ). 

**7.** Persistir los cambios de los que sí se equiparon. 

**8.** Commit. 

**9.** Devolver el EquipResult con las dos listas. 

##### **Requiere estos records :** 

public record EquipResult( List<UUID> equipped, List<RejectedItem> rejected ) {} 

public record RejectedItem( UUID itemInstanceId, ItemRejectionReason reason ) {} 

public enum ItemRejectionReason { ITEM_NOT_AVAILABLE, ITEM_NOT_OWNED_BY_STUDENT, PURCHASE_NOT_CONFIRMED, ROW_NOT_ALLOWED, DUPLICATE_EFFECT_IN_ROW }

##### **EVENTO DE RESPUESTA → para que Roadmap escuche**

**Tópico: accounting.events** (el 2026-09-25 se había acordado con Roadmap `accounting.inventory.events`; contratos-kafka v3 lo reemplaza) — antes decía `accounting.holds`, incompleto y del dominio equivocado. Es un hecho que Accounting produce (ya se resolvió qué se equipó y qué no), no un pedido: misma dirección que `accounting.holds.events`, dominio `inventory` en vez de `holds`.

**ITEM_EQUIP_RESULT →** distingue entre los ítems que se pudieron equipar y los que no. 

{ "event_id": "e9b2...", "event_type": "ITEM_EQUIP_RESULT", "timestamp": "2026-09-19T23:00:00Z", "producer": "tema-08-accounting-service", "payload": {

"correlation_id": "c4a1...", "student_id": "stu-8821", 

"course_id": "crs-14", 

"equipped": ["item-901"], "rejected": [ { "item_instance_id": "item-902", "reason": 

"ITEM_NOT_AVAILABLE" } 

] } } 

##### **INVARIANTES** 

**1.** Es una operación parcial, no todo-o-nada — cada itemInstanceId de la lista se evalúa independientemente; el fallo de uno no impide que los demás se equipen. 

**2.** Idempotencia por eventId — reprocesar el mismo pedido no debe volver a transicionar ítems ya equipados por la primera ejecución, ni duplicar el resultado. 

**3.** Solo puede equiparse una instancia que pertenezca a la cuenta (studentId, courseId) que hizo el pedido — de lo contrario, ITEM_NOT_OWNED_BY_STUDENT . 

**4.** Solo puede equiparse una instancia en status = AVAILABLE — cualquier otro estado de origen ( EQUIPPED , RESERVED , CONSUMED , REVOKED ) resulta en ITEM_NOT_AVAILABLE , nunca en un intento de transición inválida. Además, el hold de la orden del ítem tiene que estar COMMITTED (ver 10). 

**5.** La transición resultante es siempre AVAILABLE `→` EQUIPPED — ninguna otra combinación de estados es válida para esta operación 

**6.** No hay validación de cupo — confirmado, ningún límite de cuántos ítems puede tener un alumno equipados a la vez. 

**7.** Un itemInstanceId repetido dentro de la misma lista de pedido no debería producir ningún efecto distinto de procesarlo una sola vez 

**8.** No genera ningún asiento en coins_ledgers ni lives_ledgers — es un cambio de estado puro sobre inventory_items , sin efecto en saldos. 

**9.** La regla de un solo ítem por verbo/efecto es una **decisión del equipo del 2026-10-18 para la reserva, extendida al equipamiento por fila el 2026-11-03 a pedido del usuario de la PR #443**. Se le comunicó a Motor en [tpi-engine-challenge#331](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/331), abierto hasta que confirmen y actualicen su documento. Nace de la propuesta del documento de Motor (`docs/G09-ACUERDO-EFECTOS-ITEMS.md`, su `develop` `722d738`, 2026-10-11), que todavía la llama abierta. El motivo sale del código de Motor: `AttemptRewardRules` recorre la lista de ítems reservados y aplica cada efecto uno tras otro (`for (ItemEffect effect : itemEffects) result = effect.applyCoins(result)`, `develop` `0dac358`, 2026-10-19), así que dos del mismo efecto se encadenarían. La reserva toma como máximo un ítem equipado por `item_effect` (texto exacto, sin alias; `item_effect` es `NOT NULL`, así que un efecto nulo no puede darse y el código, por defensa, no lo agrupa) y gana el que ordena primero (`created_datetime`, `remaining_uses`, `id`). Los ítems de otras filas aplicables que no son elegidos quedan `EQUIPPED`, sin reservar ni gastar. `equipItems` y el PUT rechazan otra instancia del mismo efecto en la misma fila con `DUPLICATE_EFFECT_IN_ROW`; una instancia en otra fila sigue admitida. Un reintento devuelve los ya reservados sin volver a elegir.

**10.** Solo se equipa un ítem cuya compra está confirmada. Mercado publica `ITEM_CONFIRMED`, Accounting acredita el ítem y responde `ITEM_CREDITED`, y recién después Mercado pide confirmar el cobro; entre las dos cosas el ítem existe pero no está pagado. Al equipar (por HTTP y por comando) se lee el hold de la orden del ítem (`coin_holds`, por cuenta y `order_id`): solo con el hold `COMMITTED` se equipa. Con el hold `PENDING` o `RELEASED`, o sin hold (queda un `WARN`), el ítem se rechaza con `PURCHASE_NOT_CONFIRMED` y sigue `AVAILABLE`. Desequipar no cambia. La lectura es de solo lectura y no toma locks de holds. El interruptor `app.inventory.equip.require-confirmed-purchase` (por defecto `true`) permite volver atrás: en `false` toda compra cuenta como confirmada. Un aporte a una meta colectiva (`COLLECTIVE_PURCHASE`) no se confirma de a uno, así que sus ítems no se equipan hasta el cobro en lote.

**10 bis.** Falla técnica (#508). Un `ITEM_CONFIRMED` que agota los reintentos se responde `ITEM_CREDIT_FAILED` con `TECHNICAL_FAILURE`, en una transacción propia: transitorio, nada se acreditó. El reenvío es de Mercado (tpi-market#436, mergeada a su `develop` el 2026-11-22, que cerró tpi-market#427): compra directa (hasta 2 veces; después cancela y libera) y subasta reenvían con otro `event_id`, y una meta colectiva queda `ITEM_FAILED` para resolución manual. Accounting no distingue el origen: responde igual a cualquier `ITEM_CONFIRMED`. Se responde solo si no hay instancia de la orden en la cuenta (`lockByAccountIdAndOrderId`, el lock de la orden: el intento bloquea antes la cuenta, acá se lee sin lock); sin cuenta, la orden no está acreditada y se responde igual. Con la orden acreditada (también si su instancia quedó `REVOKED`), un WARN y nada más. Una revocación anterior al ítem vive solo en `revoked_orders` y sí se responde: el reenvío recibe `ORDER_REVOKED`. Si después llega un crédito de la misma orden con el mismo `eventId`, gana el crédito (`uq_inventory_items_account_order`). Caso borde conocido: la ruta técnica y la de negocio comparten el id de la respuesta (`InventoryEventIds.of("ITEM_CREDIT_FAILED", eventId)`). Si el mismo `eventId` se reentrega y falla por negocio (por ejemplo, la cuenta se dio de baja), la respuesta técnica ya registrada gana y el motivo definitivo no sale; converge cuando Mercado reenvía con un `event_id` nuevo. En vidas no pasa: el rechazo de negocio usa un id aleatorio. El `eventId` de entrada no se marca como procesado.

**11.** Revocación (`ITEM_REVOKE_REQUESTED`, Mercado). Si la compra no se completa, Mercado pide quitar el ítem de la orden. Con la cuenta bloqueada se busca el ítem de la orden (hay uno solo por cuenta y orden): `AVAILABLE` o `EQUIPPED` pasa a `REVOKED` (quinto estado, terminal) y se responde `ITEM_REVOKED` con `revoked_item_count` 1; uno ya `REVOKED`, una orden sin ítem o una cuenta inexistente se responden con 0; `RESERVED` o `CONSUMED` no se quitan y se responde `ITEM_REVOKE_FAILED` con `ITEM_RESERVED` o `ITEM_ALREADY_CONSUMED`, con una línea de auditoría `ITEM_REVOKED` con `REJECTED` para conciliar. Si la orden no tenía ítem se anota en `revoked_orders`, y el `ITEM_CONFIRMED` que llegue después no se acredita: se responde `ITEM_CREDIT_FAILED` con `ORDER_REVOKED`, decidido dentro de la acreditación con la cuenta bloqueada y una lectura `FOR SHARE`. Un ítem `REVOKED` no aparece en las consultas del alumno y sí en el historial.

**12.** No requiere lock sobre student_accounts — a diferencia de los créditos/débitos, esta operación no toca ningún campo cacheado de la cuenta ( currentLives , totalBalance , reservedLives ), así que no hace falta SELECT ... FOR UPDATE sobre esa tabla — el lock relevante es por fila de inventory_items , no por cuenta.

### **4.b.b.b Inicio del desafío**

**Actualización de contrato (2026-09-26):** a pedido de Motor de Desafíos, el inicio de desafío dejó de ser un evento (`CHALLENGE_ATTEMPT_RESERVATION_REQUESTED`/`CREATED`/`REJECTED` sobre `challenges.reservations`/`accounting.holds`) y pasó a ser un endpoint HTTP síncrono por el Gateway. Motor necesita el resultado (reserva creada o motivo de rechazo) para decidir si el intento arranca — es exactamente el criterio del `CLAUDE.md` para usar el camino síncrono ("si necesito la respuesta para seguir, es sincrónico por el gateway") en vez de un evento. Esto reemplaza todo lo que decía esta sección antes de esa fecha.

**Actualización de contrato (2026-10-04, pedido de Motor en la [issue #101](https://github.com/2026-P4-BE/tpi-accounting/issues/101) de este repo, "Ajuste en challenge-reservations: reemplazo de TTL por indicador de vida en juego (lifeAtStake) y liberación orientada a eventos"):** `ttlSeconds` sale del request y entra `lifeAtStake`, y `lifeHoldId` puede ser `null`. **`expiresAt` sale de la respuesta por decisión de Accounting (2026-10-05), no por pedido de Motor:** el ejemplo del issue lo mantenía, pero el hold no vence por tiempo y su cliente solo lo usa para validar. Motor ya dejó de validarlo (su #98, mergeada el 2026-10-06), así que su ausencia no genera 502. **Motor ya manda `life_at_stake`:** su `tpi-engine-challenge#100` (mergeada el 2026-10-06; reemplazó a su #84, revertida por su #96) cambió su request a `life_at_stake` y su respuesta ya no tiene `expires_at` (verificado en su `develop`, 2026-10-09). No queda gate de deploy; la #107 de este repo se mergeó el 2026-10-06. Motivos: (1) el TTL no se puede estimar, porque un intento incluye la corrección, que puede tardar desde un segundo hasta varias horas (ver 4.b.a); (2) no todo intento pone una vida en riesgo: el alumno solo arriesga una vida cuando no le quedan reintentos, y aun sin vida en juego se reservan los ítems equipados que aplican. **Motor calcula `lifeAtStake`** según los reintentos del alumno; Accounting no lo calcula, solo lo respeta (mismo criterio de "Accounting no calcula valores" del `CLAUDE.md`).

#### **Protocolo de reserva (único)**

**Decisión 2026-11-19 ([issue #513](https://github.com/2026-P4-BE/tpi-accounting/issues/513)):** la reserva de un desafío tiene una sola forma, la que se describe acá. El protocolo de rondas (holds por generación, PR #437) se descartó: Motor no lo va a usar y Prácticos resolvió de otro modo la activación fallida de un práctico. Accounting no ofrece liberar una reserva sin cerrar el intento. El flag `round-protocol-enabled` estuvo apagado desde que se mergeó (2026-11-04), así que la reserva nunca corrió con rondas. El código y el esquema del protocolo se revirtieron (migración `V20261119150000`).

**Idea central**

- Un intento de Motor tiene **una sola reserva**: un hold de vida (opcional, según `life_at_stake`) y el conjunto de ítems que aplican.
- `challenge_id` de Accounting es el `attempt_id` de Motor. La reserva se identifica por cuenta (`student_id + course_id`) e intento.
- Dura hasta que Motor cierra el intento o hasta la baja de la cuenta. No vence por tiempo (decisión 2026-10-04).
- Es un endpoint HTTP síncrono, porque Motor necesita la respuesta para decidir si el intento arranca. Lo llama un servicio (`MS` con el scope `accounting.reservation.write`), nunca una persona.

**Qué hace `POST .../challenge-reservations`, paso a paso**

Corre en `READ COMMITTED`, con la cuenta bloqueada (`SELECT ... FOR UPDATE`) desde el primer paso.

|#|Paso|Si no se cumple|
|---|---|---|
|1|Bloquea la cuenta por `student_id + course_id` y abre el contexto de su organización|Cuenta inexistente|
|2|Exige la cuenta activa|`ACCOUNT_INACTIVE`, con o sin vida en juego|
|3|Consulta `challenge_settlements`: ¿el intento ya tiene un cierre (liquidación o anulación)?|409 `CHALLENGE_ALREADY_RESOLVED`|
|4|Busca el hold de vida del intento|Un hold que ya no está `PENDING` también da `CHALLENGE_ALREADY_RESOLVED`|
|5|Si hay uno `PENDING`, es un **reintento**: devuelve la misma reserva (hold e ítems) sin tocar nada y cuenta `retried`||
|6|Con `life_at_stake = true`: crea el hold de vida (las vidas pasan de disponibles a reservadas)|409 `INSUFFICIENT_LIVES`|
|7|Con `life_at_stake = false`: no crea hold y no consulta ni toca las vidas||
|8|Reserva los ítems equipados que aplican (tabla siguiente)||
|9|Responde 201 y, después del commit, cuenta `created`||

Un pedido que llega mientras otro de la misma cuenta tiene el lock espera ese lock. Un cuerpo inválido (por ejemplo, `life_at_stake` ausente) es `INVALID_REQUEST`. Los rechazos salen con la forma fija `{reason, code, message}`, que Motor lee por `reason`.

**Qué ítems entran** (`ChallengeItemSelector`)

Los filtros se aplican en este orden, como un AND:

|Orden|Filtro|
|---|---|
|1|Se descartan los boosts sin factor. Un boost por tiempo entra solo mientras está vigente|
|2|Fila de la mochila según `content_type`: `PRACTICAL` o `THEORETICAL`, y siempre `ALL_CHALLENGES`|
|3|`usable_in_exams`, solo si `is_exam = true`|
|4|`item_filter` del profesor: `items_allowed` y `allowed_effects`|
|5|**Uno por efecto** (`item_effect`): gana el `created_datetime` más antiguo, luego el de menos `remaining_uses`, luego el `id`|
|6|Tope `max_items`, que cuenta efectos distintos|

Los elegidos pasan de `EQUIPPED` a `RESERVED` con el `challenge_id` del intento. Si el intento ya tiene ítems reservados, un reintento devuelve esos mismos y no vuelve a elegir.

**Cómo termina la reserva**

|Evento|Hold de vida|Ítems|
|---|---|---|
|`CHALLENGE_COMPLETED` aprobado|`RELEASED` con `CHALLENGE_APPROVED`|Se gastan según su regla de consumo; los que no, vuelven a su fila|
|`CHALLENGE_COMPLETED` desaprobado, sin escudo listado y reservado|`COMMITTED`: la vida se pierde (`CHALLENGE_FAILED`)|Igual que arriba|
|`CHALLENGE_COMPLETED` desaprobado, con escudo listado y reservado|`RELEASED` con `SHIELD_APPLIED`: la vida se conserva|El escudo gasta una carga|
|`CHALLENGE_ABORTED`|`RELEASED` con `CHALLENGE_ABORTED`|Todos vuelven a su fila|
|Baja de la cuenta|`RELEASED` con `ACCOUNT_DEACTIVATED`|Vuelven a `AVAILABLE`|
|Job de reservas trabadas (`StaleReservationReleaseJob`, prendido en prod)|`RELEASED` con `STALE_RESERVATION`, solo si Motor confirma que el intento terminó|Vuelven a su fila|

**Un ítem reservado que no se gastó vuelve a `EQUIPPED` en su misma fila** (decisión 2026-10-27). Solo cae a `AVAILABLE` si no tiene fila, porque el `CHECK` de la base no admite `EQUIPPED` sin fila. Una selección completa del alumno que omite un ítem `RESERVED` no le quita la reserva ni la fila.

**Garantías**

- A lo sumo un hold de vida por cuenta e intento (índice único original `uq_life_holds_account_challenge`).
- Repetir el pedido devuelve la misma reserva. Un intento con un cierre registrado no se vuelve a reservar.
- `reservedLives` coincide siempre con la suma de los holds `PENDING` de la cuenta, y se actualiza en la misma transacción que el hold.
- Liberar una reserva no es un cierre: no escribe `challenge_settlements` ni `processed_events`.
- Si Motor nunca cierra un intento, la vida y los ítems quedan reservados. Es un riesgo asumido (4.b.b.b, R3). El job de reservas trabadas lo cubre solo cuando está prendido.

#### **Endpoint: iniciar reserva de desafío**

**POST** `${app.api.private-path}/courses/{courseId}/challenge-reservations`

> **Solo snake_case (decisión 2026-10-08, issue #116).** El pedido y la respuesta usan una sola forma: snake_case (`student_id`, `life_hold_id`, `reserved_items[].item_instance_id`, etc.). Un pedido en camelCase se rechaza con `INVALID_REQUEST` (400) y la respuesta no trae ninguna clave camelCase. Los ejemplos de abajo muestran esa forma.

Llamado por Motor de Desafíos (tema-05), service-to-service por el Gateway. `@PreAuthorize("hasRole('MS')")` — nunca una persona detrás de este endpoint.

**Request body:**
```json
{
  "student_id": "stu-8821",
  "challenge_id": "chl-450",
  "challenge_type": "NORMAL",
  "content_type": "PRACTICAL",
  "life_at_stake": true,
  "item_filter": { "items_allowed": true, "allowed_effects": ["ABSORB_FAILURE"], "max_items": 1 },
  "is_exam": false
}
```

`lifeAtStake` (boolean, **obligatorio**): si el intento arriesga una vida. Con `true`, Accounting crea el hold de vida y reserva los ítems; con `false`, reserva solo los ítems y **no crea hold** (no consulta ni toca las vidas, así que tampoco puede salir `INSUFFICIENT_LIVES`). Si falta, el pedido se rechaza con `INVALID_REQUEST` (400): no se asume ningún valor por defecto.

**`is_exam` (opcional, tpi-engine-challenge#294 y #337, decisión 2026-10-21; desde el 2026-11-06 por `usable_in_exams`, tpi-market#352):** si el intento es un examen. Decide los ítems con `usable_in_exams = false`:

| `is_exam` | Accounting |
|---|---|
| `true` | no reserva los ítems con `usable_in_exams = false`; los demás de la fila del `content_type` se reservan como siempre |
| `false` o ausente | el intento no es examen: todos los ítems de la fila del `content_type` entran, con o sin `usable_in_exams` (siguen el `item_filter`, el efecto permitido, uno por efecto y el tope) |
| texto, número o `null` explícito | `INVALID_REQUEST` (400) con la forma `{reason, code, message}`, igual que `life_at_stake` |

No se guarda ni hay evento: es solo HTTP. Un reintento con hold devuelve la reserva original; sin hold y con ítems ya `RESERVED`, esos; sin hold y sin nada reservado aplica el `is_exam` del reintento (mismo límite que el `item_filter`, R5; Motor lo congela en el intento, así que no debería cambiar). Si Motor no lo manda (su #337 se mergeó el 2026-10-22; lo informa solo si Roadmap lo informa) llega ausente y los `NO_EXAMS` se reservan siempre.

**`item_filter` (opcional, issue #188, pedido de Motor G09-HU43):** la política de ítems que el profesor fijó para la versión del desafío. Sin `item_filter` (o `null`) el comportamiento es el de siempre. La respuesta no cambia. Los nombres JSON los manda Motor (`ItemFilter.java` y `ChallengeReservationRequest.java`; confirmado por lectura del repo de Motor, `develop` `895ae75`, 2026-10-15).

- `items_allowed` (boolean estricto, solo `true`/`false`): `false` reserva cero ítems y responde `reserved_items: []`. `life_at_stake` sigue decidiendo el hold de vida por separado: con `true` el hold se crea igual.
- `allowed_effects` (lista de textos no vacíos): vacía o ausente permite todos los efectos; con elementos, solo esos códigos, comparados como texto exacto (sin ignorar mayúsculas). Un efecto que no existe no se rechaza, simplemente no coincide con nada. Límite conocido: se compara con el `item_effect` guardado, que es el que emite Mercado. Hoy Motor reenvía el alias `SHIELD` (el que guarda el front), que no coincide con `ABSORB_FAILURE`, así que no reserva el escudo. Lo resuelve Motor ([tpi-engine-challenge#313](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/313)); Accounting no traduce alias. Un elemento en blanco o `null` es `INVALID_REQUEST`, y también una lista de más de 50 elementos (`ItemFilter.MAX_ALLOWED_EFFECTS`, 2026-11-14): muy por encima de los efectos que existen, solo acota el cuerpo.
- `max_items` (entero estricto, `>= 0`): ausente es sin tope, `0` es cero ítems, un positivo es el máximo de **instancias distintas** (un ítem de varias cargas cuenta como 1). Un negativo, un texto (`"1"`) o un decimal (`1.5`) es `INVALID_REQUEST`.
- Es un AND con lo que ya existía, en este orden: primero se descartan los boosts sin factor (ver abajo), después la fila de la mochila según `content_type` y `is_exam` (`equipped_row`: `PRACTICAL` o `THEORETICAL` según el `content_type`, y `ALL_CHALLENGES` siempre; desde el 2026-10-25, antes era el `applicable_challenge_scope`), después `usable_in_exams` si `is_exam` es `true` (desde el 2026-11-06), después el efecto permitido, después **uno por efecto** (punto 9) y después el tope. Por eso el tope cuenta efectos distintos: un duplicado no ocupa un lugar.
- Si hay más elegibles que `max_items`, se queda con: 1) el `created_datetime` más antiguo, 2) el de menos `remaining_uses`, 3) el `id` en el orden de `UUID` con signo (uno que empieza con 8 a f va antes que uno que empieza con 0 a 7) (desempate técnico). El orden se hace en Java, no depende de cómo devuelva las filas la base, y vale también sin tope: `reserved_items` sale siempre en ese orden.
- Un `null` explícito en `item_filter` o en cualquiera de sus campos equivale a ausente. Un campo desconocido dentro de `item_filter` se ignora (como en el resto del request).
- **Reintento con el mismo `challenge_id` y otro filtro:** gana el primer pedido, siempre que haya reservado al menos un ítem o creado un hold; el reintento devuelve esas mismas instancias y no vuelve a filtrar. **Límite conocido (riesgo R5 del `item_filter`):** si el primer pedido no reservó ningún ítem y no hubo hold (por ejemplo, `items_allowed: false` sin vida en juego), el segundo no puede saber que es un reintento y aplica su propio filtro. Hoy no se da: Motor reintenta con el filtro de la versión fijada del intento (`itemReservationPolicy` lee `versions.pinned(attempt)`) y, si la reserva falla, el intento queda `PROVISIONING` y `resume` repite el pedido con los mismos términos (Motor `develop` `2ae665b`, 2026-10-17). El único caso posible es que el primer pedido vacío se confirme y la respuesta no llegue a Motor, y que el alumno equipe algo en el medio: no hay inconsistencia, porque Motor nunca vio esa respuesta. **Límite asumido (2026-10-17, decisión de Flor):** se revisa solo si Motor cambia cómo arma el filtro del reintento. No se agrega columna ni migración, y no hay un 409 ni un motivo de rechazo nuevo.
- **Un solo ítem por efecto:** decidido para la reserva el 2026-10-18 y extendido al equipamiento por fila el 2026-11-03 a pedido del usuario de la PR #443 (punto 9; aviso original a Motor en tpi-engine-challenge#331). Con varios del mismo efecto se reserva uno y el tope cuenta efectos distintos. No hay un motivo `ITEM_FILTER_MISMATCH` ni validación de un catálogo de efectos.

`challengeType`/`contentType` viajan como `String` en este endpoint, pero solo se aceptan los valores exactos de los enums `ChallengeType` (`NORMAL`, `LLM`, `LIVES`) y `ContentType` (`THEORETICAL`, `PRACTICAL`): mayúsculas, sin espacios, sin alias. Cualquier otro valor, también vacío o en blanco, es 400 `INVALID_REQUEST` (`VALIDATION_ERROR`) con el campo en el mensaje, nunca el valor recibido, y no se reserva nada; Motor lo traduce a 502 `accounting-reservation-invalid`. La validación es un `@Pattern` sobre el `String` (`CHALLENGE_TYPE_REGEXP` y `CONTENT_TYPE_REGEXP` del record) y un test la mantiene en sincronía con los enums. La reserva todavía no rutea por tipo. Solo `contentType` se usa: decide qué ítems equipados aplican. `challengeType` no rutea nada todavía en este endpoint — el caso `challengeType = LIVES` (recuperación) no se rutea en este endpoint (ver 4.b.b.b, punto `challengeType = LIVES`).

**Nota sobre `challengeId` (confirmado con Motor, 2026-09-28; la liquidación usa el mismo valor, ver 4.b.b.c):** lo que Accounting llama `challengeId` acá es en la práctica el `attemptId` de Motor — un id nuevo por cada intento, incluso reintentando el mismo desafío tras desaprobar. No es el `challengeId` real de Motor (fijo por desafío entre intentos). El equipo decidió no renombrar el campo en nuestro código/base para evitar un refactor grande — queda como `challengeId` de nombre, con esa semántica real.

**Respuesta — éxito (201 Created):**
```json
{
  "life_hold_id": "lh-501",
  "student_id": "stu-8821",
  "course_id": "crs-14",
  "challenge_id": "chl-450",
  "reserved_items": [
    { "item_instance_id": "item-901", "effect": "ABSORB_FAILURE", "multiplier": null },
    { "item_instance_id": "item-902", "effect": "BOOST_COINS", "multiplier": 2.75 }
  ]
}
```
(`reservedItems` puede venir vacío si no había ítems equipados aplicables — no es un error.)

**`multiplier` en `reserved_items` (tpi-accounting#439):** el factor guardado con la unidad, para que Motor aplique el que el alumno compró. Sale igual en la reserva inicial y en los reintentos. Un ítem que no es boost lo trae en `null`, explícito. Accounting sigue acreditando el total de monedas que manda Motor: la liquidación no multiplica nada.

**Boosts sin factor (decisión de Flor, 2026-11-04, opción A):** un boost acreditado antes del cambio no tiene factor y no se inventa uno. No se reserva: queda `EQUIPPED`, sin gastar cargas ni dejar transición. Se descarta antes de "uno por efecto" y del tope, así que no le gana el lugar a un boost del mismo efecto que sí tiene factor ni ocupa un lugar de `max_items`. Vale para la reserva y para el preview, y un id fijado de uno de estos boosts rechaza la reserva con `ITEM_NOT_AVAILABLE`. Un escudo sin factor se reserva como siempre.

**Límite conocido:** un ítem que ya estaba `RESERVED` antes del cambio se devuelve con `multiplier` en `null` en un reintento, sin liberarlo ni modificarlo. Motor rechaza un boost sin factor, así que ese intento depende de cómo lo trate Motor.

Con `lifeAtStake = false`, `lifeHoldId` viene en `null` y `reservedItems` sigue con los ítems que aplican (puede ser vacío). La respuesta ya no lleva `expiresAt`: la reserva no vence por tiempo.
```json
{
  "lifeHoldId": null,
  "studentId": "stu-8821",
  "courseId": "crs-14",
  "challengeId": "chl-450",
  "reservedItems": [
    { "itemInstanceId": "item-901", "effect": "ABSORB_FAILURE", "multiplier": null }
  ]
}
```

**Respuesta — rechazo:**
```json
{
  "reason": "INSUFFICIENT_LIVES",
  "code": "ACCOUNTING_INSUFFICIENT_LIVES",
  "message": "El alumno no tiene vidas disponibles para reservar"
}
```

Motivos de rechazo hoy, todos con la forma `{reason, code, message}` (también el 400). Motor decide por `reason`, que no cambia; `code` es el del contrato común de errores (#247) y su tabla está en `docs/api_doc/error-catalog.md`:
- `INVALID_REQUEST` (400): el cuerpo no pasa la validación (por ejemplo, falta `lifeAtStake`, o un `item_filter` con `max_items` negativo o no entero, o con un elemento en blanco o más de 50 elementos en `allowed_effects`, o un `student_id` o `challenge_id` de más de 36 caracteres, el largo de las columnas `CHAR(36)`) o no es JSON válido. Motor lo trata como pedido inválido por el código 400, sin mirar el texto (tpi-engine-challenge `895ae75`).
- `ACCOUNT_NOT_FOUND` (404).
- `ACCOUNT_INACTIVE` (409): se valida apenas se bloquea la cuenta, antes del registro de cierres y del hold, así que sale también sin vida en juego (`life_at_stake = false`) y en un reintento sobre un hold ya existente (2026-10-17).
- `INSUFFICIENT_LIVES` (409, mismo ejemplo del contrato de Motor): solo con `lifeAtStake = true`.
- `ITEM_NOT_AVAILABLE` (409): un ítem equipado dejó de estar disponible entre la lectura y la reserva (por ejemplo, el alumno lo desequipó). Se revierte todo, también el hold.
- `CHALLENGE_ALREADY_RESOLVED` (409): el hold de ese `challengeId` ya no está `PENDING` (se resolvió o se liberó). También se rechaza un intento con un cierre registrado en `challenge_settlements` (liquidación o anulación), con o sin hold (2026-10-15, R5). Límite conocido: un intento cerrado antes de la tabla no tiene fila, así que sin hold se vuelve a aceptar. Motor lo pasa tal cual como rechazo de negocio, sin tratamiento propio (`895ae75`).
- `RESERVATION_IN_PROGRESS` (503, con `Retry-After`; antes 409, #515 HOLD-03): sale ante un timeout de lock o un deadlock sobre la cuenta (la reserva compite con un archivado o un cobro en lote; la transacción se revirtió entera) y como red de seguridad ante un hold duplicado, que no debería darse. Dos pedidos simultáneos para el mismo `challengeId` se serializan por el lock de cuenta y el segundo recibe la misma respuesta 201 que el primero (ver paso 1). Si igual llegara, para Motor significa "reintentá", no "rechazado". Motor reconoce este texto exacto y lo traduce a 503 con `Retry-After` (`895ae75`). **Límite conocido (2026-11-22, #556):** desde HOLD-03 este rechazo es un 503 y el API Gateway cuenta los 503 como falla de su circuit breaker (uno por servicio: `statusCodes` 500, 502, 503 y 504, ventana de 20 llamadas, 50 % de fallas, 10 s abierto; `tpi-api-gateway`, `develop` `337cd9f`, 2026-11-21). Una ráfaga de `RESERVATION_IN_PROGRESS` puede abrirlo para todo `accounting-service`: mientras está abierto, el Gateway responde un 503 `service-unavailable` con `Retry-After` a cualquier ruta del servicio, no solo a la reserva. Antes era un 409 y no contaba. Se decidió no pedirle nada al Gateway. Con la configuración de la plataforma el tiempo no es el problema: el lock de la reserva espera como mucho 5 s (`innodb_lock_wait_timeout=5` en `MysqlConnectionConfig`, más 3 s de `hikari.connection-timeout`) y el time limiter del Gateway para `accounting-service` es `GATEWAY_TIMEOUT` (3 s por defecto, 25 s en `config/api-gateway.env` de `tpi-system-compose`; no hay una entrada propia del servicio; con el valor por defecto de 3 s, un lock de 5 s lo superaría). Lo que cuenta para el breaker es el estado 503 de nuestra respuesta, no un timeout.

**Límite conocido del reintento sin vida en juego (HOLD-07, #556):** con `life_at_stake = false` no hay hold, y solo los ítems ya `RESERVED` distinguen un reintento de un pedido nuevo. Si el primer pedido no reservó ningún ítem (el alumno no tenía nada equipado), el reintento tampoco los ve: responde igual, pero se cuenta como `created` y no como `retried` en `accounting.challenges.reservations`. Solo afecta a la métrica.

**SERVICIO ORQUESTADOR PARA INICIAR DESAFÍO →** operación compuesta (ítems y, con vida en juego, vida; todo o nada), toda dentro de una única transacción.

### **ChallengeReservationService**

**createChallengeReservation(studentId, courseId, challengeId, contentType, lifeAtStake, itemFilter)** **`→` ChallengeReservationResponse** (`itemFilter` es un `ItemSelectionFilter` de inventario; `none()` si el pedido no trae `item_filter`)

**1.** Bloquea la cuenta (`accountAccessService.lockByKey`) antes de cualquier otra lectura, en una transacción READ COMMITTED. Así cada lectura posterior al lock ve lo que otro pedido de la misma cuenta acaba de confirmar: un pedido simultáneo para el mismo `challengeId` ve el hold del otro (paso 2) y recibe la misma respuesta, y uno para otro desafío ya no ve como `EQUIPPED` un ítem que el otro reservó (paso 4). En REPEATABLE READ no alcanzaría con bloquear primero: `lockByKey` hace una lectura común antes del `FOR UPDATE`, y esa lectura ya fija la foto de la transacción (revisión de Bruno, PR #55).

**1.b.** Con la cuenta ya bloqueada y antes de mirar el hold, consulta `challenge_settlements` (`settlementService.requireNotClosed`, solo lectura): si el intento ya tiene un cierre (liquidación o anulación), rechaza con `CHALLENGE_ALREADY_RESOLVED`, con o sin hold, sin crear hold ni reservar ítems (2026-10-15, R5). Un intento cerrado antes de la tabla no tiene fila (sin backfill).

**2.** Si ya existe un `life_hold` para esa cuenta+`challengeId` (`lifeHoldTransactionService.findLifeHold`, bajo el lock de cuenta; el orquestador no accede al repositorio):
   - Si está `PENDING`: no crea uno nuevo — devuelve el existente (idempotencia ante un reintento), con su `lifeHoldId` y reconstruyendo `reservedItems` con `inventoryItemService.findReservedItemsForChallenge`. La respuesta es la del pedido original: no se compara el `lifeAtStake` del reintento con el del primer pedido.
   - Si no está `PENDING`: rechaza con `CHALLENGE_ALREADY_RESOLVED` — ese `challengeId` ya quedó resuelto, no es un reintento válido. No hay una rama de "vencido": el hold no vence por tiempo.

**3.** Si no existe y `lifeAtStake = true`: delega en `lifeHoldTransactionService.createLifeHold(account, challengeId)` (sin TTL desde la #97) con la cuenta ya bloqueada en el paso 1 — un solo lock de cuenta por transacción. Valida cuenta activa y vida disponible. `AccountNotFoundException` sale del paso 1; `AccountInactiveException`/`InsufficientLivesException` salen de acá. El `@ControllerAdvice` de este endpoint las traduce al `reason` correspondiente. Con `lifeAtStake = false` este paso se saltea: no hay hold, `reservedLives` no cambia y `lifeHoldId` queda en `null`.

**4.** Delega en `inventoryItemService.reserveApplicableItemsForChallenge(accountId, challengeId, contentType, itemFilter, isExam)`; la regla de qué ítems aplican es de inventario, no del orquestador:
   - Si el `challengeId` ya tiene ítems `RESERVED`, devuelve esos y no reserva nada más. Así un reintento **sin hold** (sin vida en juego) recibe la misma respuesta: para entonces los ítems ya no están `EQUIPPED`.
   - Si `items_allowed` es `false` o `max_items` es `0`, devuelve la lista vacía **sin leer los equipados**.
   - Si no, toma los ítems `EQUIPPED` de la cuenta, descarta los boosts sin factor y filtra el resto por la fila donde se equiparon (`equipped_row`) vs. `contentType`: `PRACTICAL` en desafíos prácticos, `THEORETICAL` en teóricos y `ALL_CHALLENGES` en los dos; si `is_exam` es `true`, además descarta los que tienen `usable_in_exams = false`. El alcance (`applicable_challenge_scope`) ya se controló al equipar, cuando se validó que la fila lo admite; todo ítem tiene alcance (la columna es `NOT NULL`). Un ítem `EQUIPPED` sin fila no entra a ningún desafío.
   - Sigue el filtro de efectos (`allowed_effects`), después deja un solo ítem por `item_effect` y, si hay `max_items`, se ordena (`created_datetime`, `remaining_uses`, `id`) y se corta en ese tope.
   - Reserva todos con lock, todo o nada. Si alguno ya no está `EQUIPPED`, lanza `ItemNotAvailableException` (`ITEM_NOT_AVAILABLE`) y la transacción revierte entera: el hold (si se creó), `reservedLives` y los ítems.

**5.** Devuelve la respuesta (éxito o rechazo) — ya no hay que traducir el resultado a un evento.

**PENDIENTES (verificados contra el código el 2026-09-30; los riesgos que abrió el cambio a `lifeAtStake` del 2026-10-04 están en la sección siguiente):**
- **Ítems fuera de exámenes (resuelto el 2026-10-21, `usable_in_exams` desde el 2026-11-06):** se reserva según `is_exam` (ver arriba). El contrato con Motor lo fijan los fixtures `reservation-exam.json` y `reservation-not-exam.json` (tpi-engine-challenge#337, mergeada el 2026-10-22).
- **`CHALLENGE_ALREADY_RESOLVED`, `RESERVATION_IN_PROGRESS` e `INVALID_REQUEST`:** los tres están implementados (`ChallengeReservationExceptionHandler`) y probados (`ChallengeReservationControllerTest`). Motor los atiende según su código (confirmado por lectura del repo de Motor, `develop` `895ae75`, 2026-10-15) y su doc de integración, sin un acuerdo escrito en un issue: `RESERVATION_IN_PROGRESS` por su texto exacto (`GatewayChallengeReservationClient.java`, l.45 y 133-135), `CHALLENGE_ALREADY_RESOLVED` lo pasa tal cual como rechazo de negocio e `INVALID_REQUEST` lo decide por el código 400, sin mirar el texto (l.124-126). Ver `docs/integration/accounting-reservation-rejections.md` de Motor (`0bf74fa`, 2026-10-12).
- **Scope y cargas de los ítems desde Mercado (resuelto):** `ITEM_CONFIRMED` trae `maxCharges` y `applicableChallengeScope`, y `creditItem` los guarda tal cual (ya no existe `InventoryCatalog`). Queda pendiente del lado de Mercado que empiece a mandarlos, y los ítems por tiempo (`max_charges: null` con `duration_minutes`), que desde el #447 (PR A) se acreditan sin cargas y con vencimiento; su reserva, el cierre del intento y el rechazo de equipar uno vencido son de la PR B (2026-11-05); su vencimiento por job, hecho en la PR C (2026-11-06).
- **`lockByKey` en REPEATABLE READ:** `lockByKey`/`lockById` (Persona 1) buscan la cuenta con una lectura común y recién después toman el `FOR UPDATE`, así que en REPEATABLE READ una lectura posterior al lock puede no ver lo que otra transacción confirmó mientras se esperaba. La reserva de desafío lo resuelve con READ COMMITTED. **Un caso confirmado y arreglado (2026-10-10, revisión de Matías a la PR #209):** la selección de equipamiento era el otro flujo con esta carrera y podía borrar una reserva ya confirmada; ahora también corre en READ COMMITTED, y `lockByAccountId` recarga con una lectura con lock, que es correcta en cualquier aislamiento. **La liquidación y la anulación (`ChallengeLiquidationFlow.runAttempt` y `ChallengeAbortFlow.runAbort`, que `ChallengeResolutionServiceImpl` solo delega) corren en READ COMMITTED desde el 2026-10-16**, con un template común (`ChallengeClosureTransactions.attemptTransaction`, `REQUIRED`). Ninguna lectura de esos flujos depende de ver la misma foto dos veces. Si el listener llegara a correr dentro de una transacción, el template se uniría a ella y el aislamiento no se aplicaría (hoy no abre ninguna). El rechazo (`publishRejection` de cada flujo, que pasa por `ChallengeClosureTransactions.publishInNewTransaction`) sigue en `REQUIRES_NEW`. **Desde el Sprint 3 es regla del equipo** (propuesta en la PR #209): todo flujo que bloquea y después lee corre en READ COMMITTED. Con esa regla se pasó también el alta de cuenta (`AccountLifecycleServiceImpl.enroll`), aunque ahí la carrera no se reproduce: `lockByKey` recarga con `refresh ... FOR UPDATE` y el inventario se lee con lock. `AccountDeactivationMySqlIntegrationTest.reenrollmentSeesUnenrollmentCommittedAfterItsFirstAccountRead` lo protege contra regresiones: una baja confirma mientras el alta espera el lock, y el alta tiene que reactivar.
- **`challengeType = LIVES` en este mismo endpoint:** el servicio no rutea por tipo, pero el controller rechaza `LIVES` con `life_at_stake = true` con 400 `INVALID_REQUEST` (#515, HOLD-01); `LIVES` con `false` se acepta. Si un cierre `LIVES` llega igual con hold de vida o ítems `RESERVED`, `recover` los libera, deja `CHALLENGE_FLAG_MISMATCH` con `LIVES_WITH_LIFE_AT_STAKE` y liquida igual. El motivo sale también cuando no hay hold y solo quedan ítems `RESERVED`: el nombre habla de la vida en juego, pero la condición es "hold o ítems reservados". **Resuelto (2026-10-09, HU18 T08):** Motor no llama este endpoint para un intento de recuperación. `AttemptResumption.resume`, por donde pasa todo inicio de intento, aprovisiona y activa un intento `RECOVERY` sin pedir reserva (`develop` `46ae0fb` de `tpi-engine-challenge`). Su cliente tiene el mapeo `RECOVERY → LIVES`, pero ese camino no se usa, así que no hace falta rutear por tipo.

**Performance de la reserva (Sprint 3, F1, 2026-10-18):** La reserva de desafío se midió con `ChallengeReservationBenchmark` (`docs/observability/metrics.md`, "Reserva de desafío") y no se cambió nada. Una reserva tarda 22 ms sin ítems equipados y 163 a 179 ms con 30; el costo crece unos 4 a 5 ms por ítem y unos 7 ms por el hold de vida, y las consultas del camino (lock de cuenta, registro de cierres, hold, ítems equipados y reservados) toman menos de 1 ms con 300 cuentas de relleno y unos 9000 ítems. No hace falta un índice nuevo: con muchas filas en un estado, MySQL usa el índice de la cuenta. Un reintento cuesta lo mismo que una reserva sin ítems. Con 32 pedidos a la vez sobre una cuenta, el total crece casi lineal (700 ms), sin 500 ni 503; con 32 cuentas distintas son 258 ms. Quedó sin medir el caso de 32 pedidos concurrentes con ítems equipados y el paso por Tomcat. Si algún día el costo por ítem molesta, hay que mirar la escritura por ítem (lock, update, auditoría y outbox), que es una deducción y no se midió.

#### **Riesgos abiertos y propuestas para resolverlos (2026-10-04)**

Sacar el TTL y permitir un inicio sin vida en juego (`lifeAtStake = false`) dejó los riesgos de abajo. Están ordenados por gravedad, primero el dinero. De cada uno se indica qué pasa hoy en el código de `develop` (la #107 se mergeó el 2026-10-06), la propuesta para resolverlo y su estado. **Ninguna propuesta está implementada**, salvo que se diga lo contrario.

| # | Riesgo | Gravedad | Propuesta en una línea | Depende de |
|---|---|---|---|---|
| R1 | Doble crédito de monedas por intento (sin hold) | **Resuelto (2026-10-06)** | Guarda en `CoinsCreditService` + motivo `ATTEMPT_ALREADY_SETTLED` + índice único | Motor y Notifications (resuelto: Motor lo cubre, [tpi-engine-challenge#123](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/123); Notifications ya lo lista, tpi-notifications#126) |
| R2 | Liquidación de un intento sin hold | **Resuelto (2026-10-04), con el costo de R10** | Saltear la vida si no hay hold | — |
| R3 | Un hold que Motor nunca cierra queda `PENDING` | Media | Job que consulta a Motor y libera solo si confirma el cierre (implementado, apagado por flag) | Motor |
| R4 | Un rechazo de liquidación deja todo reservado hasta que Motor repare | **Implementado de nuestro lado (2026-10-07); contrato confirmado por Motor, que lo consume (PR #129, mergeada el 2026-10-09)** | `LIQUIDATION_APPLIED`: confirmación positiva de cada cierre | Motor (#129), Notifications ([tpi-notifications#126](https://github.com/2026-P4-BE/tpi-notifications/issues/126)) |
| R8 | Puente de TTL en el código | **Resuelto (2026-10-04)** por el PR de life holds de la #97 | Borrar el puente junto con el TTL | — |
| R10 | La liquidación no valida que el intento sea del estudiante del evento | **Decidido (2026-10-17): lo valida Motor** | Contrato con Motor; opcional, token firmado sin estado | Motor |
| R5 | Reintento de la reserva sin hold sobre un intento ya resuelto | Baja | Resuelto (2026-10-15, PR 2 de 3): la reserva consulta `challenge_settlements` y rechaza el intento con un cierre; límite: sin backfill | Accounting |
| R6 | Mismo `challengeId` con `lifeAtStake` distinto | Baja | Documentarlo | — |
| R7 | `subtractLive` de Motor frente a `lifeAtStake` | **Resuelto (2026-10-09)**: Motor ya manda `subtractLive` solo con vida en juego | Ninguna: queda como control de auditoría | — |
| R9 | Contrato con Motor confirmado en código, sin acuerdo escrito | Baja | Confirmar y sumar a `contratos-kafka` | Motor, Notifications |

**R1. Doble crédito de monedas por intento (sin hold).**
- *Antes (hasta la #137):* `applyChallengeCredit` solo validaba que el monto fuera positivo y acreditaba; no consultaba si ya existe un `CHALLENGE_CREDIT` con ese `challengeId`. La idempotencia es por `eventId` (`registerIfAbsent`), y `coins_ledgers.source_reference_id` tiene solo un índice común, sin `UNIQUE`. Con hold, un segundo `CHALLENGE_COMPLETED` con otro `eventId` lo frena `LIFE_HOLD_INVALID_STATE` (el hold ya está resuelto) y la transacción se revierte. **Sin hold nada lo frena y acredita dos veces**, incluido el reenvío con `eventId` nuevo con el que Motor repararía un rechazo.
- *Propuesta:* `CoinsCreditService` (no el orquestador, y sin ir directo al repositorio) consulta, ya bajo el lock de cuenta, si existe un `CHALLENGE_CREDIT` con ese `challengeId` para la cuenta; si existe, lanza una excepción nueva, y `LiquidationRejectionReasons.forLiquidation` (que usa `ChallengeLiquidationFlow`) la traduce a un motivo nuevo de `LIQUIDATION_REJECTED` (candidato `ATTEMPT_ALREADY_SETTLED`). Se rechaza, no se ignora en silencio, para que Motor se entere. Como segunda defensa, un `UNIQUE` acotado a `CHALLENGE_CREDIT`: la columna también guarda `orderId` en otros movimientos, así que hace falta una restricción compuesta con `movement_type` (migración nueva; la tabla es inmutable).
- *Estado:* **resuelto (2026-10-06)**, rama `fix/challenge-credit-once-per-attempt`. Implementado como se propuso: `CoinsCreditServiceImpl.applyChallengeCredit` consulta `existsChallengeCredit` con la cuenta ya bloqueada y lanza `ChallengeCreditAlreadyAppliedException`, que el orquestador traduce a `ATTEMPT_ALREADY_SETTLED`; la segunda defensa es el índice `uq_coins_ledgers_challenge_credit`. Tests: guarda con mocks, consulta en H2, índice y guarda en MySQL, y dos E2E (con hold y sin hold, `ChallengeSettlementRejectionsMySqlIntegrationTest`). Motor cubre el motivo también para desaprobados y lo guarda como rechazo con ese `reason` ([tpi-engine-challenge#123](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/123), 2026-10-09); con Notifications sigue sin acordar ([tpi-notifications#126](https://github.com/2026-P4-BE/tpi-notifications/issues/126)). Los duplicados de un desaprobado quedan fuera de esta guarda de monedas, porque no acreditan: los rechaza `requireNotAlreadySettled`.

**R2. Liquidación de un intento sin hold.**
- *Antes:* `handleChallengeApproved` y `handleChallengeDisapproved` llamaban siempre a `resolveLifeHold`, que lanzaba `LifeHoldNotFoundException`: un `CHALLENGE_COMPLETED` de un intento iniciado con `lifeAtStake = false` se rechazaba siempre con `LIFE_HOLD_NOT_FOUND`.
- *Resolución (implementada):* se busca el hold con `findLifeHold`; sin hold se saltea la vida y se sigue con monedas e ítems (un desaprobado no descuenta vida), y `substractLife` se descarta: solo vale cuando la vida fue reservada. Con un hold existente, en cualquier estado, se resuelve como siempre. Se registra un `INFO`, no un `WARN`, porque es un caso normal. Los ítems se consumen según lo que Motor lista en `activeItem`, salvo el escudo: sin hold no hay vida en juego y no se gasta (4.b.b.c.a y 4.b.b.c.b). Accounting no calcula valores: `lifeAtStake` lo decide Motor. **Costo asumido:** se pierde la señal de error de `LIFE_HOLD_NOT_FOUND`: un `CHALLENGE_COMPLETED` de un intento que Motor nunca reservó, o con un `userId` equivocado, se liquida como uno sin vida en juego. Posibles mitigaciones futuras, a confirmar con Motor: (a) que alinee `subtractLive` con `lifeAtStake` (**Motor ya lo hizo**, ver R7), para poder tratar un desaprobado con `subtractLive = true` y sin hold como un error real, cosa que Accounting todavía no hace; (b) usar `result.lastAttempt`, que Motor ya manda en `CHALLENGE_COMPLETED` y que vale `true` cuando se agotaron los intentos (`attemptNumber >= maxAttempts`), o sea, la condición de vida en juego de la #101: un desaprobado con `lastAttempt = true` y sin hold sería un error real. Esta segunda no exige cambios de Motor, solo que confirme que `lifeAtStake` coincide con `lastAttempt`. Ninguna valida de quién es el intento (ver R10).
- *Estado:* implementado en la #107 (mergeada el 2026-10-06), con tests. `LIFE_HOLD_NOT_FOUND` ya no sale de la liquidación. El salteo quitaba la protección que frenaba el segundo crédito; R1 la repone con la guarda de monedas.

**R3. Un hold que Motor nunca cierra queda `PENDING`.**
- *Hoy:* sin TTL, la vida (`reservedLives`) y los ítems `RESERVED` quedan retenidos hasta que llegue `CHALLENGE_COMPLETED` o `CHALLENGE_ABORTED`, o la baja de la cuenta. Accounting no tiene ningún camino propio que lo cierre (invariante 11).
- *Qué quedó trabado:* Motor ya cierra solo la mayoría de los intentos colgados (su barrido publica `CHALLENGE_ABORTED` con `EXPIRED`, `ABANDONED` o `CANCELLED`). Quedan dos casos: (a) un `CHALLENGE_COMPLETED` que Accounting rechazó (`LIQUIDATION_REJECTED`): el rechazo revierte todo y para Motor el intento ya está cerrado; (b) un evento de cierre que se perdió.
- *Decisión (Flor):* un job que **no es un TTL**. No libera por tiempo: libera solo cuando Motor confirma que el intento terminó. El tiempo solo decide cuándo preguntar.
- *Estado:* **implementado y prendido en prod** (`app.challenges.stale-reservations.enabled=true` en `application-prod.properties`; apagado en el perfil base y en dev). Depende de dos cosas de afuera: el scope `engine-challenge.attempt.status.read` en los `needs` de `accounting-service` de `tpi-system-compose` (y en los `offers` de Motor), que ya está en el registro, y Motor desplegado con el endpoint de [tpi-engine-challenge#433](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/433) (pedido en #432), mergeado a su `develop` el 2026-10-30. La ruta, los nombres JSON y el scope coinciden con su código. Si falta una de las dos, el job no libera nada y deja un log. Motor exige un UUID válido por id: uno inválido rechaza todo el lote (400).
- *Cómo funciona* (`StaleReservationReleaseJob`, una vez al día a las 06:00 UTC, `cron` configurable):
  1. Junta los intentos con una reserva de más de 24 h (`min-age`): holds de vida `PENDING` por `created_datetime`, e ítems `RESERVED` sin hold `PENDING` por la fecha de su transición `RESERVED` (la de `inventory_items.last_updated_datetime` no sirve: cualquier update la mueve). La lista sale en un orden fijo y repartida por turnos entre organizaciones, así que los intentos que Motor responde como abiertos ocuparían siempre los mismos lugares y taparían a los trabados que vienen detrás: por eso el job lee la lista por páginas de `max-per-run` (500) y la siguiente salta lo que sigue en la lista (lo que se liberó salió de ella y se descuenta del salto), hasta `max-pages-per-run` (5) páginas por corrida. Una organización sin respuesta o con un error propio no se vuelve a preguntar en las páginas siguientes. Es de mejor esfuerzo: si un intento sale de la lista entre dos páginas, el salto puede dejar uno sin mirar, y espera a la corrida siguiente.
  2. Le pregunta a Motor, **fuera de toda transacción**, por lote de hasta 100 ids: `POST /api/engine-challenge/attempts/status`. El id es nuestro `challengeId`, que es el `id_attempt` de Motor. Hace **una llamada a Motor por organización** (la de `student_accounts.organization_id` de cada cuenta), en un orden estable, cada una con el `OrganizationContext` de esa organización abierto, porque el token de servicio es por organización y sin contexto la llamada falla cerrada.
  3. Regla (`StaleReservationRule`): se libera si Motor **no conoce** el intento (`found = false`), o si lo cerró (`closed = true`), su evento de cierre se publicó o ya no hay registro (`closure_event_published` en `true` o `null`) y el cierre fue hace más de 48 h (`closed-margin`, #589; con `completed_at` nulo cuenta como fuera del margen). En cualquier otro caso no se libera y se vuelve a preguntar en la corrida siguiente.
  4. Cada intento a liberar va en una transacción corta en `READ_COMMITTED`, con el lock de la cuenta primero, y vuelve a comprobar bajo el lock que el hold siga `PENDING` (o que haya ítems `RESERVED`). Libera lo mismo que una anulación: con hold, el hold (motivo nuevo `STALE_RESERVATION`, evento `LIFE_HOLD_RELEASED`) y sus ítems; sin hold, solo los ítems `RESERVED`. Una cuenta inactiva se saltea (la baja ya liberó todo).
  5. Si Motor no responde para una organización (o 401/403/5xx/timeout), esa organización no libera nada, deja un WARN y cuenta `result=engine_unanswered`; las demás organizaciones siguen. Si falla algo propio de Accounting en una organización (un valor que no es UUID, un bug), pasa lo mismo pero con un ERROR con la excepción y `result=organization_failed`, un conteo por organización. Las candidatas sin organización se apartan antes de agrupar. Solo la consulta de candidatos corta toda la corrida. Una respuesta inválida (un id que no pedimos o menos filas que ids) descarta ese lote.
- *Límite conocido:* el job **no escribe** `challenge_settlements` ni `processed_events` y no publica `LIQUIDATION_APPLIED`: no es un cierre de Motor. Un `CHALLENGE_COMPLETED` que llegue después se liquida como cierre tardío (#588, ver abajo); sin hold, se liquida como siempre (monedas sí, ítems no: ya no están `RESERVED`). La antigüedad se compara en UTC contra `created_datetime` de dos tablas (una la escribe la aplicación y la otra la base): una diferencia de zona horaria de la base se absorbe con las 24 h. Un intento abierto en Motor hace más de 24 h (`STARTED`, `PENDING_MANUAL`) se pregunta en cada corrida y puede ocupar lugar en el lote; si se llena `max-per-run` queda un WARN.
- *Combinación con el DLT (#589):* un `CHALLENGE_COMPLETED` que agotó los reintentos por una falla técnica queda en `challenges.events.DLT` con el hold `PENDING`. Hasta #588, si se reprocesaba después de que el job liberó ese hold, se rechazaba con `LIFE_HOLD_INVALID_STATE` y no había camino automático. `closed-margin` pasó de 1 h a 48 h para darle tiempo a quien reprocesa (la alerta `AccountingDeadLetter` y el runbook del DLT dicen el plazo), y sigue así. A cambio, un cierre perdido de verdad devuelve la vida entre 48 y 72 h después del cierre, porque el job corre una vez por día. Una caída de Cursos de más de 60 s alarga el mismo plazo para los mensajes que piden PAR-12.
- *Cierre tardío (decisión 2026-11-23, #588):* un `CHALLENGE_COMPLETED` cuyo hold está `RELEASED` con `STALE_RESERVATION` se liquida igual, sin reabrir el hold (`ChallengeAttemptSettler`, `LifeHoldTransactionService.chargeLifeAfterStaleRelease`, `InventoryLateClosureService`):
  - *Aprobado:* acredita las monedas como siempre. El hold no cambia.
  - *Desaprobado `NORMAL`:* sin escudo que salve la vida, toma una vida libre con `CHALLENGE_DEDUCT` de -1. Si no queda ninguna libre (0 vidas, o todas reservadas por otros intentos), el asiento es `CHALLENGE_DEDUCT` de 0 y `totalLivesLost` suma 1 igual, como la rectificación con 0 vidas: nunca deja `currentLives` negativo ni por debajo de `reservedLives`. Por eso `chk_lives_ledgers_quantity_sign` admite `CHALLENGE_DEDUCT` de -1 o 0 (`V20261123151129`). `life_reason` es `LIFE_DEDUCTED`, con `life_delta` -1 o 0.
  - *LLM:* nunca pierde vida, como con hold.
  - *Ítems:* los que el intento liberó y todavía no resolvió (fila `RELEASED` sin `RESOLVED` en `inventory_item_transitions`). Cada uno deja una fila `RESOLVED` como en un cierre normal, desde el estado en que está (el CHECK de transiciones lo admite desde la misma migración), así la reversión y la rectificación leen el intento igual. Uno que ahora está `RESERVED` por otro intento solo deja fila si el cierre le gasta una carga: el CHECK sigue rechazando un `RESOLVED` de `RESERVED` a `RESERVED` sin carga gastada, que en un cierre normal sería un error. Los listados por Motor gastan una carga con la regla de la rectificación (`AVAILABLE`, `EQUIPPED` o `RESERVED` por otro intento, con cargas; la última lo consume y publica `ITEM_CONSUMED`), con las mismas reglas de un cierre normal: un escudo no se gasta en un aprobado, un `CONSUME_ON_PASS_ONLY` no se gasta en un desaprobado y un boost por tiempo nunca gasta cargas. Un escudo listado y reservado antes por el intento salva la vida si gasta una carga (`SHIELD_APPLIED`). Uno listado que ya no se puede gastar (sin cargas, `CONSUMED` o `REVOKED`) no cambia y deja `LATE_CLOSURE_ITEM_NOT_SPENT`.
  - *Auditoría:* todo cierre tardío deja `LATE_CLOSURE_AFTER_STALE_RELEASE`. Responde `LIQUIDATION_APPLIED` como cualquier cierre; Motor lo acepta después de un `TECHNICAL_FAILURE` (lo guarda aparte del rechazo, ver su `ACCOUNTING-REJECTION-PERSISTENCE.md`).
  - Un hold en cualquier otro estado que no sea `PENDING` sigue siendo `LIFE_HOLD_INVALID_STATE`.
  - *Un intento abierto puede quedarse sin escudo:* si el escudo ya lo reservó otro intento, el cierre tardío gasta su carga igual (la regla de la rectificación). Con la última carga el escudo pasa a `CONSUMED` y sale de esa reserva, así que cuando ese otro intento cierre desaprobado el escudo ya no cuenta y la vida se pierde, aunque Motor lo liste. Lo fija `aShieldReservedByAnotherAttemptIsSpentToo`.
  - *`subtract_live` se controla contra lo que Motor listó:* `CHALLENGE_FLAG_MISMATCH` marca un error de Motor, y Motor no puede saber que la carga se gastó mientras tanto. Si lista un escudo que ya no se puede gastar y manda `subtract_live = false`, no deja `CHALLENGE_FLAG_MISMATCH`; la vida se pierde igual y queda `LATE_CLOSURE_ITEM_NOT_SPENT`.
  - *Límite conocido, sin hold:* un intento que arrancó con `life_at_stake = false` no tiene hold, así que su cierre después de que el job liberó los ítems toma el camino normal: acredita las monedas, pero un ítem listado no gasta carga y no deja fila `RESOLVED`. Es el comportamiento de antes de #588.
- *Convención de hora (B28):* `life_holds.created_datetime` lo escribe Hibernate desde un `LocalDateTime` en UTC y su corte se enlaza igual, así que se mueve junto con la zona de la JVM. `inventory_item_transitions.created_datetime` lo escribe `NOW(6)` en una sesión UTC, y su corte va como texto UTC literal. Así un hold y unos ítems de la misma antigüedad se marcan viejos a la vez con cualquier zona de la JVM. No se cambia `hibernate.jdbc.time_zone`: afectaría el mapeo de todas las fechas y requiere acuerdo del equipo.

**R4. Un rechazo de liquidación deja todo reservado hasta que Motor repare.**
- *Hoy:* `LIQUIDATION_REJECTED` deja el hold `PENDING` y la vida y los ítems reservados. La salida es un `CHALLENGE_COMPLETED` nuevo del mismo intento con `eventId` nuevo. Motor no tiene un procedimiento controlado de reenvío (su contrato tiene un único evento de cierre por intento) y necesita una confirmación positiva de que el evento nuevo se liquidó, porque que no haya otro rechazo no le alcanza: esa confirmación es `LIQUIDATION_APPLIED`, que Motor consume (tpi-engine-challenge#123, PR #129).
- *Propuesta:* dar esa confirmación. Primero investigar si algún evento de éxito que ya sale (monedas, vida, `ITEM_CONSUMED`) se puede correlacionar con el `eventId` original; si no alcanza, un evento de liquidación exitosa nuevo con `correlationId`, que se escribe junto con un registro permanente del intento resuelto (el mismo que cierra R5). Cambia `contratos-kafka`: issue aparte.
- *Estado:* **implementado de nuestro lado (2026-10-07); contrato confirmado por Motor ([tpi-engine-challenge#123](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/123), 2026-10-09).** `LIQUIDATION_APPLIED` (ver 4.b.b.c, "EVENTO LIQUIDATION_APPLIED") sale con el `eventId` original en `correlationId` cada vez que un cierre de Motor se procesa sin rechazo, así que el evento nuevo de un reintento se confirma con él. Motor lo consume (PR tpi-engine-challenge#129, mergeada el 2026-10-09): lo guarda en `attempt_liquidation_confirmation` y lo expone como `accounting_settlement` en su historial (sin confirmación = pendiente). R4 queda **parcialmente mitigado**: la confirmación le permite a Motor saber qué cierre no se aplicó, pero la reparación sigue pendiente de su lado — cualquier rechazo (de un aprobado o de un desaprobado) deja el hold `PENDING` y la vida y los ítems reservados; Motor hoy no reenvía el cierre y no tiene flujo de reparación (su `develop` `c7b46ab`), así que sigue así hasta que llegue otro cierre o la baja de la cuenta. Con Notifications ya no queda nada pendiente: `contratos-kafka` lista los dos eventos y remite a este AsyncAPI para los motivos ([tpi-notifications#126](https://github.com/2026-P4-BE/tpi-notifications/issues/126), cerrada el 2026-10-09).

**R8. Puente de TTL en el código.**
- *Hoy:* resuelto. El PR de life holds de la [#97](https://github.com/2026-P4-BE/tpi-accounting/issues/97) sacó `expires_at`, el job, `LIFE_HOLD_EXPIRED`, `TTL_EXPIRED` y el parámetro `ttlSeconds`, y con ellos el puente `BRIDGE_HOLD_TTL_SECONDS`.
- *Cómo se resolvió:* el PR de life holds ([issue #97](https://github.com/2026-P4-BE/tpi-accounting/issues/97), PR #110) eliminó `expires_at`, el job, `LIFE_HOLD_EXPIRED`, `TTL_EXPIRED` y el parámetro `ttlSeconds`, y se mergeó después de la #107 para borrar el puente. Los tests de vencimiento de Challenges (el helper `expire`, el escenario 44, los de un resultado o una anulación pasada la fecha y el de la vida que vuelve a estar disponible tras vencer) ya se habían retirado en la rama de `lifeAtStake`, así que el PR de life holds no tocó la lógica de `challenges/` y solo borró sus propios tests de vencimiento.
- *Estado:* cerrado. El orden acordado era mergear primero el PR de `lifeAtStake` (#107) y después el de life holds (#110), que borra el puente: la #107 se mergeó el 2026-10-06 y la #110 el 2026-10-07.

**R10. La liquidación no valida que el intento sea del estudiante que figura en el evento.**
- *Decisión (2026-10-17, Flor):* Accounting no lo valida; lo valida Motor y Accounting confía en ellos. No se agrega validación ni tabla de intentos. No se exige una reserva previa para liquidar: la recuperación `LIVES` nunca reserva y sí liquida (por eso el "Costo asumido" de R2 no cambia). Las propuestas de abajo y los tests retirados quedan como historial.
- *Hoy:* el `attemptId` es único por intento de un estudiante y lo asigna Motor, que también manda el `userId`. Verificado en el `develop` de Motor (`9d771a3`, 2026-10-04): el evento arma `userId` e `attemptId` desde la misma fila del intento (`attempt.getStudentId()` y `attempt.getId()`), así que un desajuste solo vendría de un bug de Motor. Accounting nunca verificó esa relación: los holds se acotan por cuenta e intento, no por intento a secas, así que nada impide el mismo `challengeId` en dos cuentas. Con hold, el `LIFE_HOLD_NOT_FOUND` atajaba por casualidad un `userId` equivocado, porque el hold del intento estaba en otra cuenta. Desde que se liquida sin hold (R2) ese rechazo no existe: un `CHALLENGE_COMPLETED` con el intento de un alumno y el `userId` de otro acredita las monedas al segundo, y el hold del primero queda `PENDING`. Solo ocurre ante un error de Motor.
- *Criterio de diseño:* **no se proyectan los intentos de Motor en Accounting** (ni una tabla de intentos ni un registro de inicios). Motor es el dueño de ese dato, y copiarlo duplicaría una fuente de verdad.
- *Propuestas, de menor a mayor costo:*
  1. **Contrato con Motor (recomendada como base):** Motor garantiza que `userId` es el dueño de `attemptId` y que ese id es único por intento. Se deja escrito en el contrato del evento y en `contratos-kafka`. Sin código; la garantía es de Motor.
  2. **Token firmado, sin estado:** el inicio devuelve un token opaco firmado (HMAC de `studentId:courseId:attemptId`, con un secreto de Vault) que Motor reenvía en el cierre, y Accounting solo verifica la firma. Valida de verdad sin guardar nada. Costo: Motor tiene que conservarlo y reenviarlo (campo nuevo en la respuesta de la reserva y en el evento) y hay que gestionar el secreto. No frena el doble crédito: eso es R1.
  3. **Consulta síncrona a Motor por el Gateway** ("¿este intento es de este alumno?"): usa el camino sincrónico permitido y valida contra el dueño del dato. Costo: una dependencia síncrona en cada liquidación, con latencia y fallos dentro de la transacción de la cuenta (no conviene llamar por HTTP con el lock tomado), y Motor tendría que exponer el endpoint. Poco recomendada.
  4. **Chequeo parcial con lo que ya existe:** rechazar si ese `challengeId` figura con otra cuenta (holds, por `idx_life_holds_challenge`, o ítems reservados). Barato y sin tablas, pero solo ve intentos que dejaron rastro.
- *Tests retirados (2026-10-04):* se sacaron los escenarios 42 (el mismo `challengeId` en dos cuentas, sin interferirse) y 43 (el intento de un alumno liquidado con el `userId` de otro). Modelan casos que el dominio no permite, porque el `attemptId` es único por intento de un estudiante, y no hacen falta hasta decidir este riesgo. Como R10 quedó decidido sin validar en Accounting (2026-10-17), no se reponen.
- *Estado:* sin decidir; sin implementar. Pendiente de conversar con Motor.

**R5. Reintento sin hold sobre un intento ya resuelto.**
- *Antes:* sin hold no quedaba una marca permanente de que un `challengeId` existió (en ese momento `life_holds` tenía `UNIQUE(account_id, challenge_id)`). Sin hold, el pedido repetido se reconocía solo mientras los ítems seguían `RESERVED`. Al resolverse el intento, los ítems volvían a `AVAILABLE` (o pasaban a `CONSUMED`) y se borraba su `reserved_challenge_id`: si Motor volvía a iniciar un intento ya cerrado **y** el alumno re-equipaba esos ítems en el medio, se reservarían de nuevo para un intento muerto, sin poder rechazarlo con `CHALLENGE_ALREADY_RESOLVED`. Con hold no ocurría.
- *Propuesta (aplicada):* que la reserva consulte `challenge_settlements` (4.b.b.e), el registro de cierres que Accounting procesó, y rechace un intento que ya tiene un cierre, tenga o no hold (PR 2 de 3). Reemplaza a la propuesta anterior, una tabla de transiciones de ítems en inventario, que dejaba afuera los intentos sin ítems.
- *Estado:* **resuelto (PR 2 de 3, 2026-10-15).** Los cierres repetidos ya lo estaban (PR 1 de 3, 2026-10-14: ver "Duplicados" en 4.b.b.c.b). La reserva llama a `requireNotClosed` con la cuenta ya bloqueada y antes de mirar el hold: un intento con un cierre responde 409 `CHALLENGE_ALREADY_RESOLVED` (sin motivo nuevo), no crea hold, no reserva ítems y no cuenta `created` ni `retried`. Solo lee la tabla. **Límite conocido:** no hay backfill, así que un intento cerrado antes de la tabla no tiene fila; con hold lo rechaza igual el estado del hold, sin hold se vuelve a aceptar.

**R6. Mismo `challengeId` con `lifeAtStake` distinto entre reintentos.**
- *Hoy:* no se compara. Con hold ya creado, se devuelve el original. Si primero fue `false` y después `true`, el segundo pedido crea el hold sobre los ítems ya reservados.
- *Propuesta:* dejarlo documentado: Motor decide `lifeAtStake` una vez por intento. Rechazarlo exigiría un motivo nuevo más (candidato `LIFE_AT_STAKE_MISMATCH`, 409) sin confirmar con Motor.
- *Estado:* sin definir.

**R7. `subtractLive` de Motor frente a `lifeAtStake`.**
- *Hoy:* Motor calcula `subtractLive` como `costsLife(...) && attempt.getLifeHoldId() != null` (`AttemptClosureEventAssembler.completed`, `develop` de Motor, verificado el 2026-10-09). Es `true` solo en un desaprobado `NORMAL` con hold y sin un efecto `ABSORB_FAILURE`; es `false` en un aprobado, en un `LLM`, en una recuperación (`LIVES`), cuando un escudo absorbe la falla ([#134](https://github.com/2026-P4-BE/tpi-accounting/issues/134)) y siempre que no hay hold, o sea sin vida en juego. Accounting **no lo usa para decidir**: la vida se descuenta solo si hubo hold, o sea, según el `lifeAtStake` del inicio, y el escudo se detecta por el ítem. La bandera solo se controla: con hold, un desaprobado con escudo y `subtractLive = true`, o sin escudo y `subtractLive = false`, deja una línea de auditoría `CHALLENGE_FLAG_MISMATCH` (nunca rechaza ni cambia el resultado). Lo mismo con `addLive` y con `subtractLive = true` en un aprobado (ver 4.b.b.c.b).
- *Propuesta (cumplida):* dejar explícito con Motor que `subtractLive` no decide. Las dos issues ([`tpi-engine-challenge#74`](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/74) y la [#101](https://github.com/2026-P4-BE/tpi-accounting/issues/101)) están cerradas.
- *Estado:* **resuelto.** Motor alineó `subtractLive` con el hold, así que sin hold nunca llega `true`. Regla de Accounting, que no cambia: descarta `subtractLive` sin hold y lo controla con `CHALLENGE_FLAG_MISMATCH` solo con hold. Con lo que hoy manda Motor, descartarlo sin hold no pierde nada.

**R9. Contrato con Motor: confirmado en su código, sin acuerdo escrito.**
- *Hoy:* los motivos `CHALLENGE_ALREADY_RESOLVED`, `RESERVATION_IN_PROGRESS` e `INVALID_REQUEST` (ahora también por `lifeAtStake` ausente) los usa Motor según su código y su doc de integración (confirmado por lectura del repo de Motor, `develop` `895ae75`, 2026-10-15; ver arriba), sin un acuerdo escrito. El candidato de R6 (`LIFE_AT_STAKE_MISMATCH`) sigue sin acordar: Motor pasa como rechazo cualquier `reason` con 409 o 404, pero ese texto no se conversó. `ATTEMPT_ALREADY_SETTLED` (R1) ya no: Motor lo cubre, también para desaprobados ([tpi-engine-challenge#123](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/123), 2026-10-09), y lo guarda como rechazo con ese `reason`. `closureReason = EXPIRED` **sigue existiendo en Motor** (verificado en su `develop`, `9d771a3`, 2026-10-04): significa que el intento superó el plazo de corrección, no el vencimiento de un hold; Accounting no lo lee, así que no hay impacto.
- *Propuesta:* confirmarlos con Motor en las issues [`tpi-engine-challenge#74`](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/74) y [#101](https://github.com/2026-P4-BE/tpi-accounting/issues/101), y sumarlos a `contratos-kafka` (Notifications) cuando se acuerden.
- *Estado:* pendiente de respuesta.

**Orden sugerido para resolverlos:** R8, R2, R1 y R5 (hechos) → R4 → R3 → R6 y R9 junto con las respuestas de Motor (R10 quedó decidido el 2026-10-17: lo valida Motor).


### **<mark>4.b.b.c Liquidación de DESAFÍO para VIDAS e ÍTEMS</mark>** 

Cuando el intento se liquida, Motor le informa a Accounting el estado final, para ese desafío, de los ítems RESERVED . 

**Actualización de contrato (2026-09-23):** ya no son dos eventos (`CHALLENGE_APPROVED`/`CHALLENGE_DISAPPROVED`) — Motor (hoy `tema-03-challenges-service`, mismo interlocutor) unificó todo en un solo evento, `CHALLENGE_COMPLETED`, y agregó un tercer camino (recuperación de vida) que antes tenía su propio evento (ver 4.a.b.a).

**Contrato definitivo, confirmado con Motor G09 (2026-09-27) — reemplaza todas las actualizaciones anteriores de esta sección:** `CHALLENGE_COMPLETED` y `CHALLENGE_ABORTED` comparten **exactamente la misma estructura** de payload (ver 4.b.b.d para `CHALLENGE_ABORTED`, que ya no revierte nada — solo libera holds e ítems). El sobre es el de `contratos-kafka` v3 (hoy v8) (`event_id`, `event_type`, `event_version`, `timestamp`, `producer`, `payload`) y lo valida el despacho común. Verificado contra su `develop` (`380e0cc`, 2026-10-14): Motor publica `event_id`/`event_type` y el payload en snake_case v8; el producer es `tema-03-challenges-service` (`Event.DEFAULT_PRODUCER`). Accounting lee el payload solo en snake_case (decisión 2026-10-11, issue #219; reemplaza a la del 2026-10-08, issue #116): uno en camelCase va al DLT como mal formado. El resultado va en `payload.result.status` (`APPROVED` | `DISAPPROVE`, `null` en `CHALLENGE_ABORTED`), y el tipo de desafío en `payload.challenge_type` (`NORMAL` | `LLM` | `LIVES`) — **distinto** de `payload.content_type` (`THEORETICAL` | `PRACTICAL`, decorativo, no rutea nada; no confundirlos).

#### **EVENTO DE ENTRADA — CHALLENGE_COMPLETED** 

Tópico: `challenges.events` (confirmado; `challenges.results` no existe en el broker de la plataforma). Lo consume `ChallengeEventsInboundHandler` a través del despacho común (`InboundEventDispatcher`), no un `@KafkaListener` propio. Práctica y Teoría también publican en este tópico, con otros `eventType` (`CHALLENGE_CORRECTED`): el despacho los ignora y confirma por tipo, sin mirar el `producer` y sin mandarlos al DLT. Al DLT va solo un cierre con la identidad rota: `userId`, `courseId` o `attemptId` ausente, que no es texto, vacío o de más de 36 caracteres, o un payload que no es un objeto (ver "Lectura del payload" abajo). Un campo de Motor faltante o mal formado en un `CHALLENGE_COMPLETED` no va al DLT: se rechaza con `INVALID_PAYLOAD`.

Un comando de entrada propio cuyo handler está apagado por flag (`app.coins.purchase-refund.enabled`, `app.coins.reversal-handler.enabled`, `app.challenges.rectification.enabled`, etc.) **no se ignora** (MSG-06, #508): el despacho (`InboundEventDispatcher`) consulta el catálogo `OwnedInboundTypes` (solo comandos que otros equipos nos mandan; las respuestas propias que vuelven por `accounting.events` se siguen ignorando), deja un WARN, cuenta `accounting.messaging.inbound.disabled` y lanza `HandlerDisabledException` (`rejected`, código `HANDLER_DISABLED`): el mensaje va al DLT sin reintentos y se reprocesa a mano (prender el flag, reiniciar y reprocesar el DLT; `docs/runbooks/dlt-y-reprocesamiento.md`). El tipo se mira antes de validar el sobre: uno mal formado con el flag apagado también va como `HANDLER_DISABLED`. Cambia lo que ve el otro equipo (un comando que antes se ignoraba ahora llega al DLT), aunque no hay respuesta ni motivo nuevo en el AsyncAPI. Los reintentos de un consumidor esperan 2 s fijos, salvo una dependencia que no responde (Cursos sin PAR-12 o `GatewayCallException` `UNAVAILABLE`): `ConsumerRetryPolicy` espera 2, 4, 8, 16 y 30 s hasta 60 s de espera, más lo que dure cada intento (`accounting.messaging.dependency-retry-*`, X-01 de #508) antes del DLT.

El `producer` del ejemplo es ilustrativo: el nombre v3 de Motor (`tema-XX-...`) está por confirmar.

```json
{
  "event_id": "7a3e813f-b88c-4cf2-9e8a-0d8591ef528c",
  "event_type": "CHALLENGE_COMPLETED",
  "event_version": 1,
  "timestamp": "2026-09-27T15:30:00Z",
  "producer": "tema-03-challenges-service",
  "payload": {
    "resources": {
      "coins": 100.00,
      "xp": 250,
      "add_live": false,
      "subtract_live": false,
      "active_item": ["b1c2d3e4-0000-4000-8000-000000000001"]
    },
    "id_user": "stu-8821",
    "id_course": "crs-14",
    "id_node": "5d2a7c10-3e4f-4a5b-9c6d-7e8f90a1b2c3",
    "id_attempt": "e1582fc8-12c8-4770-bc56-02f4a13d7821",
    "challenge_id": "chl-450",
    "challenge_version": 3,
    "challenge_type": "NORMAL",
    "content_type": "PRACTICAL",
    "difficulty": "MEDIUM",
    "mandatory": true,
    "performed_by_user_id": "stu-8821",
    "performed_by_role": "STUDENT",
    "result": {
      "status": "APPROVED",
      "score": 87,
      "completed_at": "2026-09-27T15:29:58Z",
      "late": false,
      "attempt_number": 2,
      "resolution_time": 34.2,
      "started_at": "2026-09-27T14:55:10Z",
      "submitted_at": "2026-09-27T15:29:58Z",
      "approval_threshold": 60,
      "max_attempts": 3,
      "last_attempt": false,
      "closure_reason": null,
      "closure_detail": null
    }
  }
}
```

**`challengeId` = `attemptId` (decisión 2026-09-28):** el hold y los ítems se crean en la reserva con el attempt id de Motor como `challengeId` (ver 4.b.b.b). Para que la liquidación y la anulación encuentren ese mismo hold, `ChallengeEventsInboundHandler` lee **`attemptId`** de `CHALLENGE_COMPLETED`/`CHALLENGE_ABORTED` y lo usa como `challengeId` en todo el flujo. `challenge_id` (id fijo del desafío entre intentos) no lo usa Accounting. No se renombra nada, ni en código ni en la base.

Campos que no le corresponden a Accounting y no se persisten: `xp` (no maneja XP), `nodeId` (es de Roadmap), `challenge_id` (id fijo del desafío; Accounting correlaciona por `attemptId`, ver arriba), `challengeVersion`, `content_type`, `difficulty`, `mandatory`, `score`, `late`, `attemptNumber`, `resolutionTime`, `startedAt`, `submittedAt`, `approvalThreshold`, `maxAttempts`, `lastAttempt`, `closureReason`, `closureDetail` (estos dos últimos, además, solo aplican a `CHALLENGE_ABORTED`).

Los nombres de los campos son los de `contratos-kafka` v8 (`id_user`, `id_course`, `id_attempt`, `resources.subtract_live`); la identidad no es `user_id`, que sería la conversión mecánica de `userId`. Motor los publica así desde su PR tpi-engine-challenge#211 (mergeada el 2026-10-11): un cierre en camelCase llega sin identidad y va al DLT como mal formado. La decisión del 2026-10-08 (issue #116) de leer solo camelCase quedó sin efecto. **Lectura del payload (2026-10-09).** El handler lee el payload como árbol (`ChallengeClosurePayloadReader`) y valida a mano solo lo que usa Accounting; lo demás se ignora, tenga el tipo que tenga. Orden: **(1)** la identidad (`userId`, `courseId`, `attemptId`: texto no vacío de hasta 36 caracteres, porque las columnas son `CHAR(36)`); si falla, `MalformedInboundEventException` y DLT, porque no hay a quién responder. **(2)** los campos de Motor, todos juntos y sin repetir, en este orden fijo; si alguno falla, `LIQUIDATION_REJECTED` con `INVALID_PAYLOAD` e `invalidFields` (solo nombres, los de Motor en snake_case), sin pasar por el DLT. **(3)** recién ahí la cuenta, el hold y la liquidación. Los campos: `challenge_type` (texto exacto `NORMAL`, `LLM` o `LIVES`); `result.status` (`result` es un objeto y `status` es texto exacto `APPROVED` o `DISAPPROVE`); `resources` (obligatorio, como objeto, solo si `challengeType` es `NORMAL` o `LLM`: decisión 2026-10-03; con un `challengeType` inválido no se sabe si hace falta y no se exige); `resources.coins` (solo en un **aprobado** de `NORMAL` o `LLM`: si está presente debe ser un número JSON con a lo sumo 2 decimales una vez quitados los ceros finales y de hasta 9999999999.99 en valor absoluto, por el `DECIMAL(12,2)` de `total_balance`; ausente o `null` no es inválido acá y llega como `null`, y lo rechaza después `INVALID_COINS_AWARDED`; un monto negativo es válido acá y lo rechaza también `INVALID_COINS_AWARDED`; un `0` es válido y en un `NORMAL` aprobado se liquida sin acreditar; el exponente se revisa antes de operar, para que algo como `1E+1000000000` no cueste); `resources.active_item` (solo en `NORMAL` o `LLM`: un array de textos UUID; ausente o `null` vale `[]`). En un desaprobado `coins` no se usa para decidir: no se valida y no puede rechazar. **Límite conocido:** el mapper común lee los decimales como `double`, así que un monto con más de 15 a 17 dígitos significativos llega ya redondeado (`1.00000000000000001` es `1.0`) y se acepta; los montos válidos son exactos. `subtractLive` y `addLive` no forman parte de `invalidFields`: nunca rechazan (ver "Control de banderas y datos de Motor"). Si falta `resources` (ausente o `null`) no se puede liquidar monedas, vida ni ítems, y un `DISAPPROVE` se liquidaría mal en silencio: por eso se rechaza. Se detecta al leer el payload, antes de tocar la base, así que no hay nada que revertir: la idempotencia se registra en una transacción propia y no hay reintentos. Es terminal para ese `eventId`: Motor tiene que reenviar con uno nuevo. En `LIVES` no se usan `resources.coins` ni `activeItem` y `resources` puede faltar. Motor lee y guarda `reason` (hasta 64 caracteres) e `invalidFields` ([tpi-engine-challenge#123](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/123)). `coins` (antes `coinsAwarded`) viaja anidado bajo `resources`, tipado `DECIMAL`/`BigDecimal`, nunca `float`. `activeItem` (antes `consumedItems`/`consumedItemIds` en el código; mismo campo que usa `CHALLENGE_ABORTED`) viaja como **lista de `String`, no de `UUID`** — Accounting parsea a `UUID` recién al construir el comando interno — con la misma semántica: ítems reservados que no aparecen ahí se consideran no consumidos, nunca `null` (`[]` si no hubo ninguno). `lifeHoldId` **no viene** — ver el cambio de firma de `resolveLifeHold` más arriba. `lifeResolution` tampoco viene explícito: en un desaprobado con hold se deriva del ítem escudo en `activeItem` (nunca de `subtractLive`); en un aprobado siempre es `CHALLENGE_APPROVED`. `performedByUserId`/`performedByRole` son nuevos en este evento (antes solo los traía `CHALLENGE_ABORTED`); Accounting no los usa en la rama de liquidación — el actor de un `CHALLENGE_CREDIT` sigue siendo el sistema, no el alumno.

**Ruteo, según `challengeType` y `result.status`:**

- `challengeType ∈ {NORMAL, LLM}` y `status = APPROVED` → dispara la acreditación de monedas (solo en `NORMAL`: un LLM nunca acredita, decisión 2026-10-13), libera la vida como `CHALLENGE_APPROVED` (solo si el intento tenía hold, ver abajo) y resuelve los ítems (4.b.b.c.a). Un escudo listado no se gasta.
- `challengeType ∈ {NORMAL, LLM}` y `status = DISAPPROVE` → si el intento tenía hold, resuelve la vida según el ítem: con un escudo (efecto `ABSORB_FAILURE`) reservado y listado en `activeItem` el hold se libera y la vida se conserva (`SHIELD_APPLIED`, sin asiento); sin escudo listado, la vida se pierde (`CHALLENGE_FAILED`), también si hay un escudo reservado que Motor no informó. Sin hold (`lifeAtStake = false`) no hay vida que deducir ni proteger, y el escudo listado no se gasta. En paralelo, resuelve el consumo del resto de los ítems reservados según lo que reporte Motor en `activeItem` (4.b.b.c.b).
- Un `LLM` nunca tiene vida en juego: Motor manda siempre `lifeAtStake = false` y en su regla un LLM no cuesta vidas. Si igual llega con hold, es un error de Motor (ver "Defensa para LLM" en 4.b.b.c.b).
- `challengeType = LIVES` → recuperación de vida (4.a.b.a), sin monedas ni ítems.

Esta decisión (`challengeType`/`status`) es de negocio, no de transporte: el handler del evento no la toma. Se limita a leer el payload y llamar siempre a `ChallengeResolutionService.resolveAttempt(...)`, que rutea internamente. `CHALLENGE_ABORTED` **no** pasa por `resolveAttempt` ni por este ruteo — va a `resolveAbortedAttempt` (ver 4.b.b.d), un camino totalmente distinto que ni siquiera mira `challengeType`/`status`.

**SERVICIO ORQUESTADOR PARA LIQUIDAR DESAFÍO →** operación compuesta (monedas + vida + ítems, todo o nada) 

### **ChallengeResolutionService** 

**resolveAttempt(ChallengeAttemptCommand command)** **`→` void** — único punto de entrada, invocado por el handler de `challenges.events`. El comando lleva `eventId`, `producer`, `studentId`, `courseId`, `challengeId`, `challengeType`, `verdict`, `coinsAwarded`, `substractLife`, `consumedItemIds`, `addLife` y `unreadableFlags` (los nombres de las banderas que llegaron con un tipo que no es booleano). `producer` sale del sobre y se usa en el registro de idempotencia. `verdict` viene de `result.status` en el JSON de Motor. El servicio arma sus transacciones a mano con `TransactionTemplate`, no con `@Transactional`: la transacción del intento (idempotencia + liquidación) y, si hay un rechazo de negocio, otra `REQUIRES_NEW` para publicarlo (ver `LIQUIDATION_REJECTED` más abajo). No conoce Kafka: si retorna sin error el mensaje quedó resuelto y el consumer confirma el offset; si propaga una excepción no mapeada, es un fallo técnico (3 reintentos y DLT).

1. si `challengeType ∈ {NORMAL, LLM}` y `verdict == APPROVED` → `handleChallengeApproved(...)`
2. si `challengeType ∈ {NORMAL, LLM}` y `verdict == DISAPPROVE` → `handleChallengeDisapproved(...)`
3. si `challengeType == LIVES` → `handleRecoveryChallenge(eventId, studentId, courseId, challengeId, verdict)` (resuelve adentro si es `APPROVED` o `DISAPPROVE`, ver 4.a.b.a)

En el código (2026-10-07) el orquestador se queda con las transacciones, la idempotencia, el lock de la cuenta, `requireNotAlreadySettled` (que desde el 2026-10-14 registra el cierre en `challenge_settlements`) y `LIQUIDATION_APPLIED`; las tres ramas de arriba viven en `ChallengeAttemptSettler`, que corre en la transacción del orquestador y no abre ninguna.

### **4.b.b.c.a DESAFÍO APROBADO** 

**handleChallengeApproved(eventId, studentId, courseId, challengeId, coinsAwarded, substractLife, consumedItemIds)** **`→` void** 

**1.** Abrir transacción (`TransactionTemplate`, `PROPAGATION_REQUIRED`, `ISOLATION_READ_COMMITTED`); el handler no abre ninguna, así que la crea el orquestador. 

**2.** Idempotencia por eventId — una sola vez acá, no repetida en cada sub-servicio delegado. 

**3.** Obtener `accountId` bloqueando la cuenta `(studentId, courseId)` vía la operación pública de cuentas y exigir que esté activa (decisión 2026-10-02: se valida acá, antes de llamar a ningún colaborador) — `AccountNotFoundException` si no existe y `AccountInactiveException` si está inactiva. Es la **única** fuente posible de `AccountNotFoundException` en toda la liquidación: los pasos siguientes ya reciben `accountId` resuelto. 

**3.a.** `requireNotAlreadySettled(accountId, command)` (2026-10-07; con la tabla desde el 2026-10-14, ver "Duplicados" más abajo): apenas se bloquea la cuenta y antes de cualquier colaborador, registra el cierre en `challenge_settlements` y rechaza un segundo cierre del intento: `ATTEMPT_ALREADY_SETTLED` si el primero lo liquidó, `ATTEMPT_ALREADY_ABORTED` si lo anuló. Vale para todos los tipos, incluido `LIVES`.

**3.b.** Buscar el hold con `lifeHoldTransactionService.findLifeHold(accountId, challengeId)` (2026-10-04). Si existe, en cualquier estado, hay una vida reservada y siguen los pasos 4, 5 y 7. Si **no existe**, el intento arrancó con `lifeAtStake = false`: es un caso normal, no un error; se saltean la vida (pasos 4, 5 y 7) y se sigue con las monedas (6) y los ítems (8). Con un hold que ya no está `PENDING` no se saltea nada: `resolveLifeHold` lo rechaza con `LIFE_HOLD_INVALID_STATE`, salvo que lo haya liberado el job de reservas trabadas (`RELEASED` con `STALE_RESERVATION`): ese se liquida como cierre tardío (#588, ver R3 en 4.b.b.b). Desde el 2026-10-14 es solo una defensa de respaldo: un hold cerrado tiene su cierre en `challenge_settlements`, que lo rechaza antes, en el paso 3.a; queda para los intentos cerrados antes de la tabla. 

**4.** Solo con hold: si `substractLife == true` (invariante violado — no debería pasar nunca en esta rama), dejar una línea de auditoría `CHALLENGE_FLAG_MISMATCH` (motivo `SUBTRACT_LIVE_TRUE_IN_APPROVED`) y continuar igual: no se rechaza el mensaje ni se corta la liquidación, porque `substractLife` no gobierna ninguna decisión acá. Sin hold, `substractLife` se descarta: solo vale cuando la vida fue reservada. 

**5.** Solo con hold: la vida se resuelve siempre como `CHALLENGE_APPROVED` (cambio del 2026-10-07: `SHIELD_APPLIED` queda solo para el desaprobado, el escudo no actúa sobre un aprobado). Un escudo listado en `activeItem` no se gasta: se saca de la lista del paso 8, vuelve a su fila con sus cargas intactas y queda la línea de auditoría `SHIELD_KEPT_ATTEMPT_APPROVED`. 

**6.** coinsCreditService.applyChallengeCredit(eventId, accountId, challengeId, coinsAwarded) . Se omite si `challengeType = LLM`, con cualquier monto: un LLM otorga solo XP, así que se liquida sin acreditar y sigue con los pasos siguientes (decisión 2026-10-13). Si el monto es distinto de 0, positivo o negativo, antes deja una línea `CHALLENGE_FLAG_MISMATCH` con el motivo `COINS_IGNORED_IN_LLM` y el monto en `coins`. 

**7.** Solo con hold: lifeHoldTransactionService.resolveLifeHold(eventId, accountId, challengeId, CHALLENGE_APPROVED) . 

**8.** inventoryItemService.resolveReservedItemsForChallenge(accountId, challengeId, consumedItemIds, eventId, producer) — el `eventId` y el `producer` del `CHALLENGE_COMPLETED` solo sirven para las líneas de auditoría `ITEM_CONSUMED` y `ACTIVE_ITEM_NOT_RESERVED`: la idempotencia ya la resolvió el orquestador. Accounting consume lo que Motor lista en `activeItem`, salvo el escudo: en un aprobado nunca se gasta (con hold: `SHIELD_KEPT_ATTEMPT_APPROVED`; sin hold no hubo vida en juego: `SHIELD_KEPT_NO_LIFE_AT_STAKE`, decisión 2026-10-07). Los ítems reservados que Motor no lista vuelven a su fila. Justo después de bloquear la cuenta (paso 3) también se controla `addLive`: solo una línea de auditoría, ver 4.b.b.c.b. 

**8.b.** `LIQUIDATION_APPLIED` en el outbox (2026-10-07), en la misma transacción y después de los colaboradores: si algo falla antes, se revierte con todo lo demás y no sale. También deja la línea de auditoría `LIQUIDATION_APPLIED` y cuenta la métrica `accounting.challenges.liquidation` (resultado `approved`), las dos después del commit. 

**9.** Commit. 

**10.** El orquestador no confirma nada: si retorna sin error, el consumer de Kafka confirma el offset recién después del commit. 

Orden de bloqueos: cuenta (paso 3) → monedas reutiliza ese lock (paso 6) → vida reutiliza el lock de cuenta y bloquea el hold (paso 7) → ítems bloquea sus filas (paso 8).

**METODO DE ACREDITACIÓN DE MONEDAS** applyChallengeCredit en 4.a.a 

##### **MÉTODO PARA RESOLUCIÓN DEL ÍTEM** 

**InventoryItemService** 

resolveReservedItemsForChallenge(accountId, challengeId, consumedItemIds, eventId, producer) 

**1.** Unirse a la transacción que ya abrió el orquestador (no abre una propia). 

**2.** Buscar todas las instancias con reserved_challenge_id = challengeId AND status = 'RESERVED' , con lock ( FOR UPDATE ) sobre cada una. 

**3.** Para cada instancia encontrada: 

   - Si su id está en consumedItemIds : 

      - status = CONSUMED 

      - consumed_challenge_id = challengeId 

      - consumed_datetime = now() 

      - reserved_challenge_id = NULL 

   - Si no está en consumedItemIds : 

      - status = AVAILABLE 

      - reserved_challenge_id = NULL 

**4.** Persistir todas las instancias modificadas. 

##### **MÉTODO PARA LIQUIDAR VIDAS** 

#### **LifeHoldTransactionService** 

**resolveLifeHold(eventId, accountId, challengeId,** lifeResolution **)** **`→` LifeHold** 

**1.** Unirse a la transacción que ya abrió el orquestador (no abre una propia). 

**2.** Buscar el life_hold por (accountId, challengeId) , con lock ( FOR UPDATE ) — `LifeHoldNotFoundException` si no existe ninguna fila para esa cuenta+challenge (cambio de contrato 2026-09-23: ya no se busca por `lifeHoldId`, que dejó de venir en el evento de Motor; ver invariante 2 de arriba). La búsqueda no filtra por status: la invariante 2 garantiza a lo sumo una fila por (accountId, challengeId), y filtrar por `PENDING` acá dejaría sin uso el paso 3 — un hold ya resuelto nunca se encontraría, y siempre saldría `LifeHoldNotFoundException` en vez de `LifeHoldInvalidStateException`. 

**3.** Validar que status = PENDING — si el hold existe pero ya no está `PENDING`, `LifeHoldInvalidStateException` (no `InvalidHoldStateException`: ese nombre es de persona 4 para `coin_holds`, y confundirlos hace que `LIFE_HOLD_INVALID_STATE` se trate como fallo técnico y termine en el Dead Letter Topic — ver `CLAUDE.md`). Un hold ya resuelto no puede resolverse de nuevo, mismo invariante de siempre: solo desde `PENDING`. 

**4.** Ya no busca la cuenta por separado: `accountId` llega provisto por el orquestador, ya resuelto y bloqueado — reutiliza ese lock. 

**5.** Según lifeResolution : 

   - **CHALLENGE_APPROVED** : reservedLives -= quantity en la cuenta, sin tocar currentLives . Sin asiento en lives_ledgers . status = RELEASED , release_reason = CHALLENGE_APPROVED . 

   - **SHIELD_APPLIED** : reservedLives -= quantity , sin tocar currentLives . Sin asiento en lives_ledgers . status = RELEASED , release_reason = SHIELD_APPLIED . 

   - **CHALLENGE_FAILED** : reservedLives -= quantity **y** currentLives -= quantity . Insertar asiento en lives_ledgers ( movementType = CHALLENGE_DEDUCT , quantity negativo, sourceReferenceId = challengeId del hold). totalLivesLost += quantity , en la misma transacción. status del hold = COMMITTED . 

**6.** Persistir el hold actualizado y la cuenta actualizada. 

**7.** Devolver el LifeHold resultante. 

##### **VALORES POSIBLES PARA lifeResolution :** 

CHALLENGE_APPROVED → La vida se libera sin haber necesitado protección — el alumno aprobó sin arriesgar la vida reservada en ningún intento. 

SHIELD_APPLIED → La vida se libera porque un escudo absorbió la falla. Solo lo usa el desaprobado en el que Motor lista un escudo reservado (efecto `ABSORB_FAILURE`) en `activeItem`: el hold se libera, la vida se conserva y no se escribe nada en el ledger ([#134](https://github.com/2026-P4-BE/tpi-accounting/issues/134)). El escudo actúa solo al cierre de un desaprobado: no hay fallas intermedias (Motor evalúa `costsLife` una sola vez, al cierre, con el veredicto FAILED, los efectos reservados y el hold). Un aprobado nunca lo usa (antes de 2026-10-07 lo usaba). 

CHALLENGE_FAILED → La vida se pierde de verdad. El alumno agotó reintentos sin aprobar y sin protección. 

### **4.b.b.c.b DESAFÍO DESAPROBADO** 

Mismo evento de entrada que 4.b.b.c.a (`CHALLENGE_COMPLETED`), con `challengeType ∈ {NORMAL, LLM}` y `result.status = DISAPPROVE`. En esta rama `coins` viaja normalmente en `0` y no se usa para decidir: no se valida y no puede rechazar. Si llega un monto positivo (un número JSON legible), se ignora, nunca se acredita, y queda una línea `CHALLENGE_FLAG_MISMATCH` con el motivo `COINS_IGNORED_IN_DISAPPROVE` y el monto en el detalle `coins`; con `0`, ausente o un valor ilegible (se pasa `0`) no queda nada. La línea sale antes de llamar a cualquier colaborador. 

##### **MÉTODO ORQUESTADOR** 

handleChallengeDisapproved(eventId, studentId, courseId, challengeId, consumedItemIds) `→` void 

**1** . Abrir transacción. 

**2** . Idempotencia por eventId. 

**3** . Obtener `accountId` vía la operación pública de cuentas (igual que en el paso 3 de `handleChallengeApproved`). 

**3.a** . `requireNotAlreadySettled(accountId, command)`, igual que en 4.b.b.c.a (2026-10-07; con la tabla desde el 2026-10-14). 

**3.b** . Buscar el hold con `lifeHoldTransactionService.findLifeHold(accountId, challengeId)` (2026-10-04), igual que en 4.b.b.c.a. Sin hold (el intento arrancó con `lifeAtStake = false`) no hay vida que deducir ni proteger: se saltea el paso 4, `subtractLive` se descarta, y un escudo listado en `activeItem` no se gasta (se saca de la lista del paso 5, vuelve a su fila con sus cargas intactas y queda la línea de auditoría `SHIELD_KEPT_NO_LIFE_AT_STAKE`). Antes de seguir se controla `addLive`: solo una línea de auditoría, nunca cambia el resultado. 

**4** . Solo con hold: `inventoryItemService.anyIsShield(accountId, challengeId, consumedItemIds)` y después lifeHoldTransactionService.resolveLifeHold(eventId, accountId, challengeId, lifeResolution) — con un escudo reservado y listado en `activeItem`, `SHIELD_APPLIED` (el hold se libera, la vida se conserva y no hay asiento); sin escudo listado, `CHALLENGE_FAILED` (la vida se pierde, asiento `CHALLENGE_DEDUCT`), incluso si hay un escudo reservado que Motor no informó. El escudo se detecta **por su efecto** (`item_effect = ABSORB_FAILURE`, como hace Motor), no por `item_type = SHIELD`, y nunca por la bandera: `subtractLive` no decide, solo se controla (auditoría `CHALLENGE_FLAG_MISMATCH` si hay escudo y viene en `true`, o si no hay escudo y no viene en `true`; solo con hold). 

**5** . inventoryItemService.resolveReservedItemsForChallenge(accountId, challengeId, consumedItemIds, eventId, producer) — antes, en cualquier caso, se sacan de la lista los ítems `CONSUME_ON_PASS_ONLY` (`findReservedPassOnlyItems`, nunca un escudo): vuelven a su fila con sus cargas y queda la línea `BOOST_KEPT_ATTEMPT_DISAPPROVED` (tpi-accounting#148). Con hold se pasa el resto de la lista tal cual (el escudo listado se consume y pierde una carga: uno de 2 cargas vuelve a su fila); sin hold se pasa sin los escudos, que obtiene de `inventoryItemService.findReservedShields`.  

**5.b** . `LIQUIDATION_APPLIED` en el outbox, auditoría y métrica (resultado `disapproved`), igual que en el aprobado. 

**6** . Commit. 

**7** . Igual que en el aprobado: el consumer confirma el offset después del commit, el orquestador no lo hace. 

No llama a `applyChallengeCredit` bajo ninguna circunstancia: un desafío desaprobado jamás acredita monedas. El único efecto de un monto positivo es la línea de auditoría `COINS_IGNORED_IN_DISAPPROVE`.

**Control de banderas y datos de Motor (solo auditoría).** Regla: Accounting descarta `subtractLive` sin hold y lo controla con `CHALLENGE_FLAG_MISMATCH` solo con hold. `subtractLive` y `addLive` nunca deciden nada: se comparan con lo que Accounting ya resolvió y, si no coinciden, es un hecho sobre el evento recibido que se le puede mostrar a Motor, así que queda una línea `CHALLENGE_FLAG_MISMATCH` en `accounting.audit` (criterio de `docs/propuestas/manejo-errores-eventos-challenges.md`: auditoría para lo de otros micros, log técnico solo para un dato roto nuestro). Resultado `SUCCESS` (la liquidación sigue igual), el motivo en `reason`, y `eventId`, `accountId`, `challengeId` (referencia), veredicto, tipo y las dos banderas como detalles, sin datos personales. Nunca se rechaza ni va al DLT. Motivos: `SUBTRACT_LIVE_TRUE_WITH_SHIELD` (desaprobado con hold y escudo, `subtractLive = true`); `SUBTRACT_LIVE_NOT_TRUE_WITHOUT_SHIELD` (desaprobado con hold, sin escudo, `subtractLive` en `false` o ausente: hoy el handler no distingue ausente de `false`); `SUBTRACT_LIVE_TRUE_IN_APPROVED` (aprobado con hold); `ADD_LIVE_FALSE_IN_APPROVED_RECOVERY` (`LIVES` aprobado); `ADD_LIVE_TRUE_IN_DISAPPROVED_RECOVERY` (`LIVES` desaprobado); `ADD_LIVE_TRUE_IN_NORMAL_ATTEMPT` (`NORMAL` o `LLM`); `LLM_WITH_LIFE_AT_STAKE` (un `LLM` llegó con hold, ver abajo); `SUBTRACT_LIVE_NOT_BOOLEAN` y `ADD_LIVE_NOT_BOOLEAN` (la bandera llegó con un tipo que no es booleano, texto, número u objeto: se lee como `false`, la liquidación sigue y queda una línea por bandera; ausente o `null` vale `false` y no deja nada; salen con o sin hold y en cualquier tipo de desafío); `COINS_IGNORED_IN_DISAPPROVE` (un desaprobado de `NORMAL` o `LLM` con `coins` mayor que `0`), `COINS_IGNORED_IN_LIVES` (una recuperación `LIVES` con `coins` mayor que `0`) y `COINS_IGNORED_IN_LLM` (un LLM aprobado con `coins` distinto de `0`, positivo o negativo; decisión 2026-10-13), las tres con el monto en el detalle `coins`: no se acredita nada. La recuperación de vida la sigue decidiendo `result.status`. La línea se escribe con `record`, o sea después del commit: si el intento se rechaza (la transacción se revierte, por ejemplo con `ATTEMPT_ALREADY_SETTLED`), el desajuste de ese intento no queda auditado. Los controles de `subtractLive` contra el resultado solo corren con hold; sin hold se descarta y no se audita. Las líneas de bandera mal tipada y de monto ignorado no dependen del hold.

##### **Modelo de ítems y escudo (decisión 2026-10-07)**

- **`activeItem` sigue decidiendo qué se gasta.** Si Motor informa algo mal, el error es de Motor, no de Accounting. Solo cuentan los ids listados que además están `RESERVED` para ese intento en esa cuenta (los demás se ignoran y dejan una línea de auditoría `ACTIVE_ITEM_NOT_RESERVED`).
- **Ítems que no son escudo: los decide su `consumption_rule` (tpi-accounting#148, Fase 3, 2026-11-01).** Entre los que Motor lista en `activeItem` y están reservados para el intento, uno `ALWAYS_CONSUME` (o sin regla: los acreditados antes del cambio) gasta una carga en cualquier cierre, aprobado o desaprobado, con o sin vida en juego. Uno `CONSUME_ON_PASS_ONLY` gasta solo en un aprobado: en un desaprobado se saca de la lista, vuelve a su fila con sus cargas y queda la línea de auditoría `BOOST_KEPT_ATTEMPT_DISAPPROVED` (`ChallengeAttemptSettler.withoutPassOnlyItems`, que usa `inventoryItemService.findReservedPassOnlyItems`). La regla la aplica Accounting, acordado con Motor en [tpi-engine-challenge#362](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/362): Motor sigue listando todos los ítems que participaron del intento. Los reservados que no se listan vuelven a su fila. En una anulación (`CHALLENGE_ABORTED`) vuelven todos a su fila.
- **Escudo:** se gasta solo si se cumplen las tres cosas a la vez: está listado en `activeItem`, está reservado para ese intento y el intento es un **desaprobado con vida en juego** (hay hold `PENDING`). Entonces el hold se libera con `SHIELD_APPLIED` y la vida se conserva. En cualquier otro caso (aprobado con o sin hold, desaprobado sin hold) un escudo listado **no se gasta** y vuelve a su fila con sus cargas. Es una guarda: hoy Motor lista en `activeItem` todos los reservados (verificado en su `develop`, `d07cdbb`). Un desaprobado con hold y un escudo reservado pero **no** listado se resuelve `CHALLENGE_FAILED`: Motor no lo informó.
- **El escudo actúa solo al cierre de un desaprobado.** No hay fallas intermedias: Motor evalúa `costsLife` una sola vez al cierre, con el veredicto FAILED, los efectos reservados y el hold. Motor lo confirmó como parte de su contrato ([tpi-engine-challenge#123](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/123), 2026-10-09): `AttemptClosureEventAssembler.completed` y `AttemptRewardRules.costsLife`, con el veredicto FAILED, los efectos reservados y el hold; lo dejó escrito en `docs/G09-ACUERDO-EFECTOS-ITEMS.md` de su repo. El código se verificó en su `develop` `d07cdbb` (2026-10-07).
- **Detección por efecto, no por tipo:** el escudo es el ítem con `item_effect = ABSORB_FAILURE` (como Motor), no el de `item_type = SHIELD`. Cambia `anyIsShield` y `findReservedShields` de `InventoryItemServiceImpl`.
- **`activeItem` sigue acotando qué se gasta (decisión 2026-11-01).** La Fase 3 aplica la regla sobre los ítems listados y reservados, no sobre todos los reservados: así la reversión de un intento (`ChallengeAttemptReverser`, que compara lo gastado con lo que Motor listó en el cierre) no cambia. Los boosts por tiempo se acreditan desde el #447 (PR A) y desde la PR B entran a la reserva solo mientras están vigentes, sin gastar cargas ni aplicar `consumption_rule`; su vencimiento por job es de la PR C (`InventoryExpirationScheduler`, 2026-11-06). Mercado los tiene bloqueados con `market.offers.ttl-boost.enabled` (tpi-market#254).

##### **Defensa para LLM (decisión 2026-10-07)**

Motor manda siempre `lifeAtStake = false` para un `LLM` (`AttemptOpeningTransactions.lifeAtStake`) y en su regla un `LLM` nunca cuesta vidas: no se reserva vida, no hay hold. Motor lo confirmó ([tpi-engine-challenge#123](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/123), 2026-10-09; `docs/contracts/eventos-bus.md` de su repo): un `LLM` con hold sería un error suyo. Si igual llega un `CHALLENGE_COMPLETED` de un `LLM` **con hold**, es un error de Motor y la liquidación no descuenta la vida: el hold se libera como `CHALLENGE_APPROVED` (el motivo existente más cercano a "sin costo"; un motivo propio exigiría migrar el `ENUM` de `life_holds` y su espejo), un escudo listado no se gasta y queda una línea `CHALLENGE_FLAG_MISMATCH` con motivo `LLM_WITH_LIFE_AT_STAKE` (también en un aprobado con hold, donde no cambia nada más). Para los duplicados decide el registro de cierres, no el motivo de liberación (ver abajo). No se toca el endpoint de reserva.

##### **Duplicados: `challenge_settlements` (2026-10-14)**

La idempotencia es por `eventId`: un segundo cierre del mismo intento con otro `eventId` no la absorbe. Desde el 2026-10-14 lo decide la tabla `challenge_settlements` (4.b.b.e). Reemplaza a la opción A provisoria del 2026-10-07, que deducía el cierre del estado del hold o de un ítem `CONSUMED` y no veía los intentos sin ningún rastro.

- **Qué se registra:** todo cierre procesado sin rechazo deja una fila por cuenta e intento: un `CHALLENGE_COMPLETED` (aprobado o desaprobado, de `NORMAL`, `LLM` o `LIVES`) o un `CHALLENGE_ABORTED`, también el que no libera nada. Se escribe en la misma transacción del cierre, con la cuenta ya bloqueada y antes de los colaboradores (`requireNotAlreadySettled`: paso 3.a de 4.b.b.c.a y 4.b.b.c.b, paso 3 de 4.b.b.d). Si el cierre se rechaza o falla, la fila se revierte con él y Motor puede reenviar con otro `eventId`.
- **Qué se rechaza:** un segundo cierre del intento choca con `UNIQUE(account_id, challenge_id)`. El motivo dice cómo terminó el **primer** cierre, no qué llegó segundo:

| Primer cierre (fila) | Llega después | Motivo de `LIQUIDATION_REJECTED` |
|---|---|---|
| `COMPLETED` | `CHALLENGE_COMPLETED` o `CHALLENGE_ABORTED` | `ATTEMPT_ALREADY_SETTLED` |
| `ABORTED` | `CHALLENGE_COMPLETED` o `CHALLENGE_ABORTED` | `ATTEMPT_ALREADY_ABORTED` |

- **Para todos los tipos, con o sin hold, y antes de mirar el hold.** Un `CHALLENGE_COMPLETED` después de un `CHALLENGE_ABORTED` con hold es `ATTEMPT_ALREADY_ABORTED` (antes, `LIFE_HOLD_INVALID_STATE`). Sin hold ya no acredita monedas (antes las acreditaba, porque nada recordaba la anulación). Un desaprobado o un LLM aprobado sin ningún rastro ya no se procesan de nuevo. Una anulación de un intento ya liquidado ya no responde `LIQUIDATION_APPLIED`: se rechaza con `ATTEMPT_ALREADY_SETTLED`.
- **`LIVES`:** un segundo `LIVES` del mismo intento es `ATTEMPT_ALREADY_SETTLED`. Antes terminaba en un fallo técnico (va al DLT) o, si el alumno había vuelto a 0 vidas, acreditaba una segunda vida. Un primer `LIVES` ya no falla por las vidas del alumno (4.a.b.a): acredita 1 vida truncada al máximo, o no acredita nada si ya está en él, y en los dos casos deja su fila.
- **Defensas de respaldo:** la guarda de monedas (R1) y el estado del hold (`LIFE_HOLD_INVALID_STATE`). Sirven para los intentos cerrados antes de la tabla, que no tienen fila: no hay backfill (límite conocido; estamos en dev).
- **Dos cierres al mismo tiempo:** el lock de la cuenta los serializa y el segundo encuentra la fila del primero. El insert (`ON DUPLICATE KEY UPDATE id = id`) y la lectura del primer cierre (`SELECT ... FOR SHARE`) leen el último dato confirmado aunque la foto (snapshot) de la transacción sea anterior, así que la guarda vale en cualquier aislamiento. Sin el lock de la cuenta, el `UNIQUE` alcanza solo: el segundo insert espera al primero.
- **Qué no es:** un registro de hechos propios (qué cierres procesó Accounting). No guarda estados del intento de Motor ni valida que el intento sea del alumno: R10 está decidido, lo valida Motor (2026-10-17).
- **Resuelto (2026-10-09), el largo de `attemptId`.** `LIQUIDATION_APPLIED` escribe el `attemptId` en `outbox_events.aggregate_id` (`CHAR(36)`). El lector valida ahora que `userId`, `courseId` y `attemptId` sean texto de 1 a 36 caracteres; si no, el cierre va al DLT por identidad rota y nunca llega al outbox. Un id que no es UUID pero cabe en 36 caracteres se acepta, como antes.

**Caso especial →** evento de Accounting hacia Motor cuando el mensaje de liquidación en sí no se puede procesar 

##### **Los motivos de rechazo posibles:** 

Los puntos donde `handleChallengeApproved` / `handleChallengeDisapproved` pueden fallar por una razón de negocio son:

- **LIFE_HOLD_NOT_FOUND** — **este motivo no sale de la liquidación.** Desde la #107 (mergeada el 2026-10-06) un intento sin `life_hold` arrancó con `lifeAtStake = false` y se liquida sin vida, así que no hay rechazo. La excepción (`LifeHoldNotFoundException`) solo se lanza cuando no existe ninguna fila de hold para esa cuenta y ese intento; con una fila que ya no está `PENDING` sale `LIFE_HOLD_INVALID_STATE` (desde el 2026-10-14, solo como respaldo: ver ese motivo). El mapeo sigue en el código por si el hold desapareciera entre la lectura y la resolución, algo que el lock de la cuenta impide.

- **LIFE_HOLD_INVALID_STATE** — el hold existe pero ya no está PENDING, y no lo liberó el job de reservas trabadas: uno `RELEASED` con `STALE_RESERVATION` se liquida como cierre tardío (#588) y nunca da este motivo. Desde el 2026-10-14 es solo una defensa de respaldo: un hold cerrado tiene su cierre en `challenge_settlements`, que rechaza antes con `ATTEMPT_ALREADY_SETTLED` (lo cerró una liquidación) o `ATTEMPT_ALREADY_ABORTED` (lo cerró una anulación). Queda para los intentos cerrados antes de la tabla (sin backfill). 

- **ACCOUNT_NOT_FOUND** — la cuenta `(studentId, courseId)` referenciada por el evento no existe. Desde 2026-09-23, **solo puede salir del paso de obtener `accountId`**: como `applyChallengeCredit`/`resolveLifeHold`/`resolveReservedItemsForChallenge` reciben `accountId` ya resuelto y bloqueado en la misma transacción, ninguno de ellos puede lanzarla. 

- **ACCOUNT_INACTIVE** — la cuenta se desactivó entre que se creó el hold y que llegó la liquidación. Sale del paso de obtener `accountId` (que valida el estado activo apenas bloquea la cuenta, para todas las ramas, también la recuperación de vida desaprobada y la anulación); los colaboradores (`applyChallengeCredit`, `resolveLifeHold`, la recuperación de vida) la vuelven a validar, pero ya no se llega a ellos con la cuenta inactiva. La resolución de los ítems no valida si la cuenta está activa. 

- **INVALID_PAYLOAD** (propuesto 2026-10-03; Motor lo lee y guarda `reason` e `invalidFields`, [tpi-engine-challenge#123](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/123)) — un `CHALLENGE_COMPLETED` con un campo de Motor faltante o mal formado: `challenge_type`, `result.status`, `resources`, `resources.coins` o `resources.active_item` (qué hace fallar a cada uno, en "Lectura del payload" más arriba). El payload lleva además `invalidFields`, la lista de los campos que fallaron (de uno a cinco nombres, nunca valores, en ese orden fijo), que solo aparece con este motivo. Motor guarda `reason` en un `VARCHAR(64)`: **todo motivo nuevo tiene que tener 64 caracteres o menos**. Se detecta al leer el payload, antes de tocar la base: no hay nada que revertir, y se revisa **antes** que la cuenta y el hold, porque un payload roto es un error de Motor que se repite en todos los eventos y no depende del estado de ningún alumno. Por eso, un evento sin `resources` de una cuenta inexistente o inactiva sale como `INVALID_PAYLOAD`. Como cualquier rechazo, deja el hold `PENDING` y la vida y los ítems reservados, y como el hold no vence por tiempo (2026-10-04) siguen así hasta que Motor reenvíe el `CHALLENGE_COMPLETED` de ese intento con un `eventId` nuevo, o lo anule con `CHALLENGE_ABORTED` (Motor hoy no reenvía; su `develop` `c7b46ab`). En `LIVES` solo pueden fallar `challengeType` y `result.status`.

- **INVALID_COINS_AWARDED** (agregado 2026-09-23) — en el flujo aprobado, `coins` viene presente pero negativo, o **no viene** o es `null` (falta `resources.coins` dentro de un bloque `resources` presente; un `0` exacto **no** entra acá: un `NORMAL` aprobado con `0` se liquida sin acreditar, como un LLM, decisión de Flor 2026-10-15, porque Motor deja configurar 0 monedas, `SettingsValidation.java:59`, `develop` e95adac; si falta el bloque `resources` entero en `NORMAL` o `LLM` no es este caso: es `INVALID_PAYLOAD`, ver arriba): el lector del evento pasa `null` al comando (que distingue el ausente del `0`) y sigue el mismo camino, sin tratarlo como mensaje mal formado (decisión confirmada por todo el equipo en la Planning del 2026-09-30: un aprobado sin monto es un rechazo de negocio, no un mensaje roto; vale lo que hace el código). Solo aplica cuando `status = APPROVED`; en `DISAPPROVE`, `coins = 0` es el valor normal y no dispara nada. Lo lanza `applyChallengeCredit` como `InvalidChallengeCreditAmountException`. **Excepción (decisión 2026-10-13):** un LLM aprobado no llega a `applyChallengeCredit` con ningún monto (`0`, `null`, ausente, positivo o negativo) y no se rechaza: según Motor ([issue #218](https://github.com/2026-P4-BE/tpi-accounting/issues/218), sección 3.3) un LLM otorga solo XP y nunca monedas (es lo que informa Motor, no un contrato firmado), así que se liquida sin acreditar. Si el monto es distinto de `0`, positivo o negativo, queda una línea de auditoría `COINS_IGNORED_IN_LLM`. Un `coins` de un LLM que no es número sigue siendo `INVALID_PAYLOAD`. **Precedencia:** si además la cuenta está inactiva, el motivo es `ACCOUNT_INACTIVE` y no este, porque el paso de obtener `accountId` valida la cuenta activa antes de que `applyChallengeCredit` valide el monto (hasta el 2026-10-02 el orden era el inverso y ese caso salía como `INVALID_COINS_AWARDED`). Es un reordenamiento deliberado, de un caso borde. 

- **ATTEMPT_ALREADY_SETTLED** (propuesto 2026-10-06; Motor lo cubre también para desaprobados y lo guarda como rechazo con ese `reason`, [tpi-engine-challenge#123](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/123)) — el intento ya tiene un primer cierre `COMPLETED` en esa cuenta y llega otro cierre con otro `eventId` (la idempotencia es por `eventId`, así que no lo absorbe): un `CHALLENGE_COMPLETED` de cualquier tipo, aprobado o desaprobado, o un `CHALLENGE_ABORTED`. Desde el 2026-10-14 lo decide `challenge_settlements` (ver "Duplicados"), apenas se bloquea la cuenta y antes de cualquier colaborador, así que gana a `LIFE_HOLD_INVALID_STATE`. La segunda defensa es la guarda de monedas: `applyChallengeCredit` lanza `ChallengeCreditAlreadyAppliedException` si ya hay un `CHALLENGE_CREDIT` de ese intento en esa cuenta, y debajo está el índice único funcional `uq_coins_ledgers_challenge_credit` (cuenta + intento, solo `CHALLENGE_CREDIT`). Cubierto también sin hold (R1).

- **ATTEMPT_ALREADY_ABORTED** (nuevo, 2026-10-14; se le avisa a Motor al mergear) — el intento ya tiene un primer cierre `ABORTED` en esa cuenta y llega otro cierre con otro `eventId`: un `CHALLENGE_COMPLETED` (con o sin hold) o otro `CHALLENGE_ABORTED`. Lo decide `challenge_settlements`, antes de mirar el hold. No cambia nada: la anulación ya liberó el hold y los ítems, y el cierre que llega después no acredita ni descuenta. 23 caracteres, dentro de los 64 de Motor.

- **TECHNICAL_FAILURE** (2026-11-19, [tpi-engine-challenge#571](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/571)) — un `CHALLENGE_COMPLETED` o un `CHALLENGE_ABORTED` falló por algo técnico (la base, Cursos o el Gateway sin responder) y agotó los reintentos del consumidor. No se escribió nada: la transacción del cierre se revirtió cada vez. Sale antes de mandar el mensaje a `challenges.events.DLT` (`InboundEventDispatcher.onRetriesExhausted` → `ChallengeEventsInboundHandler`), nunca en el primer fallo ni con un mensaje mal formado. **No registra el `eventId`** (a diferencia del resto de los rechazos): Motor reenviará el cierre solo, con el mismo `eventId` y el mismo payload, esperando 1, 2 y 4 minutos, y después del tercer reenvío queda para un operador (tpi-engine-challenge#575, mergeada el 2026-11-21); si la respuesta registrara el `eventId`, el reenvío se descartaría sin respuesta y el alumno seguiría con la vida reservada. Para un cierre es el único motivo que dispara un reenvío de Motor; `ATTEMPT_ALREADY_SETTLED` y `ATTEMPT_ALREADY_ABORTED` son definitivos (una rectificación también se republica tras un `ATTEMPT_NOT_SETTLED`). Si la respuesta se confirma y falla la publicación al DLT, Spring reentrega y sale una segunda respuesta con otro `event_id` (aleatorio a propósito, `ChallengeLiquidationReporter`): se acepta, el duplicado solo puede gastar un reenvío de Motor. El riesgo de procesar dos veces lo cubre `challenge_settlements`: si el primer intento llegó a escribir el cierre, cualquier otro `eventId` se rechaza. Si la falla original fue la base, la respuesta también puede fallar: el mensaje no va al DLT y el consumidor lo vuelve a entregar. `ChallengeTechnicalFailureMySqlIntegrationTest`. 17 caracteres.

* handleChallengeApproved y handleChallengeDisapproved deben implementar estos caminos. Traducir por tipo de excepción, no por quién la lanzó. 

### **EVENTO LIQUIDATION_REJECTED** 

{ "event_id": "f8a3...", "event_type": "LIQUIDATION_REJECTED", "event_version": 1, "timestamp": "2026-09-19T20:22:03Z", "producer": "tema-08-accounting-service", "payload": { "correlation_id": "<eventId del CHALLENGE_COMPLETED original, o del CHALLENGE_ABORTED si es una anulación rechazada (ACCOUNT_NOT_FOUND, ACCOUNT_INACTIVE, ATTEMPT_ALREADY_SETTLED o ATTEMPT_ALREADY_ABORTED)>", "student_id": "stu-8821", "course_id": "crs-14", "attempt_id": "chl-450", "reason": "LIFE_HOLD_INVALID_STATE" } }

Ya no incluye `lifeHoldId` (dejó de existir en el contrato de entrada): `attemptId` es la única referencia al hold afectado disponible. Es el `attemptId` de Motor (no el `challenge_id` fijo del desafío): adentro de Accounting ese valor se llama `challengeId`, pero en el payload de este evento se publica como `attemptId`.

### **EVENTO LIQUIDATION_APPLIED**

**Contrato confirmado por Motor ([tpi-engine-challenge#123](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/123), 2026-10-09); lo consume Motor, mergeado en su PR tpi-engine-challenge#129 el 2026-10-09. Notifications ya lo lista en `contratos-kafka` y remite a este AsyncAPI para los motivos ([tpi-notifications#126](https://github.com/2026-P4-BE/tpi-notifications/issues/126)).** Confirma que un cierre de Motor (`CHALLENGE_COMPLETED` o `CHALLENGE_ABORTED`) se procesó sin rechazo, aunque no haya cambiado nada (un `LIVES` desaprobado, una primera anulación sin hold). Es la contraparte positiva de `LIQUIDATION_REJECTED` (cierra R4).

{ "event_id": "c41d...", "event_type": "LIQUIDATION_APPLIED", "event_version": 1, "timestamp": "2026-10-07T20:22:03Z", "producer": "tema-08-accounting-service", "payload": { "correlation_id": "<eventId del CHALLENGE_COMPLETED o CHALLENGE_ABORTED de Motor>", "student_id": "stu-8821", "course_id": "crs-14", "attempt_id": "chl-450" } }

- **Cuándo sale:** siempre que un cierre se procesa sin rechazo. **No** sale ante un repetido con el mismo `eventId` (`registerIfAbsent` = 0) ni ante un rechazo.
- **Cómo:** se escribe en el outbox en la **misma transacción** del intento (liquidación o anulación), al final, después de los colaboradores. Si algo falla, se revierte junto con todo lo demás y no sale. `eventId` propio nuevo, `aggregateType = CHALLENGE`, `aggregateId` = el intento, key `studentId:courseId`, por `accounting.events`. `attemptId` es el `attemptId` de Motor, igual que en `LIQUIDATION_REJECTED`.
- **Auditoría y métrica:** cada cierre deja una línea `LIQUIDATION_APPLIED` (`SUCCESS`) o `LIQUIDATION_REJECTED` (`REJECTED`, el motivo en `reason`) en `accounting.audit`, con actor `SERVICE` = el `producer` del evento de Motor, y cuenta `accounting.challenges.liquidation` con los tags `result` (`approved`, `disapproved`, `recovered`, `recovery_failed`, `aborted`, `rejected`, y desde la reversión y la rectificación `reversed`, `reversal_rejected`, `adjusted`, `adjustment_rejected`) y `reason` (`none` o el motivo en minúsculas). La línea y la métrica salen después del commit; las del rechazo, después del commit de su transacción propia.

**Cómo se publica (código):** la transacción del intento se revierte completa y el orquestador traduce la excepción por tipo a uno de los siete motivos (cualquier otra se relanza como fallo técnico; `TECHNICAL_FAILURE` es aparte: lo publica `onRetriesExhausted`, no esta traducción). Todo motivo mide 64 caracteres o menos, porque Motor guarda `reason` en un `VARCHAR(64)` (`LiquidationRejectionReasonsLengthTest`). `INVALID_PAYLOAD` es aparte: el handler lo detecta antes de abrir la transacción del intento y lo publica directo (`rejectInvalidPayload`). Después abre una transacción **nueva** (`REQUIRES_NEW`): repite `registerIfAbsent` con el `eventId` original y, si devuelve 1, escribe en el outbox un evento con `eventId` **propio** (nunca el del original, que va solo en `correlationId`), `aggregateType = CHALLENGE`, `partitionKey = studentId:courseId`, que sale por `accounting.events`. Si devuelve 0, otro consumidor ya lo resolvió y no se publica un segundo rechazo. Este armado a mano está marcado como provisorio en el código, hasta que exista un patrón común de mensajería para rechazos de negocio.

### **EVENTO DE NOTIFICIÓN DE ÍTEMS CONSUMIDOS EN UN DESAFÍO** 

**Tópico:** accounting.events

{ "event_id": "d5f9...", "event_type": "ITEM_CONSUMED", "timestamp": "2026-09-19T20:22:05Z", "producer": "tema-08-accounting-service", "payload": { "student_id": "stu-8821", "course_id": "crs-14", "challenge_id": "chl-450", "consumed_items": [ { "item_instance_id": "item-901", "item_name": "Escudo" }  ] } }

### **4.b.b.d Anulación de intento — CHALLENGE_ABORTED**

Motor cierra un intento **sin veredicto**: lo anuló un profesor, o el corrector no respondió en 24hs, o el alumno lo abandonó. Contrato confirmado con Motor G09 (2026-09-27) — reemplaza por completo lo que se pensaba antes de esa fecha (ver `CLAUDE.md`, Pendientes, para la historia).

**Punto central: un intento anulado nunca se liquidó, así que nunca movió recursos.** `resources.coins` siempre `0`, `resources.addLive`/`subtractLive` siempre `false`, `resources.activeItem` siempre `[]` (por ahora — Motor no aplica multiplicadores de ítems todavía). No hay nada que revertir en `coins_ledgers` ni en `lives_ledgers`: la vida del intento seguía `PENDING` en su `life_hold`, y los ítems equipados seguían `RESERVED`, sin haber llegado nunca a `COMMITTED`/`CONSUMED`.

#### **EVENTO DE ENTRADA — CHALLENGE_ABORTED**

Mismo tópico (`challenges.events`), mismo envelope y **misma estructura de payload** que `CHALLENGE_COMPLETED` (ver 4.b.b.c) — Motor lo garantiza explícitamente. Ejemplo: un profesor anuló un intento en curso.

```json
{
  "event_id": "3c98863f-67db-45f8-8bb8-f58c704e9c71",
  "event_type": "CHALLENGE_ABORTED",
  "event_version": 1,
  "timestamp": "2026-09-27T16:05:00Z",
  "producer": "tema-03-challenges-service",
  "payload": {
    "resources": {
      "coins": 0.00,
      "xp": 0,
      "add_live": false,
      "subtract_live": false,
      "active_item": []
    },
    "id_user": "stu-8821",
    "id_course": "crs-14",
    "id_node": "5d2a7c10-3e4f-4a5b-9c6d-7e8f90a1b2c3",
    "id_attempt": "a4b5c6d7-1111-4222-8333-944455556666",
    "challenge_id": "chl-450",
    "challenge_version": 2,
    "challenge_type": "NORMAL",
    "content_type": "THEORETICAL",
    "difficulty": "EASY",
    "mandatory": false,
    "performed_by_user_id": "c0ffee00-aaaa-4bbb-8ccc-ddddeeeeffff",
    "performed_by_role": "PROFESSOR",
    "result": {
      "status": null,
      "score": null,
      "completed_at": "2026-09-27T16:04:59Z",
      "late": false,
      "attempt_number": 2,
      "resolution_time": null,
      "started_at": "2026-09-27T15:50:00Z",
      "submitted_at": null,
      "approval_threshold": 60,
      "max_attempts": 3,
      "last_attempt": false,
      "closure_reason": "CANCELLED",
      "closure_detail": "Consigna publicada con un error"
    }
  }
}
```

`closureReason` (`CANCELLED`/`EXPIRED`/`ABANDONED`) y `performedByUserId`/`performedByRole` (`STUDENT`/`PROFESSOR`/`ADMIN`/`SYSTEM`, `null` solo cuando `closureReason = EXPIRED`) llegan por completitud del contrato, pero **Accounting no los usa** para decidir nada — a diferencia del diseño anterior (ver `CLAUDE.md`, Pendientes), no hace falta el actor para ninguna reversión, porque no hay reversión.

**SERVICIO ORQUESTADOR PARA ANULAR INTENTO →** operación compuesta (vida + ítems, todo o nada), mucho más simple que la liquidación

### **ChallengeResolutionService**

**resolveAbortedAttempt(eventId, producer, studentId, courseId, challengeId)** **`→` void** — único punto de entrada para `CHALLENGE_ABORTED`, invocado por el handler de `challenges.events`. Solo necesita los identificadores; no lee `resources` ni `result` porque no tiene nada que aplicar de ahí.

1. Idempotencia por `eventId`.
2. Bloquea la cuenta (`studentId`, `courseId`) y exige que esté activa: `AccountNotFoundException` si no existe y `AccountInactiveException` si está inactiva, que se rechazan con `LIQUIDATION_REJECTED` (ver el párrafo de abajo).
3. Registra la anulación en `challenge_settlements` (`requireNotAlreadySettled`, 2026-10-14), antes de leer el hold: si el intento ya tiene un cierre en esa cuenta, se rechaza con `ATTEMPT_ALREADY_SETTLED` (ya se liquidó) o `ATTEMPT_ALREADY_ABORTED` (ya se anuló). Ver "Duplicados" en 4.b.b.c.b.
4. Lee sin lock el `life_hold` de esa cuenta y ese `challengeId`, con `lifeHoldTransactionService.findLifeHold` (el orquestador no accede al repositorio de holds). Con la cuenta bloqueada nadie más transiciona sus holds, así que leer y después liberar es seguro.
5. Si está `PENDING`: `lifeHoldTransactionService.releaseForChallengeCancellation(accountId, challengeId)` — el hold pasa a `RELEASED` con `releaseReason = CHALLENGE_ABORTED` (mismo enum de 4.b.a), cada ítem `RESERVED` de ese `challengeId` vuelve a su fila (`EQUIPPED`, o `AVAILABLE` si no tiene) sin gastar carga, y se publica el evento de liberación del hold. Sin asiento en ningún ledger.
6. Si no hay hold `PENDING` (un desafío `LIVES` nunca reserva vida y un intento iniciado con `lifeAtStake = false` tampoco; ya no existe el hold "vencido", porque no vence por tiempo): solo `inventoryItemService.releaseReservedItemsForChallenge(accountId, challengeId)` para los ítems que hayan quedado `RESERVED`, y se loguea (decisión 2026-09-28). Un hold ya liberado sin cierre registrado solo queda en los intentos cerrados antes de la tabla: ahí sigue siendo un no-op.
7. `LIQUIDATION_APPLIED` en el outbox, auditoría y métrica (resultado `aborted`), en la misma transacción y también cuando no había nada que liberar (2026-10-07).
8. Commit.

La falta de hold no es un error (paso 6). En cambio, una cuenta inexistente o inactiva y un cierre repetido (paso 3) se rechazan como en la liquidación (decisión 2026-10-02, y 2026-10-14 para el cierre repetido). Para la cuenta: el paso 2 exige además que la cuenta esté activa, y si falla, la transacción del intento se revierte y se publica `LIQUIDATION_REJECTED` con `ACCOUNT_NOT_FOUND` o `ACCOUNT_INACTIVE` en una transacción nueva (con su propio `registerIfAbsent` del eventType `CHALLENGE_ABORTED`; `correlationId` = `eventId` de la anulación), sin reintentos ni DLT. Cualquier otra excepción de la anulación (por ejemplo, un hold que cambia de estado) sigue siendo fallo técnico. La baja de cuenta libera los holds y los ítems `RESERVED`, así que rechazar una anulación sobre una cuenta inactiva no deja nada trabado.

El hold se consulta antes de liberar, en vez de atrapar `LifeHoldNotFoundException`: una excepción que cruza el servicio de life holds (`MANDATORY`) deja la transacción marcada para rollback aunque se la atrape.

### **4.b.b.e.1 Efecto de vidas por intento — challenge_life_outcomes** (2026-11-07)

Una fila por cuenta e intento con el efecto de vidas que Accounting asentó: `settlement_status` (`SETTLED`, `ABORTED`, `RECTIFIED`, `REVERSED`, `UNKNOWN`, `NOT_SETTLED`), `outcome_version`, `net_life_delta`, `life_reason` y `result_revision`. La escriben el cierre, la rectificación y la reversión en la misma transacción, con la cuenta bloqueada; antes de la primera escritura sobre un intento anterior a la tabla se captura la base histórica (`ensureBaseline`). **Es una denormalización documentada:** casi todo se podría derivar de `lives_ledgers`, `challenge_settlements`, las revisiones y los holds (el verificador histórico lo hace para los intentos previos), pero la tabla guarda el motivo y el neto ya resueltos para que `LIQUIDATION_APPLIED`, `LIQUIDATION_ADJUSTED`, `LIQUIDATION_REVERSED` y `GET .../life-outcome` no los recalculen. Los ledgers siguen inmutables: la tabla solo se lee de ellos. Migración `V20261107120000__create_challenge_life_outcomes.sql` (con `_audit` y triggers; la `_audit` entra en la retención). Flag `app.challenges.life-outcomes.enabled` solo para el GET.

### **4.b.b.e Registro de cierres — challenge_settlements** (2026-10-14)

Una fila por cuenta e intento por cada cierre de Motor (`CHALLENGE_COMPLETED` o `CHALLENGE_ABORTED`) que Accounting procesó sin rechazo. Decide los duplicados (ver "Duplicados" en 4.b.b.c.b). Migración `V20261014173057__create_challenge_settlements.sql`; la escribe `ChallengeSettlementService` (`registerCompleted`, `registerAborted`), que usa el orquestador, nunca el repositorio.

#### **challenge_settlements**

|**Campo**|**Tipo dato**|**Para qué sirve**|
|---|---|---|
|id|CHAR(36)|PK, identificador de la fila|
|account_id|CHAR(36)|NOT NULL, FK → student_accounts.id (RESTRICT)|
|challenge_id|CHAR(36)|NOT NULL. El intento de Motor (`id_attempt`), como en `life_holds`|
|closure_type|ENUM|NOT NULL. `COMPLETED` o `ABORTED`: cómo terminó el primer cierre|
|challenge_type|ENUM|`NORMAL`, `LLM` o `LIVES`. NULL en una anulación, que no lo trae|
|verdict|ENUM|`APPROVED` o `DISAPPROVE`. NULL en una anulación|
|event_id|CHAR(36)|NOT NULL. El `eventId` del cierre que creó la fila|
|created_datetime, created_user, last_updated_datetime, last_updated_user, is_active|—|Columnas obligatorias. El usuario es `SystemActor.SYSTEM_USER_ID` (valor provisorio, ver Pendientes de `CLAUDE.md`)|

- `UNIQUE uq_challenge_settlements_account_challenge (account_id, challenge_id)`: una sola fila por intento y cuenta, para siempre. Sirve también de índice para la FK, así que no hay otro.
- `CHECK chk_challenge_settlements_closure_fields`: `COMPLETED` con tipo y veredicto, `ABORTED` sin ninguno de los dos.
- **Append-only** (por qué): es un registro de hechos, como los ledgers. La aplicación solo inserta, con `INSERT ... ON DUPLICATE KEY UPDATE id = id`, que ante un duplicado no cambia nada, y nunca actualiza ni borra. Por eso lleva solo el trigger de INSERT (`trg_challenge_settlements_ai`) y figura en `INSERT_ONLY_TABLES` de `SchemaConformanceTest`; sin trigger de UPDATE, un insert duplicado tampoco puede dejar filas en el espejo. No lleva `deleted_datetime` ni `@Version`.
- Espejo `challenge_settlements_audit`: las mismas columnas más `version` (PK, `BIGINT AUTO_INCREMENT`).
- Sin backfill: los intentos cerrados antes de la tabla no tienen fila.

### **4.b.b.f Reversión de un intento ya liquidado — CHALLENGE_REVERSED** (2026-10-21)

Decisión de Flor (2026-10-17). Motor aceptó los nombres en tpi-engine-challenge#303 (comentario del 2026-10-19) y los publica desde su PR tpi-engine-challenge#324. Es un camino distinto del pedido directo de un ADMIN (`COIN_LEDGER_REVERSAL_REQUESTED`, apagado, ver la reversión de monedas): no lo reemplaza ni lo toca. Accounting no expone ningún endpoint para esto; llega por evento y desde Motor.

**Disparador.** Un profesor invalida o cancela un intento que Accounting ya liquidó. Motor lo registra (`POST /challenges/{challengeId}/intentos/{attemptId}/reversion`, con su propio registro `attempt_reversal`) y publica `CHALLENGE_REVERSED` en `challenges.events`. El estado académico del intento en Motor no cambia: sigue `COMPLETED` o `FAILED`.

**Payload de entrada.** Motor repite el payload del `CHALLENGE_COMPLETED` original sin cambios (`id_user`, `id_course`, `id_attempt`, `challenge_type`, `result`, `resources` con `coins`, `active_item`, `subtract_live`, `add_live`) y agrega tres campos: `reason` (obligatorio), `requested_by` (UUID del profesor o administrador) y `requested_by_role` (`PROFESSOR` o `ADMIN`). La identidad (`id_user`, `id_course`, `id_attempt`) se lee igual que en el cierre y, rota, va al DLT.

**Dónde vive.** `ChallengeEventsInboundHandler` lee el evento (`ChallengeClosurePayloadReader.readReversal`) y llama a `ChallengeResolutionService.reverseSettledAttempt`; `ChallengeAttemptReverser` aplica la reversión con la cuenta ya bloqueada. Todo corre detrás de `app.challenges.resolver.enabled`, sin flag nuevo.

**Rechazos antes de tocar la base.** El lector detecta, en este orden, el primero que falle: `UNAUTHORIZED_ACTOR` (`requested_by` no es un UUID, o el rol no es exacto `PROFESSOR` o `ADMIN`), `REASON_REQUIRED` (ausente, no es texto o en blanco), `REASON_TOO_LONG` (más de 100 caracteres) y `REVERSAL_DATA_MISMATCH` (un campo inválido del cierre: `challenge_type`, `result.status`, `resources`, `resources.coins` o `resources.active_item`). Se registra la idempotencia en una transacción propia y se publica `LIQUIDATION_REVERSAL_REJECTED`, sin reintentos ni DLT. Con un campo inválido queda además una línea de auditoría `LIQUIDATION_REVERSAL_REJECTED` con los nombres de campo, nunca los valores. `INVALID_PAYLOAD` no se usa en la reversión.

**Flujo (una transacción, READ COMMITTED).**
1. Idempotencia por `event_id` (`CHALLENGE_REVERSED`); un repetido se descarta.
2. Bloqueo de la cuenta: inexistente o inactiva dan `ACCOUNT_NOT_FOUND` o `ACCOUNT_INACTIVE`.
3. Lectura del cierre en `challenge_settlements` (`FOR SHARE`): sin fila, o cerrado como anulación, es `ATTEMPT_NOT_SETTLED`.
4. Se compara lo que Motor repite contra lo asentado, **ignorando `reason`, `requested_by` y `requested_by_role`**: el tipo y el veredicto contra la fila del cierre, el monto de monedas contra el `CHALLENGE_CREDIT` del intento (solo un `NORMAL` aprobado acredita) y los ítems gastados contra `active_item`: es una inclusión y no una igualdad, cada carga que el registro dice que se gastó tiene que estar listada, pero Motor puede listar de más (un escudo listado no siempre se gasta). Si no coincide, `REVERSAL_DATA_MISMATCH`. Accounting no calcula ningún monto.
5. Se juntan los tres asientos del intento: las acreditaciones de monedas, el estado neto de vida y las cargas gastadas. Si alguna carga ya volvió, `ATTEMPT_ALREADY_REVERSED`. Si no hay nada, `NOTHING_TO_REVERSE`.
6. Se revierte, en este orden: monedas, vida e ítems.
7. Se publica `LIQUIDATION_REVERSED` en el outbox, en la misma transacción.
Cualquier rechazo de los pasos 2 a 6 revierte la transacción entera, incluida la idempotencia, y se publica `LIQUIDATION_REVERSAL_REJECTED` en otra transacción, igual que `LIQUIDATION_REJECTED`.

**Monedas.** `LedgerReversalService.reverseChallengeTransactions` revierte el neto del intento: inserta un `COINS_REVERSAL` por cada asiento de acreditación, el `CHALLENGE_CREDIT` y cada ajuste de una rectificación (`reversion_of_id` apunta al asiento; `uq_coins_ledgers_reversion_of` garantiza una sola reversión por asiento). La guarda de reservados se evalúa una sola vez contra el neto, antes de escribir el primero; ver 4.b.b.g. Una reversión que dejaría `totalBalance` por debajo de `reservedBalance` se rechaza con `REVERSAL_BLOCKED_BY_PENDING_HOLDS`, sin reenvío (misma regla del 2026-09-24, PR #14): Motor lo deja `REJECTED` y queda para revisión manual, el profesor puede volver a pedirlo. Sin reservas pendientes puede dejar `totalBalance` negativo.

**Vida: un tope duro que las monedas no tienen.** `LifeReversalService.reverseAttemptEntry` inserta un `LIFE_REVERSAL` enlazado al original; si el estado guardado dice que ganó una vida pero no hay crédito de 1 (solo estados anteriores al 2026-11-08), `reverseAttemptLife` inserta uno sin original, vinculado al intento por `source_reference_id`. Una recuperación `LIVES` en el máximo ya no entra acá: no ganó vida.
- *Pérdida (`CHALLENGE_DEDUCT`).* Devuelve `max(0, min(1, maxLives − currentLives))` vidas: **nunca deja `currentLives` por encima del máximo de PAR-12** (decisión de Flor, 2026-10-21), aunque el asiento sea una corrección, así que en el máximo el asiento vale 0. `totalLivesLost` baja 1 siempre, para el desempate del ranking. A diferencia de `COINS_REVERSAL`, que compensa el total, aquí el asiento se trunca porque las vidas tienen un tope duro (PAR-12) y las monedas no. La PR #344 había dejado la cantidad como el opuesto exacto del original; esta reversión la corrigió.
- *Recuperación (`CHALLENGE_RECOVERY_CREDIT`).* Quita 1 vida entera. Si `currentLives − 1` quedaría por debajo de `reservedLives` (o de 0) se rechaza con `REVERSAL_BLOCKED_BY_PENDING_HOLDS`: el nombre no distingue holds de vidas de monedas.
- *Recuperación sin asiento (cambió el 2026-11-08, #478 y #480).* Un `LIVES` aprobado con el alumno en el máximo no deja asiento y **no gana ninguna vida**. Su reversión no quita nada: con las monedas y las cargas también vacías responde `NOTHING_TO_REVERSE`, igual que si antes se lo rectificó a desaprobado (los dos caminos terminan igual). El `LIFE_REVERSAL` sin original (`reversion_of_id` nulo, vinculado al intento por `source_reference_id`) queda solo para un estado guardado antes del cambio (una revisión con `life_recovered` en `true` y sin crédito de 1 vida). **Límite conocido:** sin backfill; lo ya rectificado o revertido antes del cambio conserva el comportamiento anterior.
- *Intento rectificado.* Se revierte el estado neto de vida (el de la última revisión de `challenge_result_revisions`), no el asiento que dejó el cierre: ver 4.b.b.g.
- `maxLives` sale de `LifeParametersProvider.prefetched`, que el handler pide antes de la transacción para todo cierre `NORMAL` (puede haber una pérdida que devolver, también en un intento aprobado que una rectificación hizo perder). Una reversión sin pérdida de vida no falla si Cursos no responde: el handler lo consulta igual, porque no lee la base, pero `prefetch` no lanza y solo `prefetched` lanza, cuando hay una pérdida que devolver.
- La conciliación de vidas sigue cuadrando: `totalLivesLost` es la suma de los `CHALLENGE_DEDUCT` y los `CHALLENGE_LOSS_ADJUSTMENT_DEBIT` menos los `CHALLENGE_LOSS_ADJUSTMENT_CREDIT` y la pérdida que deshace cada `LIFE_REVERSAL` (1 por reversión, aunque su asiento valga 0); `currentLives`, la suma de las cantidades. `LifeMovementReversedPayload.quantity` es el cambio efectivo, con signo.

**Ítems.** `InventoryChargeRestoreService` devuelve una carga por cada ítem cuya carga gastó el intento según el registro `inventory_item_transitions` (filas `RESOLVED` con `charge_spent`). Cada una queda como una fila `CHARGE_RESTORED` con `charge_spent = 0` (la fila original no se toca) y la clave única (`item_id`, `challenge_id`, `transition_type` y `COALESCE(result_revision, 0)`) impide devolverla dos veces. Un ítem `CONSUMED` vuelve a `AVAILABLE` y olvida el intento que lo consumió; uno `AVAILABLE`, `EQUIPPED` o `RESERVED` por otro intento conserva su estado. Un ítem `REVOKED` (D10) no recupera la carga; las monedas y la vida del intento se revierten igual. Devolver un ítem o una carga **no publica ningún evento** (D9): queda en el marco de Accounting y el front lo muestra. La conciliación de cargas de un ítem pasa a ser `max_charges − remaining_uses = SUM(charge_spent) − cantidad de filas CHARGE_RESTORED`, y con rectificaciones, `SUM(charge_spent)` incluye los `RECTIFICATION_SPENT` y se resta también cada `RECTIFICATION_RESTORED` (4.b.b.g).

**Actor (D1).** Motor manda el id del profesor y su rol. `ActorRole` suma `PROFESSOR`; esto cambia la regla "solo un ADMIN puede pedir una reversión" y reemplaza, para este camino, la decisión del 2026-09-28 (PR #30). El pedido directo de monedas sigue siendo solo de ADMIN (`reverseTransaction`). Accounting no puede verificar que el id sea de un profesor: confía en Motor, con el mismo criterio que R10 (4.b.b.b).

**Auditoría.** `COINS_REVERSAL` (la existente), `LIFE_REVERSAL` y `ITEM_CHARGE_RESTORED` con el actor (`requested_by` y su rol), sin el motivo; y `LIQUIDATION_REVERSED` o `LIQUIDATION_REVERSAL_REJECTED` con el productor de Motor como actor. Métrica: `accounting.challenges.liquidation` con `result=reversed` o `result=reversal_rejected` y el motivo en `reason`.

**Respuestas (D5).** En `accounting.events`, con `correlation_id` = `event_id` del `CHALLENGE_REVERSED` recibido, key `student_id:course_id` y el mismo patrón que `LIQUIDATION_APPLIED` / `LIQUIDATION_REJECTED` (`ChallengeLiquidationReporter`). El motivo de `LIQUIDATION_REVERSAL_REJECTED` mide 64 caracteres o menos, como los de `LIQUIDATION_REJECTED` (Motor lo guarda en un `VARCHAR(64)`; `LiquidationRejectionReasonsLengthTest`).

| Motivo | Cuándo sale |
|---|---|
| `REVERSAL_BLOCKED_BY_PENDING_HOLDS` | Quitar monedas dejaría `totalBalance` por debajo de `reservedBalance`, o quitar la vida de una recuperación dejaría `currentLives` por debajo de `reservedLives` o de 0. |
| `REVERSAL_DATA_MISMATCH` | Lo que repite Motor no coincide con lo asentado (tipo, veredicto, monto, ítems), o un campo del cierre es inválido. |
| `NOTHING_TO_REVERSE` | El intento no tiene asientos ni ítems gastados. |
| `ATTEMPT_NOT_SETTLED` | El intento no tiene un cierre liquidado: no existe o se anuló. |
| `ATTEMPT_ALREADY_REVERSED` | El intento ya se revirtió. |
| `REASON_REQUIRED` | `reason` ausente, no es texto o está en blanco. |
| `REASON_TOO_LONG` | `reason` supera los 100 caracteres de la columna de los dos ledgers. Se rechaza y no se trunca, porque se perdería texto de una auditoría. |
| `UNAUTHORIZED_ACTOR` | `requested_by` no es un UUID, o `requested_by_role` no es `PROFESSOR` ni `ADMIN`. |
| `ACCOUNT_NOT_FOUND` / `ACCOUNT_INACTIVE` | Igual que en `LIQUIDATION_REJECTED`. |
| `TECHNICAL_FAILURE` | La reversión falló por algo técnico (la base, Cursos o el Gateway sin responder) y agotó los reintentos del consumidor. No se escribió nada. Sale antes de mandar el mensaje a `challenges.events.DLT` (`DeadLetterMetricsRecoverer` → `InboundEventDispatcher.onRetriesExhausted` → `ChallengeEventsInboundHandler`), nunca en el primer fallo ni con un mensaje mal formado, y registra la idempotencia de ese `event_id`. |

**Límites conocidos.**
- `TECHNICAL_FAILURE`: como el `event_id` queda registrado, reprocesar ese mensaje desde el DLT se descarta; el camino es que el profesor pida una reversión nueva. Si la falla original fue la base, la respuesta también falla: el mensaje no va al DLT y el consumidor lo vuelve a entregar, con sus reintentos, hasta que la respuesta quede guardada.
- Sin backfill (D8): un intento cerrado antes de `challenge_settlements` no tiene fila y se responde `ATTEMPT_NOT_SETTLED`; uno liquidado antes de `inventory_item_transitions` no devuelve cargas.
- Accounting no verifica que `requested_by` sea un profesor ni que el intento sea del alumno: lo valida Motor.
- Motor deja pasar hasta 512 caracteres de `reason` (`attempt_reversal.reason VARCHAR(512)`); Flor le pidió limitarlos a 100. Mientras no lo haga, uno más largo se rechaza con `REASON_TOO_LONG`.
- Una reversión de una recuperación con `currentLives` en 0 y sin holds se rechaza con `REVERSAL_BLOCKED_BY_PENDING_HOLDS` aunque no haya ningún hold: la columna no admite vidas negativas.
- Si lo único que gastó el intento son cargas de ítems `REVOKED` (y no hay monedas ni vida), no vuelve nada y se responde `NOTHING_TO_REVERSE`; con monedas o vida, esas se revierten y la carga del revocado no vuelve.
- Si un ADMIN ya revirtió el crédito de monedas por el canal directo (apagado), el pedido de `CHALLENGE_REVERSED` se rechaza con `ATTEMPT_ALREADY_REVERSED` entero y la vida y las cargas no se pueden devolver por este camino.
- Si Cursos no responde cuando el handler pide el PAR-12 (para un cierre `NORMAL`), es un fallo técnico: reintentos y, al agotarlos, `LIQUIDATION_REVERSAL_REJECTED` con `TECHNICAL_FAILURE` y el DLT (ver la tabla de motivos).

## **<mark>4.c COMPRAS Y SUBASTAS CON MERCADO</mark>** 

El débito de monedas debido a una operación del estudiante en Mercado se realiza de dos formas: 

|**COMPRA DIRECTA**|**SUBASTA (puja por los productos)**|
|---|---|
|Precio fijo, predefinido|Precio variable, depende de la interacción<br>entre las pujas de los estudiantes|



|Un único hold que va a commit o release|Puede haber varios holds "vivos" al mismo<br>tiempo: un mismo alumno puede pujar en<br>varias subastas a la vez. Accounting<br>garantiza que la suma de todos los holds<br>PENDINGde una cuenta nunca supere su<br>saldo disponible|
|---|---|
|La confirmación de la transacción es<br>inmediata si hay stock. Si no hay, vuelve el<br>saldo, sin costo.|La<br>transacción<br>tiene<br>una<br>duración<br>predefinida por Mercado; cuando termina<br>ese tiempo, las reservas de los perdedores<br>se liberan; se debitan las monedas del<br>ganador.<br>PARTICULARIDAD: se puede incrementar<br>la apuesta (por ende, la reserva) durante<br>ese tiempo.|



### **4.b.b.g Rectificación de la nota de un intento ya liquidado — CHALLENGE_RESULT_RECTIFIED** (2026-10-22; vida, escudo y cargas, 2026-10-23)

Pedido de Motor (G09, HU53 y HU54, tpi-accounting#372). Cuando un profesor corrige la nota de un intento que ya estaba cerrado, Motor recalcula sobre el mismo intento y publica `CHALLENGE_RESULT_RECTIFIED` en `challenges.events`. No reenvía `CHALLENGE_COMPLETED` ni cambia el estado académico: avisa cuántas monedas vale el intento ahora. Accounting ajusta las **monedas** (primera etapa, PR #378) y, cuando el veredicto cambia, también la **vida en juego**, el **escudo** que el intento reservó y la **vida de una recuperación `LIVES`** (segunda etapa). El flag `app.challenges.rectification.enabled` queda en `true` por defecto, como el resto del flujo de desafíos (decisión 2026-10-24; Motor hace lo mismo). Motor lo publica desde su `develop` (PR tpi-engine-challenge#345, mergeada el 2026-10-24). El acuerdo con Motor se hizo en tpi-accounting#372 y los eventos y sus payloads están en `docs/contracts/accounting-service.asyncapi.yaml`.

**Qué lee Accounting.** `id_user`, `id_course` e `id_attempt` (la identidad: si está rota va al DLT sin reintentos), `result_revision` (entero de 1 o más; no se compara con el cierre, que no se registra como revisión), `status` (exactamente `APPROVED` o `DISAPPROVE`) y `target_coins` (de 0 a 9999999999.99 con hasta 2 decimales; para un `DISAPPROVE` solo vale 0). Lo demás se ignora, incluida la XP (`target_experience`, `experience_delta`) y el texto libre; Motor no manda `active_item` ni `subtract_live`, ni Accounting los necesita. Un campo inválido no va al DLT: se rechaza con `LIQUIDATION_ADJUSTMENT_REJECTED` y `INVALID_PAYLOAD`, con `invalid_fields` en el orden `result_revision`, `status`, `target_coins`, antes de tocar la base. La clave Kafka que usa Motor es `id_user`, como `CHALLENGE_COMPLETED` y `CHALLENGE_REVERSED`, así que el cierre, la rectificación y la reversión de un alumno llegan en orden. Un `result_revision = 1` sin revisiones previas se procesa como una rectificación normal; Motor manda la primera rectificación como la 2.

**Regla de negocio.** Las monedas de un intento son 0 o el monto fijo del desafío, y la vida y el escudo se resuelven también por el veredicto (`costsLife` se evalúa una sola vez al cierre). Accounting solo actúa cuando el veredicto cambia (aprobado ↔ desaprobado). Lo compara con el veredicto que ya tiene aplicado (el del cierre original o el de la última revisión), nunca con el `previous_status` de Motor: así un evento perdido o desordenado se corrige solo. Todo en una transacción, en este orden: **monedas, vida y escudo, cargas**.
- Veredicto distinto, monedas: `delta = target_coins − lo ya acreditado al intento` (el `CHALLENGE_CREDIT` más los ajustes anteriores, sin contar las reversiones). Si el delta no es 0 se asienta un `CHALLENGE_ADJUSTMENT_CREDIT` (positivo, sale en `BALANCE_CREDITED`) o un `CHALLENGE_ADJUSTMENT_DEBIT` (negativo, sale en `BALANCE_DEBITED`).
- Mismo veredicto: se descarta. No se asienta nada, se registra la revisión con `applied_coins = 0` (arrastrando el estado de vida y escudo) y se responde `LIQUIDATION_ADJUSTED` con todos los deltas en 0, aunque `target_coins` difiera de lo acreditado.
- Un cierre original de tipo `LIVES` no acredita monedas: el delta de monedas es siempre 0. Un cierre de tipo `LLM` tampoco acredita monedas nunca, sea cual sea el monto (decisión 2026-10-13, ver `ChallengeAttemptSettler`). En los dos casos se registra la revisión y el delta de monedas es 0.
- Un débito de monedas puede dejar `totalBalance` negativo (monedas ya gastadas), salvo que quede por debajo de `reservedBalance`: ahí se rechaza con `ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS`, sin escribir nada y sin tocar los holds, igual que una `COINS_REVERSAL` (decisión 2026-09-24). **Límite conocido (2026-11-19, tpi-engine-challenge#572):** el bloqueo es transitorio, pero la rectificación no se reintenta: queda registrada en el motor y la resuelve un operador. A diferencia de la reversión, el profesor no puede volver a pedirla. El único camino es otra revisión de nota del mismo intento, con la `result_revision` siguiente y el total que vale el intento (no una diferencia). Tratarlo como `ATTEMPT_NOT_SETTLED` (Motor republica con un `event_id` nuevo) exigiría que Accounting avise cuando los holds se resuelven: una tabla de rectificaciones bloqueadas, ganchos en confirmar y liberar holds y un evento nuevo. Queda fuera de esta etapa.

**Vida y escudo (segunda etapa).** Los resuelve `ChallengeLifeShieldAdjuster`, con el estado destino que sale del veredicto nuevo con las reglas de un cierre normal, comparado con el estado que el intento tiene hoy (`AttemptState`: `lifeLost`, `shieldSpent`, `lifeRecovered`). Ese estado lo guarda cada fila de `challenge_result_revisions`; antes de la primera revisión se deduce del cierre y de los ledgers: `lifeLost` si el último asiento de la familia de pérdida es un débito, `shieldSpent` si un escudo del intento tiene una carga gastada, y `lifeRecovered` si el cierre fue un `LIVES` aprobado, **haya dejado asiento o no** (en el máximo no lo deja, y la rectificación a desaprobado igual descuenta una vida).
- Solo hay vida en juego si existió un `life_hold` del intento, en cualquier estado (no se crea ninguno). Sin hold, o en un `LLM`, no se mueve vida ni escudo.
- *Aprobado → desaprobado, con vida en juego.* Si el intento reservó un escudo (se detecta por su efecto `ABSORB_FAILURE`, nunca por `item_type`) que se puede gastar, se gasta una carga y la vida se conserva, sin asiento de vida. Si no, se pierde una vida: `CHALLENGE_LOSS_ADJUSTMENT_DEBIT`, `currentLives` baja 1 y `totalLivesLost` sube 1; si la cuenta está en 0 vidas el asiento vale 0 y `totalLivesLost` sube igual. Si quitar la vida dejaría `currentLives` por debajo de `reservedLives`, se rechaza con `ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS` (y se revierte todo, también las monedas). La pérdida de la vida nunca rechaza por falta de vidas: con 0 vidas el asiento vale 0.
- *Desaprobado → aprobado.* Si el escudo había gastado una carga por este intento (la del cierre o la de una rectificación), se devuelve: un ítem `CONSUMED` vuelve a `AVAILABLE`, uno `REVOKED` no la recupera. Si el intento había perdido una vida, vuelve **truncada en el máximo de PAR-12 y en lo que quitó la pérdida** (decisión de Flor, 2026-10-21; puede valer 0, por ejemplo si la pérdida se asentó con la cuenta en 0 vidas) con `CHALLENGE_LOSS_ADJUSTMENT_CREDIT`, y `totalLivesLost` baja 1 igual, como en la reversión. Excepción a "`totalLivesLost` nunca baja", junto con `CHALLENGE_REVERSED`.
- *Intentos `LIVES`.* No tienen monedas ni escudo. Aprobado → desaprobado quita la vida de la recuperación solo si la ganó, es decir, si el ledger la acreditó (`CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT`, siempre −1, sin tocar `totalLivesLost`), con la misma guarda de `reservedLives` (`ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS`) y, si la cuenta no tiene vidas, el rechazo `NO_LIFE_TO_TAKE`, que no involucra ningún hold. Un aprobado en el máximo (`RECOVERY_AT_MAXIMUM`) no ganó vida: pasarlo a desaprobado no escribe asiento, el delta es 0 y el motivo `RECOVERY_FAILED` con neto 0 (el −1 con ese motivo, #480, ya no ocurre). Desaprobado → aprobado acredita una vida truncada en el máximo (`CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT`, 0 o +1) y solo cuenta como ganada si el crédito fue +1; con 0 se escribe el asiento y el motivo es `RECOVERY_AT_MAXIMUM`. Borde: aprobado en el máximo → desaprobado → aprobado con el alumno ya bajo el máximo gana la vida. **Límite conocido (2026-11-08):** sin backfill, lo ya rectificado antes conserva su estado.
- *Reglas provisorias, aisladas en un método cada una:* un escudo es gastable si no está `REVOKED`, tiene cargas y está `AVAILABLE`, `EQUIPPED` o `RESERVED` por otro intento (decisión del 2026-11-05: un escudo con cargas siempre salva la vida y cada carga salva una sola; con cargas de sobra sigue reservado, y la última lo saca de esa reserva, así que ese intento sigue sin él); con 0 vidas el asiento vale 0 y la pérdida cuenta igual; los ítems que no son escudo no cambian, tampoco un boost `CONSUME_ON_PASS_ONLY` (decisión 2026-11-01, tpi-accounting#148: una rectificación no gasta ni devuelve su carga, igual que Motor, que no vuelve a consumir ítems al rectificar; la #430, que lo seguía, se cerró sin implementar el 2026-11-02 y queda como pendiente fuera de GitHub).
- *Qué escudo.* El que el intento reservó, sin mirar si Motor lo listó en `active_item`. La reserva toma como máximo un ítem por efecto (regla del 2026-10-18), así que hay a lo sumo uno, y es el que Motor lista (Motor lo confirmó). Si un escudo reservado quedara sin listar (un error de Motor), una rectificación de aprobado a desaprobado le gastaría una carga que el cierre no gastó.
- *Cursos.* El máximo de PAR-12 solo hace falta cuando hay una vida que dar. El handler pide `prefetch` antes de la transacción solo cuando `status = APPROVED` (incluido `LIVES`); `prefetch` no lanza si Cursos falla y solo `prefetched`, adentro, lanza `LifeParametersUnavailableException` si hay una vida que dar (reintentos y DLT, sin `LIQUIDATION_ADJUSTMENT_REJECTED`). Una rectificación a desaprobado nunca lo pide.

**Asientos de vidas nuevos** (`lives_ledgers`, migración `V20261023200100`). Son cuatro y no dos porque la conciliación de `totalLivesLost` tiene que saber si un asiento mueve ese contador y con `quantity = 0` la cantidad no lo dice. `CHALLENGE_LOSS_ADJUSTMENT_DEBIT` (−1 o 0) y `CHALLENGE_LOSS_ADJUSTMENT_CREDIT` (0 o +1) mueven `totalLivesLost` (+1 y −1); `CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT` (−1) y `CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT` (0 o +1) no. Salen en `LIFE_DEBITED` y `LIFE_CREDITED` con su `movement_type`; **un asiento de cantidad 0 también se escribe y se publica** (la perdida o la recuperación existe aunque el tope no deje mover nada), con el riesgo de que un consumidor muestre "ganaste una vida" sin mirar la cantidad. Ninguno es una reversión: `reversion_of_id` y el actor quedan nulos.

**Cargas del escudo** (`inventory_item_transitions`, migración `V20261023200200`). Dos tipos de transición propios, `RECTIFICATION_SPENT` y `RECTIFICATION_RESTORED`, distintos de `RESOLVED` y de `CHARGE_RESTORED`: este último significa "el intento fue revertido" y `anyChargeRestored` lo usa para rechazar una segunda reversión y una rectificación. Una rectificación puede repetirse, así que la clave única suma la revisión (`result_revision`, nulo en las filas viejas). `InventoryShieldAdjustmentService` las mueve; ver `docs/app_doc/inventory-reference.md`, 4.

**Flujo.** Se atiende en `ChallengeEventsInboundHandler`; lo orquesta `ChallengeResolutionService.rectifyResult` y lo aplica `ChallengeResultRectifier`, con la forma de la reversión: una transacción en READ COMMITTED que registra la idempotencia por `event_id`, bloquea la cuenta, exige que el intento esté liquidado (una anulación o un intento sin cierre es `ATTEMPT_NOT_SETTLED`), rechaza uno ya revertido (`ATTEMPT_ALREADY_REVERSED`: asientos de monedas, vida o cargas), compara con la última revisión, asienta monedas, vida y cargas, registra la revisión y escribe `LIQUIDATION_ADJUSTED` en el outbox al final. Un rechazo de negocio revierte todo y se publica en una transacción aparte.

**Revisión en los ledgers (#456, `V20261107153842`).** Cada asiento de ajuste, de monedas o de vidas, guarda la revisión de su rectificación en `result_revision`, como ya lo hacía `inventory_item_transitions` con las cargas. Sirve para que los movimientos de la cohorte muestren cada rectificación como una transacción propia, aunque todas compartan el `id_attempt` como referencia. No dice de qué acreditación viene el ajuste: esa trazabilidad no se pidió. Los ajustes anteriores a la migración quedan sin revisión, porque los ledgers no admiten `UPDATE`. Un `CHECK` impide la revisión en cualquier otro tipo de movimiento, y el trigger de cada ledger la copia a su tabla espejo.

**Identidad del evento y reenvíos.** El `event_id` se registra también tras un rechazo: un reenvío con ese mismo `event_id` se descarta **sin responder**. Motor reenvía con un `event_id` **nuevo** solo después de un `ATTEMPT_NOT_SETTLED`; los demás rechazos son terminales. Con el mismo `event_id` Motor solo reenvía si el evento no llegó a publicarse, y no por falta de respuesta (la respuesta sale por outbox). Una falla técnica de Accounting no registra el `event_id`: el evento se reintenta solo, con el mismo. La identidad real del ajuste es `(id_attempt, result_revision)`: un `event_id` nuevo con la misma revisión y el mismo contenido nunca duplica el movimiento, y una revisión que antes se rechazó se procesa como nueva porque el rechazo no deja la revisión registrada. Motor reenvía solo después de un `ATTEMPT_NOT_SETTLED`, cuando llega una confirmación del cierre posterior; en la práctica ese motivo sobre un cierre confirmado solo sale para una anulación (también confirma con `LIQUIDATION_APPLIED`) o un cierre anterior a `challenge_settlements`, y ahí un reenvío no lo resuelve. No hay un reenvío manual acordado.

**Revisiones.** La tabla `challenge_result_revisions` (solo INSERT, con espejo y trigger de INSERT) guarda una fila por cuenta, intento y revisión: `result_revision`, `target_coins`, `applied_coins`, `verdict`, el estado que la revisión deja (`life_lost`, `shield_spent`, `life_recovered`) y el `event_id`. La última es la de mayor número; no se exige que sean consecutivas. Las filas de la etapa 1 (solo monedas) quedaron con los tres campos de estado en falso, sin backfill, porque la etapa 1 no los guardaba: se asume que no hay ninguna fuera de desarrollo (decisión 2026-10-24, la plataforma nunca estuvo en producción); si las hubiera, el estado habría que derivarlo del cierre antes de prender la rectificación. La misma revisión con el mismo veredicto y total es un reenvío (`LIQUIDATION_ADJUSTED` sin movimiento y sin fila nueva); con otro veredicto o total, `REVISION_CONFLICT`; una menor, `STALE_REVISION`.

**Respuestas** (en `accounting.events`, `correlation_id` = `event_id` de la rectificación, key `student_id:course_id`). `LIQUIDATION_ADJUSTED`: `student_id`, `course_id`, `attempt_id`, `result_revision`, `coins_delta` (con signo), `coins_total` (lo acreditado al intento después del ajuste) y `life_delta` (el cambio real de `currentLives`, con signo; 0 si no se movió). **No informa nada de ítems ni de cargas a Motor**: el movimiento del escudo queda en la auditoría (`chargesDelta`) y en las transiciones. `LIQUIDATION_ADJUSTMENT_REJECTED`: los mismos ids, `result_revision` si se pudo leer y `reason`, uno de 10 motivos de 64 caracteres o menos (`TECHNICAL_FAILURE`, desde el 2026-11-19: la rectificación agotó los reintentos por una falla técnica; no registra el `event_id` y Motor reenvía con uno nuevo y la misma `result_revision`): `ACCOUNT_NOT_FOUND`, `ACCOUNT_INACTIVE`, `ATTEMPT_NOT_SETTLED`, `ATTEMPT_ALREADY_REVERSED`, `ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS` (también para las vidas reservadas), `NO_LIFE_TO_TAKE` (quitar la vida de una recuperación a una cuenta sin vidas), `REVISION_CONFLICT`, `STALE_REVISION` e `INVALID_PAYLOAD` (con `invalid_fields`).

**`never_lost_a_life` (#284, decisión 2026-10-24).** Es `true` exactamente cuando `totalLivesLost` es 0 después del asiento, y viaja en `LIFE_CREDITED`, `LIFE_DEBITED` y `LIFE_MOVEMENT_REVERSED`. Como Notificaciones tiene que enterarse cada vez que cambia, todo movimiento que sube o baja `totalLivesLost` publica un evento que lo trae: la pérdida del cierre (`CHALLENGE_DEDUCT`) y la de una rectificación (`CHALLENGE_LOSS_ADJUSTMENT_DEBIT`) lo dejan en `false`; la devolución de una rectificación a aprobado (`CHALLENGE_LOSS_ADJUSTMENT_CREDIT`) y la reversión de una pérdida (`LIFE_REVERSAL`) pueden devolverlo a `true`. Un ajuste de recuperación `LIVES` no toca el contador, así que el valor no cambia.

**Auditoría y métricas.** La línea de `LIQUIDATION_ADJUSTED` lleva `coinsDelta`, `coinsTotal`, `lifeDelta` y `chargesDelta`, nunca texto libre de Motor. Métrica `accounting.challenges.liquidation` con `result=adjusted` o `adjustment_rejected`; cada asiento de vida suma a `accounting.lives.movements` por su `movement_type`.

**Reversión de un intento rectificado.** `CHALLENGE_REVERSED` revierte el **neto** del intento, no el cierre original. Monedas: un `COINS_REVERSAL` por cada asiento de acreditación (el crédito original y cada ajuste, porque `reversion_of_id` es único), con la guarda de reservados evaluada una sola vez contra el neto y antes de escribir el primero. Vida: según el estado actual del intento (el de la última revisión, no el que dejó el cierre). Si el intento hoy le cuesta una vida, se revierte el último asiento de la familia de pérdida (el `CHALLENGE_DEDUCT` o el último ajuste a desaprobado), truncado en el máximo y con `totalLivesLost` −1; si hoy cuenta como una vida ganada (el ledger la acreditó), se quita una vida entera. Una recuperación aprobada en el máximo no ganó vida y no se revierte (`NOTHING_TO_REVERSE` si no hay monedas ni cargas; decisión 2026-11-08). El `LIFE_REVERSAL` **sin original** (`reversion_of_id` nulo, vinculado al intento por `source_reference_id`, con un índice único funcional como segunda defensa de "una reversión por intento", y su `LIFE_MOVEMENT_REVERSED` sin `reversion_of_id`) queda solo para estados guardados antes de ese cambio. Cargas: las netas que el intento gastó (el cierre y las rectificaciones a desaprobado, menos las devoluciones de las rectificaciones a aprobado), con una fila `CHARGE_RESTORED` por ítem. Lo que Motor repite (el cierre original) se compara con el crédito original de monedas y con las cargas que gastó el **cierre**, no con el neto. Un neto de 0 con asientos existentes igual se revierte: no es `NOTHING_TO_REVERSE`. Un intento sin monedas, sin vida en juego y sin cargas gastadas sí lo es. Un intento revertido no admite rectificación. No se reutilizan los asientos de la reversión para rectificar: se revierte una sola vez y una rectificación puede repetirse.

**Conciliación.** La de vidas cuenta la pérdida (`totalLivesLost`) como los `CHALLENGE_DEDUCT` y los `CHALLENGE_LOSS_ADJUSTMENT_DEBIT`, menos los `CHALLENGE_LOSS_ADJUSTMENT_CREDIT` y las reversiones de una pérdida (1 por cada una, aunque el asiento valga 0); los ajustes de recuperación no mueven ese contador y `currentLives` sigue siendo la suma de las cantidades. La de cargas de un ítem es `max_charges − remaining_uses = SUM(charge_spent) − (CHARGE_RESTORED + RECTIFICATION_RESTORED)`, con `charge_spent = 1` en `RESOLVED` y en `RECTIFICATION_SPENT`. Solo diagnostican, nunca corrigen.

**Activación y riesgos.** El flag `app.challenges.rectification.enabled` queda prendido por defecto (decisión 2026-10-24). Motor empezó a publicar antes de mergear (2026-10-23, en su rama y entorno de prueba; la PR #345 entró a su `develop` el 2026-10-24), así que el orden de abajo no se siguió al pie de la letra: lo que Motor publique con el flag apagado va al DLT con `HANDLER_DISABLED` (MSG-06) y se reprocesa a mano al prenderlo. Orden de merge acordado (2026-10-24): esta etapa se mergea después de que entre tpi-engine-challenge#345 a su `develop`. Orden acordado con Motor: (1) Accounting mergea la primera etapa y después la segunda; (2) Motor despliega el consumo de las dos respuestas, el publicador de `attempt_result_propagation` y el bloqueo de la reversión de un intento con una rectificación aplicada; (3) Accounting prende el flag y avisa en #372; (4) Motor prende la publicación y se emiten las propagaciones retenidas; (5) Motor levanta el bloqueo de la reversión. Motor publica una rectificación solo cuando ya registró el `LIQUIDATION_APPLIED` del cierre, por eso `ATTEMPT_NOT_SETTLED` casi no ocurre. Riesgos: (a) con el flag apagado los eventos no se pierden: quedan en `challenges.events.DLT` con `HANDLER_DISABLED` hasta reprocesarlos a mano. Roadmap también va a consumirlo (XP, tpi-roadmap#307): si lo consume antes de que se prenda el flag, Roadmap da XP y Accounting no mueve monedas hasta el reproceso; la salida es que Motor retenga la publicación o que se reprocese el DLT. (b) Si alguien reservara más de un ítem por efecto fuera de la regla del 2026-10-18, Motor listaría un solo escudo y Accounting podría gastar la carga de otro. (c) Un asiento de vida de cantidad 0 sale en `LIFE_CREDITED` o `LIFE_DEBITED`: un consumidor que muestre «ganaste una vida» sin mirar la cantidad lo mostraría sin que haya habido cambio (aviso a Notifications pendiente). (d) Motor debe aceptar que la reversión de un `LIVES` aprobado sin asiento ahora quita una vida: antes respondía «nada que revertir».

**Qué no hace.** No hay endpoint HTTP. Las preguntas de negocio que siguen abiertas con el PO (si una nota debe poder rectificarse en cada caso, y las reglas provisorias de arriba) no están decididas acá. La regla "un `CHALLENGE_CREDIT` por intento" sigue valiendo para el cierre; los ajustes usan otro tipo de movimiento y no tocan `uq_coins_ledgers_challenge_credit`.

#### **Numeración de `result_revision` entre Accounting y Motor**

Accounting y Motor numeran distinto el cierre inicial de un intento. Ninguno de los dos cambia: se correlacionan así.

| Momento del intento | Motor (revisión académica) | Accounting (`result_revision`) |
|---|---|---|
| Cierre inicial | 1 | 0 |
| Primera rectificación | 2 | 2 |
| Rectificaciones siguientes | 3, 4, … | 3, 4, … |

- Accounting guarda `result_revision = 0` en el cierre inicial. En una rectificación guarda la revisión que manda Motor, sin convertirla.
- Motor traduce de su lado: el 0 de Accounting es su revisión 1 y cualquier otro valor coincide (`AccountingRevisionCorrelation`, `develop` de Motor, verificado el 2026-11-12).
- Accounting no renumera: Motor espera 0 para el cierre inicial y cambiarlo rompería la correlación.
- **Accounting acepta una revisión de 1 o más y no valida nada más** (el comando, `ChallengeResultRevisionEntity`, el `CHECK` de la tabla y el AsyncAPI piden `>= 1`). Que Motor no mande 1 en una rectificación es una convención suya, no una regla de Accounting, y «primera rectificación = 2» es lo que hace Motor hoy, no un contrato publicado. Un 1 que llegara se guardaría como cualquier otra revisión.
- La identidad de un ajuste es `(id_attempt, result_revision)`.
- `outcome_version` es otra cosa y no se correlaciona con ninguna revisión de Motor: vale 1 en el cierre inicial y crece con cada revisión aplicada (también con el mismo veredicto) y con cada reversión. Un reenvío no la mueve. Queda `null` si la base histórica del intento es ambigua.

### **4.b.b.h Desglose económico por intento — GET .../economic-outcome** (2026-11-12, #496)

`GET ${app.api.private-path}/courses/{courseId}/accounts/{studentId}/challenges/{attemptId}/economic-outcome` devuelve en una sola respuesta lo que el intento hizo a las vidas, las monedas y los ítems, más el estado actual de la cuenta. Lo pide Motor. `life-outcome` no cambia. Misma autorización (token de servicio con `accounting.account.read`, o `ADMIN`) y mismo flag (`app.challenges.life-outcomes.enabled`). Sin scope nuevo.

**Campos.** `student_id`, `course_id`, `attempt_id`, `settlement_status`, `closure_type`, `reversed`, `outcome_version`, `result_revision`, `correlation_id` e `initial_correlation_id` salen del snapshot de vidas (`ChallengeLifeOutcomeService.readSnapshot`, la misma lectura que `life-outcome`). Después:

| Campo | Contenido | Nulo cuando |
|---|---|---|
| `attempt_effect.lives` | `status`, `net_life_delta`, `life_reason`, `initial_life_delta`, `initial_life_reason`, `last_life_delta` (mismos nombres y valores que `life-outcome`) | `status` no es `CONFIRMED` |
| `attempt_effect.coins` | `status`, `net_amount` | `status` no es `CONFIRMED` |
| `attempt_effect.items` | `status`, `entries` | `status` no es `CONFIRMED` |
| `attempt_effect.items.entries[]` | `sequence` (1..n), `occurred_at` (UTC, de `created_datetime`), `item_instance_id`, `item_name`, `item_type`, `item_effect`, `icon_shape`, `icon_variant`, `transition_type`, `charge_spent`, `remaining_uses_after`, `max_charges`, `result_revision` | `icon_*` si el ítem no los tiene; `remaining_uses_after` y `max_charges` en un ítem por tiempo; `result_revision` salvo en `RECTIFICATION_*` |
| `account_now` | `observed_at`, `current_lives`, `reserved_lives`, `max_lives`, `total_balance` | `max_lives` si Cursos no responde |

**`status` de cada bloque** (nunca un desconocido o un pendiente se convierte en 0):

| Situación | vidas | monedas | ítems |
|---|---|---|---|
| `NOT_SETTLED` sin ningún rastro | `PENDING` | `PENDING` | `PENDING` |
| Sin fila en `challenge_settlements` y con rastro (histórico) | `UNKNOWN` | `UNKNOWN` | `UNKNOWN` |
| Con fila de cierre y vidas verificables | `CONFIRMED` | `CONFIRMED` | `CONFIRMED` |
| Con fila de cierre y vidas no verificables (`UNKNOWN`) | `UNKNOWN` | `CONFIRMED` | `CONFIRMED` |
| Anulado (`ABORTED`) con fila de cierre: sin efecto económico, confirmado | `CONFIRMED` | `CONFIRMED` en 0 | `CONFIRMED` y vacío |
| Cierre anterior a `app.challenges.items-evidence-since` (ver «Ítems») | según el snapshot | según el snapshot | `UNKNOWN` |
| Un `COINS_REVERSAL` del intento y el snapshot no es una reversión de Motor con su fila de outcome (reversión directa de un ADMIN, o histórico sin fila; ver «Monedas») | según el snapshot | `UNKNOWN` | según el cierre |

Con `PENDING` y `UNKNOWN` los valores del bloque van en `null`. Un 0 confirmado (por ejemplo un `LLM` aprobado o un desaprobado con escudo) es `CONFIRMED` con 0.

**Monedas.** `net_amount` es la suma de los asientos de `coins_ledgers` de la cuenta con `source_reference_id = attemptId` y tipo `CHALLENGE_CREDIT`, `CHALLENGE_ADJUSTMENT_CREDIT` y `CHALLENGE_ADJUSTMENT_DEBIT`, más los `COINS_REVERSAL` cuyo `reversion_of_id` apunta a uno de esos asientos (la reversión copia el `source_reference_id` del original, `LedgerReversalServiceImpl.compensate`; atarla al `reversion_of_id` evita que se cuele una ajena). Por eso un intento revertido suma 0 y nada se cuenta dos veces. `findChallengeAcreditations` no se toca.

**Reversión directa de monedas (`COIN_LEDGER_REVERSAL_REQUESTED`).** Es el canal de un ADMIN, apagado por defecto (`app.coins.reversal-handler.enabled=false`). Escribe el `COINS_REVERSAL` y mueve el saldo, pero no toca `challenge_life_outcomes`: no cambia `result_revision`, `correlation_id`, `outcome_version` ni `reversed`. Por eso el par de la raíz no alcanza para identificar ese cambio. La respuesta lo declara: si el intento tiene un `COINS_REVERSAL` de alguno de sus asientos y el snapshot no es una reversión de Motor con su fila de outcome (`reversed = false`, o `reversed = true` en un histórico sin fila en `challenge_life_outcomes`), `coins.status` es `UNKNOWN` y `net_amount` es `null`, para siempre. El criterio es ese y no el rol del actor: la reversión de Motor (`CHALLENGE_REVERSED`) también la puede escribir un ADMIN, y desde que existe la tabla de outcomes deja `reversed = true` y su fila en la misma transacción (`ChallengeAttemptReverser`). Con `reversed = true` y fila el neto es exacto y se informa. Sin fila (intento cerrado antes de la tabla), `reversed = true` puede venir de los dos canales, la reversión de Motor o la directa de un ADMIN, y no se distinguen: por eso las monedas son `UNKNOWN`. Vidas e ítems no cambian. Los dos caminos no se pisan: un `CHALLENGE_REVERSED` sobre un asiento ya revertido directamente se rechaza con `ATTEMPT_ALREADY_REVERSED` (`DuplicateReversalException`), y una rectificación sobre un intento con un asiento revertido también (`ChallengeResultRectifier.requireNotReversed`).

**Ítems.** `entries` son las transiciones registradas (no el estado neto) de `inventory_item_transitions` con `challenge_id = attemptId` y tipo `RESOLVED`, `CHARGE_RESTORED`, `RECTIFICATION_SPENT` y `RECTIFICATION_RESTORED`, unidas a `inventory_items`. `RESERVED` y `RELEASED` no cambian el efecto y no van; una `RESOLVED` con `charge_spent = false` (el ítem volvió a su fila) sí. Van en orden ascendente de `created_datetime` (`DATETIME(6)`), con desempate por `id`, y `sequence` numera esa posición. El `id` es un UUID, no una secuencia: si dos transiciones del mismo intento comparten el microsegundo (raro con `DATETIME(6)`), su orden relativo es estable pero no es el de inserción, y `sequence` no debe leerse como orden causal entre ellas. Para ordenar de forma causal usar `result_revision`. `occurred_at` se lee como texto UTC (`DATE_FORMAT` sobre la columna, que se escribe con `NOW(6)` en una sesión UTC), así que no depende de la zona horaria de la JVM. **Cierres anteriores al registro.** `inventory_item_transitions` se creó el 2026-10-20 (`V20261020145753`, sin backfill). Un cierre anterior pudo gastar una carga que nunca se registró, así que la presencia de la fila de cierre no prueba que el historial de ítems esté completo. Si `challenge_settlements.created_datetime` es anterior a `app.challenges.items-evidence-since` (ISO, en UTC, por defecto `2026-10-20T14:57:53`, el timestamp de esa migración), `items.status` es `UNKNOWN` y `entries` es `null`, también para un anulado. Un cierre desde ese instante, sin transiciones, es `CONFIRMED` y vacío. El valor se ajusta por ambiente al momento en que se aplicó la migración, con la variable de entorno `ITEMS_EVIDENCE_SINCE` (en cada base, el `installed_on` de `V20261020145753` en `flyway_schema_history`, leído en UTC con `SET time_zone = '+00:00'`); vacía o en blanco vale como no definida. En la plataforma llega por el `.env` del compose (que la pasa vacía por defecto) o, con Vault, por la clave `app.env`.

Para obtener el estado efectivo sin contar dos veces:

- `remaining_uses_after` es el valor inmediatamente posterior a esa transición, no el estado actual del ítem: si otro intento lo usó después, queda desactualizado. El estado actual de las cargas lo informa el inventario.
- El orden (`created_datetime` con desempate por `id`) es determinista pero no necesariamente causal ante un empate de microsegundo ni entre intentos distintos. Para ordenar rectificaciones, `result_revision`.
- Las cargas gastadas por el intento son las entradas con `charge_spent = true` menos las `CHARGE_RESTORED` y `RECTIFICATION_RESTORED` del mismo intento (la misma cuenta que `findSpentItemIds`). Es el gasto neto de este intento, no el saldo del ítem.
- `result_revision` de la entrada es la revisión de la rectificación en `RECTIFICATION_SPENT` y `RECTIFICATION_RESTORED` (siempre 1 o más) y `null` en `RESOLVED` y `CHARGE_RESTORED`.
- `item_name`, `item_type`, `item_effect`, `icon_shape` e `icon_variant` son la copia tomada en la compra (`ITEM_CONFIRMED`), no el catálogo vigente de Mercado.

**Correlación entre bloques.** No hay un contador que cubra los tres bloques y no se agrega un `snapshot_revision`. El par (`result_revision`, `correlation_id`) identifica la última operación que registró Accounting sobre el intento y vale para vidas, monedas e ítems, también cuando vidas es `UNKNOWN` (el snapshot los conserva y solo `outcome_version` queda `null`). **Tiene dos límites.** (1) *Reversión histórica:* un intento revertido sin fila en `challenge_life_outcomes` (antes de esa tabla) no guarda el `event_id` del `CHALLENGE_REVERSED`: ni los asientos ni `processed_events` lo ligan al intento. Sale `reversed = true` con `correlation_id: null` («reversión histórica, la correlación de esa operación no se conoce»); `result_revision` es la última revisión conocida (o 0) e `initial_correlation_id` sigue siendo el cierre. Nunca se devuelve la correlación de otra operación. Con un `COINS_REVERSAL` del intento, el bloque de monedas también sale `UNKNOWN` con `net_amount` `null`: sin esa fila no se sabe si la reversión fue la de Motor o una directa. (2) *Reversión directa de un ADMIN:* no mueve el par; el bloque de monedas sale `UNKNOWN` (ver «Monedas»). Hacen falta los dos porque una reversión (`CHALLENGE_REVERSED`) no es una revisión de la nota: `applyReversal` no toca `result_revision` y sí cambia `correlation_id`, y deja `reversed = true` y `settlement_status = REVERSED`. Una rectificación mueve los dos. En `NOT_SETTLED` con rastro los dos pueden ser `null`. `closure_type`, `initial_life_delta` y `outcome_version` salen del mismo snapshot que el resto, así Motor valida un cierre inicial (`initial_life_delta == net_life_delta` y `outcome_version == 1`) sin cruzar dos lecturas.

**Lectura y momento de observación.** El snapshot, la fila de cierre, las monedas, los ítems y la cuenta se leen en una sola transacción `readOnly` con `REPEATABLE_READ` (`ChallengeEconomicOutcomeReader`): una rectificación o una reversión concurrente se ve entera o no se ve, nunca mezclada. `account_now` es el estado actual de la cuenta, no un saldo al cierre, y `observed_at` es el instante de esa lectura (un `Clock`). `max_lives` es PAR-12 de Cursos (`LifeParametersProvider.forCohort`, con la caché de 60 s) y se pide **después** de cerrar esa transacción, en una capa sin transacción (`ChallengeEconomicOutcomeServiceImpl`, `NOT_SUPPORTED`): nunca con una conexión tomada y solo si la cuenta existe. Si Cursos no responde (`LifeParametersUnavailableException`), `max_lives` es `null` y el resto sale intacto. Es una consulta de servicio por el Gateway con el token de servicio: no reenvía la cookie de nadie.

**Respuestas.**

| Situación | Respuesta |
|---|---|
| Cuenta ausente o de otra organización | 404 `ACCOUNT_NOT_FOUND` (`ACCOUNTING_ACCOUNT_NOT_FOUND`), sin datos de otro tenant |
| Intento sin rastro | 200 con `NOT_SETTLED` y los tres bloques `PENDING` |
| Cursos no responde | 200 con `max_lives: null` y el resto intacto |
| `attemptId` vacío o de más de 36 caracteres | 400 `INVALID_PARAMETER` (`VALIDATION_ERROR`) |
| Base sin conexión | 503 `SERVICE_BUSY` (`SERVICE_UNAVAILABLE`, con `Retry-After: 2`): lo mismo que `life-outcome` |
| Otra falla interna | 500 `INTERNAL_ERROR`: lo mismo que `life-outcome` |
| Sin scope, rol que no es ADMIN o sin organización | 403 `ACCESS_FORBIDDEN` |
| Sin identidad | 401 `UNAUTHENTICATED` |

No se agregó ningún código de error nuevo.

**`UNKNOWN` → `CONFIRMED`.** Un `UNKNOWN` histórico no cambia solo; solo si se hace un backfill, que no está previsto. Sin fila en `challenge_settlements` los tres bloques siguen `UNKNOWN`, y con fila pero vidas ambiguas, vidas sigue `UNKNOWN`: el baseline ambiguo se guarda con `outcome_version` en `null` y las operaciones siguientes lo mantienen así.

**Límite conocido.** `challenge_settlements` (2026-10-14) es anterior a `inventory_item_transitions` (2026-10-20). Un intento cerrado entre las dos fechas tiene fila de cierre y ninguna transición: sus ítems salen `UNKNOWN` (ver «Cierres anteriores al registro»), nunca `CONFIRMED` y vacíos. No hay backfill; Accounting no tiene datos en producción.

**Lecturas por servicio.** El lector no llama a ningún repositorio: lee el cierre (`ChallengeSettlementService.findClosureDatetime`), el snapshot y su fila (`ChallengeLifeOutcomeService.readSnapshot`, `hasOutcomeRow`), las monedas (`ChallengeCoinsQueryService.sumNetAmount`, `hasReversal`) y las transiciones (`InventoryItemTransitionService.findAttemptEffectTransitions`), todos dentro de su transacción.

**Despliegue.** Sin migraciones y sin tablas nuevas. Un controller, un lector transaccional y un orquestador nuevos, y tres consultas de solo lectura (`CoinsLedgerRepository.sumChallengeNetAmount` y `existsChallengeReversal`, e `InventoryItemTransitionRepository.findAttemptEffectTransitions`), expuestas por servicios (`ChallengeCoinsQueryService` nuevo; lecturas nuevas en `ChallengeSettlementService`, `ChallengeLifeOutcomeService` e `InventoryItemTransitionService`). Una property nueva, `app.challenges.items-evidence-since`, con el mismo valor por defecto en `application.properties` y en el código (los tests tienen su propio archivo de properties): se ajusta por ambiente al momento en que se aplicó `V20261020145753`, con la variable `ITEMS_EVIDENCE_SINCE` (el compose de la plataforma la pasa; vacía rige el valor por defecto). Motor valida los nombres al revisar la PR.

**Ejemplos.** En los que siguen del primero se omite lo que no cambia de la raíz: `student_id`, `course_id`, `attempt_id`, `closure_type`, `initial_correlation_id` y `account_now`.

Desaprobado con pérdida de vida y sin monedas:

```json
{
  "student_id": "…", "course_id": "…", "attempt_id": "…",
  "settlement_status": "SETTLED", "closure_type": "COMPLETED", "reversed": false,
  "outcome_version": 1, "result_revision": 0,
  "correlation_id": "e1", "initial_correlation_id": "e1",
  "attempt_effect": {
    "lives": { "status": "CONFIRMED", "net_life_delta": -1, "life_reason": "LIFE_DEDUCTED",
               "initial_life_delta": -1, "initial_life_reason": "LIFE_DEDUCTED", "last_life_delta": -1 },
    "coins": { "status": "CONFIRMED", "net_amount": 0.00 },
    "items": { "status": "CONFIRMED", "entries": [] }
  },
  "account_now": { "observed_at": "2026-11-12T20:00:00Z", "current_lives": 2, "reserved_lives": 0,
                   "max_lives": 3, "total_balance": 120.00 }
}
```

Aprobado con vida en juego (sin pérdida) y con monedas:

```json
{ "settlement_status": "SETTLED", "outcome_version": 1, "result_revision": 0,
  "attempt_effect": {
    "lives": { "status": "CONFIRMED", "net_life_delta": 0, "life_reason": "APPROVED_NO_LIFE_CHANGE",
               "initial_life_delta": 0, "initial_life_reason": "APPROVED_NO_LIFE_CHANGE", "last_life_delta": 0 },
    "coins": { "status": "CONFIRMED", "net_amount": 12.50 },
    "items": { "status": "CONFIRMED", "entries": [] } } }
```

Desaprobado sin vida en juego (cero confirmado, no desconocido):

```json
{ "settlement_status": "SETTLED", "outcome_version": 1, "result_revision": 0,
  "attempt_effect": {
    "lives": { "status": "CONFIRMED", "net_life_delta": 0, "life_reason": "NO_LIFE_AT_STAKE",
               "initial_life_delta": 0, "initial_life_reason": "NO_LIFE_AT_STAKE", "last_life_delta": 0 },
    "coins": { "status": "CONFIRMED", "net_amount": 0.00 },
    "items": { "status": "CONFIRMED", "entries": [] } } }
```

Desaprobado con escudo gastado (la vida se conserva):

```json
{ "settlement_status": "SETTLED", "outcome_version": 1, "result_revision": 0,
  "attempt_effect": {
    "lives": { "status": "CONFIRMED", "net_life_delta": 0, "life_reason": "SHIELD_APPLIED",
               "initial_life_delta": 0, "initial_life_reason": "SHIELD_APPLIED", "last_life_delta": 0 },
    "coins": { "status": "CONFIRMED", "net_amount": 0.00 },
    "items": { "status": "CONFIRMED", "entries": [
      { "sequence": 1, "occurred_at": "2026-11-12T19:00:00Z", "item_instance_id": "…",
        "item_name": "Escudo", "item_type": "SHIELD", "item_effect": "ABSORB_FAILURE",
        "icon_shape": 1, "icon_variant": "gold", "transition_type": "RESOLVED", "charge_spent": true,
        "remaining_uses_after": 1, "max_charges": 2, "result_revision": null } ] } } }
```

Rectificado de desaprobado a aprobado (la vida perdida vuelve y las monedas se ajustan):

```json
{ "settlement_status": "RECTIFIED", "outcome_version": 2, "result_revision": 2,
  "correlation_id": "e2", "initial_correlation_id": "e1",
  "attempt_effect": {
    "lives": { "status": "CONFIRMED", "net_life_delta": 0, "life_reason": "APPROVED_NO_LIFE_CHANGE",
               "initial_life_delta": -1, "initial_life_reason": "LIFE_DEDUCTED", "last_life_delta": 1 },
    "coins": { "status": "CONFIRMED", "net_amount": 40.00 },
    "items": { "status": "CONFIRMED", "entries": [] } } }
```

Bloque de ítems de un intento con escudo gastado en el cierre y rectificado después a aprobado (el escudo recupera su carga). Son dos transiciones, en orden; la copia del ítem se omite por brevedad. La última fija `remaining_uses_after = 2`, y las cargas gastadas netas son 1 − 1 = 0:

```json
"items": { "status": "CONFIRMED", "entries": [
  { "sequence": 1, "transition_type": "RESOLVED", "charge_spent": true,
    "remaining_uses_after": 1, "max_charges": 2, "result_revision": null },
  { "sequence": 2, "transition_type": "RECTIFICATION_RESTORED", "charge_spent": false,
    "remaining_uses_after": 2, "max_charges": 2, "result_revision": 2 } ] }
```

Revertido (la vida perdida vuelve, `reversed` queda en `true` y las monedas son netas):

```json
{ "settlement_status": "REVERSED", "reversed": true, "outcome_version": 2, "result_revision": 0,
  "correlation_id": "e3", "initial_correlation_id": "e1",
  "attempt_effect": {
    "lives": { "status": "CONFIRMED", "net_life_delta": 0, "life_reason": "REVERSED",
               "initial_life_delta": -1, "initial_life_reason": "LIFE_DEDUCTED", "last_life_delta": 1 },
    "coins": { "status": "CONFIRMED", "net_amount": 0.00 },
    "items": { "status": "CONFIRMED", "entries": [] } } }
```

Si el intento revertido había sido rectificado antes, `result_revision` conserva la última revisión (por ejemplo 2) y solo cambian `correlation_id`, `outcome_version` y `reversed`: ese es el motivo del par.

Anulado (sin efecto económico, confirmado):

```json
{ "settlement_status": "ABORTED", "closure_type": "ABORTED", "outcome_version": 1, "result_revision": 0,
  "attempt_effect": {
    "lives": { "status": "CONFIRMED", "net_life_delta": 0, "life_reason": "CHALLENGE_ABORTED",
               "initial_life_delta": 0, "initial_life_reason": "CHALLENGE_ABORTED", "last_life_delta": 0 },
    "coins": { "status": "CONFIRMED", "net_amount": 0.00 },
    "items": { "status": "CONFIRMED", "entries": [] } } }
```

`NOT_SETTLED` (todo pendiente; la correlación de la raíz va en `null`):

```json
{ "settlement_status": "NOT_SETTLED", "closure_type": null, "reversed": false,
  "outcome_version": null, "result_revision": null, "correlation_id": null, "initial_correlation_id": null,
  "attempt_effect": {
    "lives": { "status": "PENDING", "net_life_delta": null, "life_reason": null,
               "initial_life_delta": null, "initial_life_reason": null, "last_life_delta": null },
    "coins": { "status": "PENDING", "net_amount": null },
    "items": { "status": "PENDING", "entries": null } } }
```

`UNKNOWN` sin fila de cierre (histórico; nunca 0):

```json
{ "settlement_status": "UNKNOWN", "closure_type": null, "reversed": false,
  "outcome_version": null, "result_revision": null, "correlation_id": null, "initial_correlation_id": null,
  "attempt_effect": {
    "lives": { "status": "UNKNOWN", "net_life_delta": null, "life_reason": null,
               "initial_life_delta": null, "initial_life_reason": null, "last_life_delta": null },
    "coins": { "status": "UNKNOWN", "net_amount": null },
    "items": { "status": "UNKNOWN", "entries": null } } }
```

`UNKNOWN` de vidas con fila de cierre (revertido sobre una base ambigua): monedas e ítems siguen `CONFIRMED`, y el par (`result_revision`, `correlation_id`) de la raíz los identifica.

```json
{ "settlement_status": "UNKNOWN", "closure_type": "COMPLETED", "reversed": true,
  "outcome_version": null, "result_revision": 2, "correlation_id": "e3", "initial_correlation_id": "e1",
  "attempt_effect": {
    "lives": { "status": "UNKNOWN", "net_life_delta": null, "life_reason": null,
               "initial_life_delta": null, "initial_life_reason": null, "last_life_delta": null },
    "coins": { "status": "CONFIRMED", "net_amount": 0.00 },
    "items": { "status": "CONFIRMED", "entries": [] } } }
```

### **<u>CASO SUBASTAS</u>** 

##### **Reglas de subasta [PDR]:** 

- El PROFESOR lanza el asset a subasta y define duración y (opcionalmente) puja mínima de entrada → **La lógica de catálogo, duraciones y precios de subastas es exclusiva del microservicio Mercado. Accounting solo valida fondos y bloquea montos contra un order_id.** 

- Al pujar, las monedas quedan bloqueadas/reservadas (no disponibles para compra directa ni otras subastas) hasta que la subasta cierre. 

- El pujador puede aumentar su oferta pero nunca retirarla ni bajarla mientras la subasta esté abierta. **Actualizado (decisión DEC-032 de Mercado, vigente desde el 2026-10-17 y revisada con Hernán; constancia escrita en tpi-market#200 el 2026-10-20):** sí puede retirarla, sin volver a ofertar en esa subasta; nunca bajarla. Alinear el texto del PRD queda del lado de Mercado. Se libera con `AUCTION_BID_WITHDRAWN` (ver `docs/propuestas/subastas-holds.md`, punto 4). Accounting ya acepta el motivo; Mercado todavía no implementó el retiro. 

- Al cierre: al ganador se le descuentan las monedas ofrecidas y recibe el asset; a los demás participantes se les liberan sus monedas bloqueadas sin costo. 

- El PROFESOR puede cancelar una subasta en curso. Al cancelarse, todas las pujas realizadas hasta ese momento se liberan íntegramente a sus dueños. 

- Si la subasta cierra sin ninguna puja, el asset queda sin asignar (no hay saldo que liberar, porque nadie pujó) —> **No nos incumbe, Accounting solo actúa ante peticiones explícitas de reserva/confirm/release.** 

Se utiliza el mismo **protocolo de reservas en dos fases** que en el caso de la reserva de vida para el desafío. 

Para realizar una transacción, en vez de debitar el saldo en un solo paso, la operación se divide en una fase de **reserva** y una fase de **resolución** , separadas en el tiempo y disparadas por eventos de negocio distintos. 

**Problema que resuelve** : En el momento en que un alumno inicia una compra o una puja, el sistema todavía no sabe si esa operación va a concretarse (puede fallar el checkout, puede aparecer otra oferta mayor en la subasta, puede vencer un plazo). Pero tampoco puede dejar esas monedas "disponibles" mientras tanto, porque eso permitiría gastarlas dos veces. Evita saldos negativos y operaciones sin saldo disponible. 

**Implementación** : el saldo de una cuenta se separa en dos partes durante una transacción: DISPONIBLE y RESERVADO. 

Hay tres tipos de movimiento para las monedas: 

1. **Hold (reserva):** al iniciar la operación, se crea un registro en estado PENDING y el monto pasa de saldo disponible a saldo reservado. El alumno ya no puede gastar esas monedas en otra cosa, pero tampoco se las debitaron, siguen siendo suyas. 

2. **Commit (confirmación):** si la operación se concreta (se entregó el ítem, o ganó la subasta), el monto se descuenta definitivamente del saldo reservado y del total, y se asienta un movimiento en el ledger contable. SOLO COMMIT ASIENTA ALGO EN EL LEDGER. 

3. **Release (liberación):** si la operación no se concreta (falla la compra, pierde la subasta, se cancela), el monto vuelve del saldo reservado al disponible, sin costo ni asiento contable. 

Para SUBASTAS, se incorpora un movimiento más: 

4. **Increase (incremento)** : cuando el mismo alumno vuelve a pujar aumentando su apuesta, Mercado envía el nuevo monto total (1º apuesta + nueva apuesta) y Accounting setea la reserva ya creada. NO SE CREA UNA NUEVA RESERVA. Se debe validar que el nuevo monto sea **estrictamente mayor** al actual del hold, para no violar requerimientos. 

El modelo de SETEAR UN NUEVO MONTO, en lugar de sumar a la reserva, mantiene la idempotencia de la operación ante reintentos: si vuelve a llegar el mismo PATCH dos veces, no duplica nada, porque no está sumando, está **seteando** . 

COMPRAS y SUBASTAS comparten el mismo SET de OPERACIONES: createHold , confirmHold , releaseHold. <u>Solo SUBASTA y META COLECTIVA pueden usar</u> increaseHold. 

Para la **META COLECTIVA** (`orderType = COLLECTIVE_PURCHASE`) cada alumno aporta con su propio hold sobre la misma orden, y lo puede aumentar mientras el hold esté `PENDING` (Accounting no mira si la meta sigue abierta: eso lo decide Mercado). Un aporte **nunca se confirma suelto** (`confirmHold` lo rechaza con `INVALID_ORDER_TYPE`): al cerrar la meta, Mercado manda un solo comando, `COLLECTIVE_PURCHASE_CONFIRM_REQUESTED`, con todos los aportes y el total esperado, y Accounting los cobra **todos o ninguno** en una transacción. El tipo de débito lo decide el `settlement` del comando: `COLLECTIVE_PURCHASE_DEBIT` si la meta se cumplió y `COLLECTIVE_FORFEIT_DEBIT` si falló y el profesor configuró que las monedas se pierden. Si en cambio se devuelven, Mercado libera cada aporte con `COLLECTIVE_GOAL_NOT_REACHED`. 

Mercado también puede **extender el vencimiento** de todos los holds `PENDING` de una subasta o una meta (`HOLD_EXPIRY_EXTEND_REQUESTED`), sin pasar el tope de cada tipo (16 días la subasta, 63 la meta). Nunca acorta un vencimiento: si alguno de esos holds quedaría más corto, rechaza la orden entera (`INVALID_TTL`); los holds ya vencidos y los de compra directa quedan afuera. No mueve saldos ni escribe en el ledger. Reglas completas, validaciones y motivos de rechazo de los dos: `docs/app_doc/coin-holds-reference.md`, sección 2. 

### **coin_holds** 

|**Campo**||**Para qué sirve**|
|---|---|---|
|id|CHAR(36)|identificador único del hold|
|accountId|CHAR(36)|UUID studentAccount|
|studentId|CHAR(36)|UUID del estudiante. Viaja en<br>HOLD_CREATE_REQUESTED; se persiste<br>en el hold para poder incluirlo en los eventos<br>de salida posteriores, que ya no lo reciben por<br>comando|
|courseId|CHAR(36)|UUID del curso al que pertenece el<br>intercambio. Mismo motivo que studentId: se<br>persiste al crear porque los comandos<br>posteriores no lo repiten|



|**Campo**||**Para qué sirve**|
|---|---|---|
|orderId|CHAR(36)|UUID de la operación de origen (orden de<br>compra o subasta)<br>Llega en el evento de mercado|
|amount|(BigDecimal(12,2))|monto actualmente bloqueado — puede<br>crecer si es una puja de subasta.|
|orderType|ENUM|ENUM: 'DIRECT_PURCHASE' /<br>'AUCTION_BID' /<br>'COLLECTIVE_PURCHASE' /<br>'CASINO_BUY_IN' (#503, heredado: el casino de Mercado se retiró; ya no se acepta un hold nuevo de este tipo, el valor se conserva para leer holds históricos).<br>Distingue si es compra directa o puja de<br>subasta. Necesario para que, al confirmar, se<br>sepa qué tipo de asiento generar en el ledger.<br>Llega en el evento de Mercado|
|status|ENUM|PENDING, COMMITTED, RELEASED|
|expiresAt|TIMESTAMP NOT NULL|Vigencia de la reserva si nadie la resuelve<br>antes|
|deletedAt|DATETIME|baja lógica — ningún registro se borra<br>físicamente (regla transversal de toda la<br>plataforma)|
|releaseReason|ENUM|Enum: AUCTION_LOST /<br>AUCTION_CANCELLED /<br>AUCTION_BID_WITHDRAWN /<br>PURCHASE_NOT_COMPLETED /<br>COLLECTIVE_GOAL_NOT_REACHED /<br>COLLECTIVE_CANCELLED /<br>COLLECTIVE_LATE_CONTRIBUTION /<br>TTL_EXPIRED / ACCOUNT_DEACTIVATED.|
|created_user|CHAR(36)|NOT NULL|
|<br>created_datetime|<br>DATETIME(6)|NOT NULL, DEFAULT<br>CURRENT_TIMESTAMP(6)|
|last_updated_user|CHAR(36)|NOT NULL|
|last_updated_dateti<br>me|<br>DATETIME(6)|NOT NULL, DEFAULT<br>CURRENT_DATETIME(6)|
|is_active|BOOL|NOT NULL|



#### **ESTADOS DE HOLDS** 

|**Estado**|**Significado**|**¿Terminal?**|
|---|---|---|
|**PENDING**|El monto de monedas está bloqueado mientras el<br>estudiante realiza el desafío|No|



|**Estado**|**Significado**|**¿Terminal?**|
|---|---|---|
|**COMMITTED**|Cuando se confirma la compra/subasta desde Mercado|Sí|
|**RELEASED**|La reserva se canceló por algún motivo predefinido y se<br>liberan las monedas|Sí|



#### **ENUM releaseReason** 

|**Valor**|**Cuándo**|**Origen**|**¿Lo manda Mercado?**|
|---|---|---|---|
|**AUCTION_LOST**|El alumno pierde la puja al cerrar la subasta|RF-INT-05|Sí|
|**AUCTION_CANCELLED**|El profesor cancela la subasta en curso|RF-INT-06|Sí|
|**AUCTION_BID_WITHDRAWN**|El alumno retira su oferta; no puede volver a ofertar en esa subasta|DEC-032 de Mercado (tpi-market#200), que cambia RF-INT-05|Sí, cuando Mercado implemente el retiro|
|**PURCHASE_NOT_COMPLETED**|La compra directa no se concreta|Inferido, no está en el PRD|Sí|
|**COLLECTIVE_GOAL_NOT_REACHED**|La meta colectiva cerró sin alcanzar el monto: se devuelve el aporte|Meta colectiva (tpi-market#200, #308)|Sí|
|**COLLECTIVE_CANCELLED**|El profesor canceló la meta|Meta colectiva (tpi-market#200, #308)|Sí|
|**COLLECTIVE_LATE_CONTRIBUTION**|El aporte llegó con la meta ya cerrada|Meta colectiva (tpi-market#200, #308)|Sí|
|**TTL_EXPIRED**|Venció el plazo sin resolución|Interno de Accounting|No|
|**ACCOUNT_DEACTIVATED**|Curso archivado o alumno desmatriculado|Interno de Accounting|No|



### **EVENTOS RELACIONADOS CON MERCADO** 

Mercado publica un comando con la intención (crear, incrementar, confirmar, liberar) y un **HoldEventListener** lo consume Accounting y publica de vuelta el resultado. 

**<u>accounting.events — comandos de Mercado</u>**

eventType: **HOLD_CREATE_REQUESTED · HOLD_INCREASE_REQUESTED · HOLD_CONFIRM_REQUESTED · HOLD_RELEASE_REQUESTED · HOLD_EXPIRY_EXTEND_REQUESTED · COLLECTIVE_PURCHASE_CONFIRM_REQUESTED** (el cobro en lote de la meta colectiva tiene su propio flag, `app.holds.collective.enabled`, y responde `COLLECTIVE_PURCHASE_CONFIRMED` o `COLLECTIVE_PURCHASE_REJECTED`) 

**<u>accounting.events — respuestas de Accounting</u>**

eventType: **HOLD_CREATED · HOLD_REJECTED · HOLD_INCREASED · HOLD_CONFIRMED · HOLD_RELEASED · HOLD_EXPIRED · HOLDS_EXPIRY_EXTENDED · COLLECTIVE_PURCHASE_CONFIRMED · COLLECTIVE_PURCHASE_REJECTED** 

**_Operación por operación_** 

|**Operación**|**Éxito publica**|**Cuenta**<br>**inexistente**|**Estado inválido**|**Sin saldo**|
|---|---|---|---|---|
|Crear hold|**hold.created**|ACCOUNT_NOT<br>_FOUND|HOLD_ALREADY_E<br>XISTS|INSUFFICIENT<br>_BALANCE|
|Incrementar<br>hold|**hold.increased**|-|INVALID_HOLD_S<br>TATE|INSUFFICIENT<br>_BALANCE|
|Confirmar<br>hold|**hold.confirmed**|—|INVALID_HOLD_S<br>TATE|—|
|Liberar hold|**hold.released**|—|INVALID_HOLD_S<br>TATE|—|



Todos los rechazos viajan con **eventType = HOLD_REJECTED** y un campo **reason** — mismo vocabulario de errores que antes se pensaba como status code, ahora como valor de enum dentro del **payload** . 

##### **_HOLD_REJECTED vs HOLD_RELEASED_** 

Se confunden porque los dos pueden salir como respuesta al mismo comando **(HOLD_RELEASE_REQUESTED)** , pero son la misma operación con dos resultados posibles, no dos cosas paralelas. 

|||**hold.rejected**|**hold.released**|
|---|---|---|---|
|Qué es||El comando falló — no se pudo<br>liberar|El comando se ejecutó con éxito|
|Cuándo p|asa|El hold no existe, o ya no está<br>**PENDING**|El hold estaba**PENDING**y se liberó|
|Estado<br>hold|del|No cambia|Pasa a**RELEASED**|
|Campo<br>motivo|de|reason — código de error genérico,<br>compartido por los 4 comandos<br>**(INVALID_HOLD_STATE,**<br>**HOLD_NOT_FOUND…)**|**releaseReason**— específico de<br>por qué el alumno recupera su plata<br>(uno de los siete que manda Mercado, ver **ENUM releaseReason**; **ACCOUNT_DEACTIVATED** en la baja de cuenta)|
|Saldo||No se toca — la operación no avanzó|**reservedBalance**<br>vuelve<br>al<br>disponible|



#### **HOLD_CREATE_REQUESTED** 

**orderType** distingue compra directa de subasta. **ttlSeconds** solo aplica si **orderType = AUCTION_BID** ; en compra directa, Accounting define el TTL internamente y el campo debe omitirse. 

{ " **eventId** ": "3fa8...-uuid", " **eventType** ": "HOLD_CREATE_REQUESTED", " **timestamp** ": "2026-09-06T14:29:40Z", " **producer** ": "topic-09-marketplace", " **payload** ": { " **studentId** ": "stu-8821", " **courseId** ": "crs-14", " **orderId** ": "ord-1123", " **orderType** ": "AUCTION_BID", " **amount** ": 1500.00, " **ttlSeconds** ": 1800 } } 

#### **HOLD_CREATED (también sirve como respuesta de consulta)** 

Todo lo que Mercado necesita para decidir sin volver a consultar. correlationId es el **eventId** del **HOLD_CREATE_REQUESTED** que lo originó. 

{ " **eventId** ": "a7c1...-uuid", " **eventType** ": "HOLD_CREATED", " **timestamp** ": "2026-09-06T14:30:00Z", " **producer** ": "topic-08-accounting", " **payload** ": { " **correlationId** ": "3fa8...-uuid", " **holdId** ": "h-9f21", " **studentId** ": "stu-8821", " **courseId** ": "crs-14", " **orderId** ": "ord-1123", " **orderType** ": "AUCTION_BID", " **amount** ": 1500.00, " **status** ": "PENDING", " **expiresAt** ": "2026-09-06T15:00:00Z", 

" **createdAt** ": "2026-09-06T14:30:00Z", " **updatedAt** ": "2026-09-06T14:30:00Z" } } 

#### **HOLD_INCREASE_REQUESTED** 

**newTotalAmount** debe ser estrictamente mayor al amount actual. Una puja igual a la vigente no es válida (RF-INT-05) — la reentrega del mismo comando ya la resuelve la idempotencia por eventId, no esta regla de comparación. 

{ " **eventId** ": "51bd...-uuid", " **eventType** ": "HOLD_INCREASE_REQUESTED", " **timestamp** ": "2026-09-06T14:31:02Z", " **producer** ": "topic-09-marketplace", " **payload** ": { " **holdId** ": "h-9f21", " **newTotalAmount** ": 1800.00 } } 

#### **HOLD_CONFIRM_REQUESTED** 

No lleva más datos: el **amount** y el **orderType** a debitar ya están en el hold persistido, no hace falta que Mercado los repita. 

{ " **eventId** ": "88de...-uuid", " **eventType** ": "HOLD_CONFIRM_REQUESTED", " **timestamp** ": "2026-09-06T14:32:05Z", " **producer** ": "topic-09-marketplace", " **payload** ": { " **<u>correlationId</u>** ": "cmd-33a2", " **holdId** ": "h-9f21" } } 

#### **HOLD_CONFIRMED** 

No incluye **ledgerEntryId** : es el id de una fila de **transaction_ledgers** , accionable solo dentro de Accounting y consultable por el propio alumno. Mercado no tiene ninguna operación que lo reciba. Si algún día hace falta trazar un movimiento desde Mercado, alcanza con **orderId** : la reversión de un asiento se guarda con el mismo **orderId** del original, así que el historial ya queda agrupado por esa referencia. 

{ " **eventId** ": "b40e...-uuid", " **eventType** ": "HOLD_CONFIRMED", " **timestamp** ": "2026-09-06T14:32:10Z", " **producer** ": "topic-08-accounting", " **payload** ": { " **correlationId** ": "88de...-uuid", " **holdId** ": "h-9f21", " **studentId** ": "stu-8821", " **courseId** ": "crs-14", " **orderId** ": "ord-1123", " **amount** ": 1500.00, " **orderType** ": "AUCTION_BID" } } 

#### **HOLD_RELEASE_REQUESTED** 

**releaseReason** es obligatorio. Mercado debe informar explícitamente **AUCTION_LOST, AUCTION_CANCELLED, AUCTION_BID_WITHDRAWN, PURCHASE_NOT_COMPLETED, COLLECTIVE_GOAL_NOT_REACHED, COLLECTIVE_CANCELLED o COLLECTIVE_LATE_CONTRIBUTION** según corresponda. **TTL_EXPIRED y ACCOUNT_DEACTIVATED** son internos de Accounting: si llegan acá, se responde `HOLD_REJECTED` con `MALFORMED_COMMAND`. Accounting no controla que el motivo corresponda al tipo de orden del hold. 

{ " **eventId** ": "9d21...-uuid", " **eventType** ": "HOLD_RELEASE_REQUESTED", " **timestamp** ": "2026-09-06T14:33:00Z", " **producer** ": "topic-09-marketplace", " **payload** ": { " **holdId** ": "h-9f21", " **releaseReason** ": "AUCTION_LOST" } } 

#### **HOLD_RELEASED** 

Respuesta a una liberación pedida por Mercado. amount es el monto efectivamente liberado, que después de uno o más incrementos no coincide con el del **HOLD_CREATED** original. 

{ " **eventId** ": "77a3...-uuid", " **eventType** ": "HOLD_RELEASED", " **timestamp** ": "2026-09-06T14:33:02Z", " **producer** ": "tema-08-accounting-service", " **payload** ": { " **correlationId** ": "9d21...-uuid", " **holdId** ": "h-9f21", " **studentId** ": "stu-8821", " **courseId** ": "crs-14", " **orderId** ": "ord-1123", " **orderType** ": "AUCTION_BID", " **amount** ": 1800.00, " **status** ": "RELEASED", " **releaseReason** ": "AUCTION_LOST", " **releasedAt** ": "2026-09-06T14:33:02Z" } }

#### **HOLD_REJECTED** 

{ " **eventId** ": "c92f...-uuid", " **eventType** ": "HOLD_REJECTED", " **timestamp** ": "2026-09-06T14:32:10Z", " **producer** ": "topic-08-accounting", " **payload** ": { " **correlationId** ": "88de...-uuid", " **holdId** ": "h-9f21", " **reason** ": "INVALID_HOLD_STATE", " **message** ": "The hold is no longer in the PENDING status" } } 

#### **SERVICIOS Y MÉTODOS** 

##### **SERVICIO** : **HoldQueryService** 

|**Método**|**Parámetros**|**Algoritmo y Reglas de Negocio**|
|---|---|---|
|**getHold()**|holdId|Consulta simple, sin lock|
||→BalanceHold||



##### **SERVICIO: HoldTransactionService** 

|**Método**|**Parámetros**|**Algoritmo y Reglas de Negocio**|
|---|---|---|
|**createHold()**|studentId, courseId,<br>orderId, orderType,<br>amount, ttlSeconds<br>→BalanceHold|**1.**Se abre la transacción, con<br>@Transactional(propagation = REQUIRED)*<br>**2**. Busca la cuenta en StudentAccount, valida que esté<br>activa, y hace lock al registro (Ejecuta SELECT ... FOR<br>UPDATE sobre StudentAccount al mismo tiempo que<br>busca el registro).<br>**3.**Validar que no exista ya un holdPENDINGpara esa<br>cuenta + OrderId<br>**4.**Validaramount > 0yttlSecondsdentro de rango<br>razonable<br>**5.**Validar saldo:totalBalance - reservedBalance<br>>= amount.<br>**6**. Crear elBalanceHold, con todos los campos<br>poblados:status = PENDING, expires_at = now() +<br>ttlSeconds<br>**7**. Actualizar la cuenta:reservedBalance += amount<br>(ni totalBalance ni Ledger se tocan acá)<br>**8.**Confirmar la transacción (commit) — se libera el lock.<br>**9**. Devolver elBalanceHoldcreado a quien invocó el<br>método.|
|**increaseHold()**|holdId,<br>nuevoMontoTotal<br>→BalanceHold|**1.**Abrir transacción @Transactional(propagation =<br>REQUIRED)<br>**2**. Localizar elaccountIdcorrespondiente a ese<br>holdId, con una lectura simple.<br>**3**. Bloquear la cuenta con FOR UPDATE<br>**4**. Bloquear el hold con FOR UPDATE (defensivo)|



|**Método**|**Parámetros**|**Algoritmo y Reglas de Negocio**|
|---|---|---|
|||**5**. Validar que el hold esté PENDING<br>**6**. CompararnuevoMontoTotalcontrahold.amount<br>para ver si es mayor.<br>**7**.**Calculardelta = nuevoMontoTotal -**<br>**hold.amount**y validar saldo contra la cuenta ya<br>bloqueada:totalBalance - reservedBalance >=<br>delta**<br>**8**. Actualizar el hold:amount = nuevoMontoTotal,<br>updatedAt = now()/statussiguePENDING.<br>**9**. Actualizar la cuenta:reservedBalance += delta.<br>**10**. Commit → libera ambos locks.<br>**11**. Devolver el hold actualizado.|
|**confirmHold()**<br>(único método que<br>toca totalBalance y<br>escribe en el<br>Ledger)|holdId<br>→BalanceHold|**1.**Abrir transacción<br>**2.**Localizar el **accountId **correspondiente aholdId,<br>lectura simple, sin lock.<br>**3**. Bloquear la cuenta y el hold con FOR UPDATE<br>**4**. Validar que el hold estéPENDING y que no sea<br>COLLECTIVE_PURCHASE (un aporte a una meta solo se<br>cobra en lote: INVALID_ORDER_TYPE)<br>**5**. Debitar el monto de hold la cuenta de forma definitiva<br>(totalBalance -= hold.amount) y restarlo de<br>reservedBalance<br>**6**. Insertar elLedgerEntry<br>**7**. Actualizar el hold:status = COMMITTED<br>**8**. Commit de la transacción → libera ambos locks.<br>**9**. Devolver el hold confirmado|
|**releaseHold()**|holdId,<br>releaseReason<br>→BalanceHold|**1.**Abrir transacción<br>**2.**Localizar el **accountId **correspondiente aholdId,<br>lectura simple, sin lock.<br>**3**. Bloquear la cuenta y el hold con FOR UPDATE<br>**4**. Validar que el hold estéPENDING<br>**5**. Liberar el saldo: reservedBalance -= hold.amount<br>6. Actualizar el hold:status = RELEASED y<br>releaseReason<br>**7**.Commit de la transacción → libera ambos locks.<br>**8**. Devolver el hold liberado|
|**releaseAllPending**<br>**Holds()**<br>(se usa para el<br>caso de baja de<br>alumno o curso)|accountId<br>→<br>List<BalanceHold>|**1**. Buscar todos los holds PENDING de esa cuenta<br>**2**. Por cada hold, llamar a releaseHold(hold.id,<br>ACCOUNT_DEACTIVATED)<br>**3**. Devolver la lista de holds liberados (útil para<br>logging/auditoría de cuántos y cuáles se vieron afectados<br>por la desactivación).|
|**releaseHoldsByOr**<br>**der()**|orderId<br>→List<BalanceHold|**1**. Buscar todos los holds constatus = PENDINGpara<br>eseorderId, sin importar a qué cuenta pertenece cada<br>uno|



|**Método**|**Parámetros**|**Algoritmo y Reglas de Negocio**|
|---|---|---|
||>***|**2**. Por cada hold de la lista, llamar a<br>releaseHold(hold.id, AUCTION_CANCELLED)<br>**3**. Acumular en una lista los holds que sí se liberaron con<br>éxito**.**<br>**4.**Devolver esa lista a quien invocó el método.|



***** Se abre la transacción, con @Transactional(propagation = REQUIRED) : el método se une a la transacción que ya inició el **listener** , en vez de abrir una propia ( REQUIRES_NEW ), para que la escritura del hold y la escritura en la tabla outbox queden atómicas entre sí. Si algo falla después, ninguna de las dos se aplica. 

** "Delta" es simplemente la diferencia: cuánto más hay que sumarle a reservedBalance de la cuenta. 

<mark>***</mark> Lista de holds útil para logging/auditoría de cuántos alumnos se vieron afectados por la cancelación 

### **Manejo de Excepciones** 

Listamos las excepciones de dominio que lanza HoldTransactionService: 

|**Excepción**|**Para qué sirve**|**Se dispara en**|
|---|---|---|
|**AccountNotFoundException**|No existe ninguna cuenta activa para<br>el(studentId, courseId)<br>recibido|createHold()|
|**HoldNotFoundException**|ElholdIdrecibido no corresponde a<br>ningún hold existente|getHold(),<br>increaseHold(),<br>confirmHold(),<br>releaseHold()|
|**AccountInactiveException**|La cuenta existe perostatus !=<br>AccountStatus.ACTIVE(curso<br>archivado o alumno desmatriculado) —<br>no acepta nuevas reservas|<br>createHold()|
|**HoldAlreadyExistsException**|Ya existe un holdPENDINGpara esa<br>misma combinación(accountId,<br>orderId)— señal de que<br>correspondeincrementar(), no<br>crear uno nuevo|createHold()|
|**InvalidHoldStateException**|El hold no está enPENDING(ya es<br>COMMITTED,RELEASEDoEXPIRED)<br>— no admite ninguna transición más|increaseHold(),<br>confirmHold(),<br>releaseHold()|



|**InvalidAmountException**|El monto recibido no es válido:<br>amount <= 0al crear, o<br>nuevoMontoTotal <=<br>hold.amountal incrementar (viola<br>"nunca bajar la oferta")|createHold(),<br>increaseHold(),|
|---|---|---|
|**InsufficientBalanceException**|El saldo disponible (totalBalance -<br>reservedBalance) no alcanza para<br>el monto pedido: elamountcompleto<br>al crear o eldeltaal incrementar|<br>createHold(),<br>increaseHold(),|



### **Casos Borde** 

- **Cancelación de Subasta (Mercado):** A nivel del Accounting, esto se resuelve como un cierre sin ganador: Mercado manda un `HOLD_RELEASE_REQUESTED` con `releaseReason = AUCTION_CANCELLED` **por cada postor**. No hay una liberación por orden (`releaseHoldsByOrder` no se implementa): se acordó liberar por postor (`docs/propuestas/subastas-holds.md`, punto 6) y Mercado lo hace así desde tpi-market#261 (DEC-014). Un hold que Mercado no nombra queda `PENDING` hasta que lo libera el job de vencimiento 

- **Expiración Automática:** El componente HoldExpirationScheduler (job en background) corre cada 30-60 segundos y consulta los holds con status = 'PENDING' AND expires_at < NOW() , transicionándolos a EXPIRED y liberando el reservedBalance retenido. Tiene el mismo efecto que un releaseHold() , pero disparado por vencimiento de tiempo en vez de por una decisión de negocio explícita, lo cual se refleja en releaseReason . 

- **Desmatriculación y Archivado:** Ante los eventos CursoArchivado o AlumnoDesmatriculado , la cuenta correspondiente pasa a status != AccountStatus.ACTIVE , y de forma defensiva se liberan todos los holds PENDING asociados a esa cuenta, vía releaseAllPendingHolds(accountId) — que aplica releaseHold() en lote a cada uno, con releaseReason = ACCOUNT_DEACTIVATED fijo para toda la operación. Se resuelve asíncronamente: Accounting escucha cuando se publica AlumnoDesmatriculado / CursoArchivado en los otros dominios (Tema 01/02). Accounting debería suscribirse a ellos (mismo modelo que DesafioSuperado ); cambia el estado de la cuenta y libera todos los holds asociados. 

- **¿Qué pasa si un alumno queda desmatriculado durante una subasta abierta?** Accounting sigue el flujo normal de desactivación de cuenta y liberación de holds. Luego, publica un evento de la liberación de los holds, avisando que el alumno vinculado a tal cuenta y con tal monto en tal subasta ha sido dado de baja. Mercado deberá diseñar cómo resuelve ese caso borde de Mercado. 

Accounting sigue el flujo normal de liberación: por cada hold, publica HOLD_RELEASED en accounting.events , con releaseReason: ACCOUNT_DEACTIVATED — mismo evento y mismo tópico que cualquier otra liberación, sin tratamiento especial de transporte. **Queda del lado de Mercado**

**diseñar cómo resuelve el caso borde** : si el hold liberado era la puja más alta vigente de una subasta todavía abierta, decidir si corresponde recalcular el nuevo líder y notificarlo. 

### **El caso del vencimiento por TTL** 

El patrón general (llega comando, se procesa, se publica resultado, se confirma el offset) asume siempre un comando de entrada. El vencimiento por TTL rompe esa asunción: lo dispara el scheduler correspondiente ( CoinHoldExpirationScheduler ) por tiempo, no un mensaje de Mercado, así que no hay eventId de comando que darle como correlationId ni offset de Kafka que confirmar. 

El scheduler resuelve el hold mediante un evento distinto: status = RELEASED , releaseReason = TTL_EXPIRED . 

El scheduler escribe la fila directo en outbox_events dentro de la misma transacción donde marca el hold como RELEASED , y el relay la publica igual que a cualquier otra. Quien consume este evento tiene que poder procesarlo sin tener ningún comando en vuelo esperando respuesta. 

#### **¿Qué es Scheduler?** 

No es un endpoint ni reacciona a un evento, es un job que vive dentro del propio servicio de Accounting y se dispara solo por tiempo (cada 30–60s), sin que nadie del resto de la plataforma lo llame. Corre, revisa si hay holds vencidos, y si encuentra los libera; si no hay ninguno, no hace nada y espera a la próxima corrida. Es la única pieza del dominio Hold que actúa por iniciativa propia en vez de responder a un comando de Mercado. 

**_HoldExpirationScheduler_** 

**@Scheduled(fixedDelay = 45s) expirePendingHolds()** 

- (1) trae un lote con **findBatchOfExpiredPendingHolds** en una transacción corta y propia, para soltar el lock rápido; 

- (2) por cada holdId del lote llama a **expireHold** () en su propia transacción, así que si uno falla, el resto del lote igual se procesa (try/catch por hold, no por lote); 

- (3) si el lote viene vacío, no hace nada. 

#### **HOLD_EXPIRED** 

El único evento de Accounting sin **correlationId** , porque nadie lo pidió: lo dispara el scheduler. Mercado tiene que poder procesarlo sin tener un comando en vuelo esperando 

respuesta. Los dos timestamps no son redundantes: expiresAt es cuándo debía vencer y expiredAt es cuándo el scheduler lo procesó — entre uno y otro pasa hasta una corrida completa del job, y esa diferencia es exactamente la ventana donde puede llegar un **HOLD_CONFIRM_REQUESTED** tardío. 

{ " **eventId** ": "0b58...-uuid", " **eventType** ": "HOLD_EXPIRED", " **timestamp** ": "2026-09-06T15:00:38Z", " **producer** ": "tema-08-accounting-service", " **payload** ": { " **holdId** ": "h-9f21", " **studentId** ": "stu-8821", " **courseId** ": "crs-14", " **orderId** ": "ord-1123", " **orderType** ": "AUCTION_BID", " **amount** ": 1800.00, " **status** ": "RELEASED", " **releaseReason** ": "TTL_EXPIRED", " **expiresAt** ": "2026-09-06T15:00:00Z", " **expiredAt** ": "2026-09-06T15:00:38Z" } }

### **INVARIANTES** 

- Toda transacción CONFIRMADA tendrá su registro en el Ledger. 

- Siempre se valida que el alumno tenga saldo suficiente para realizar la transacción; NO se permiten saldos negativos. 

- No existe un release "manual" real, porque el alumno nunca decide directamente (en subasta el retiro de una puja también lo informa Mercado, con `AUCTION_BID_WITHDRAWN`, cuando lo implemente, y en compra directa es Mercado quien informa el resultado). 

- **Restricción a nivel de datos, no de código:** solo puede existir **un hold por combinación de ( accountId, orderId ), en cualquier estado** (`UNIQUE(account_id, order_id)`). Como `COMMITTED` y `RELEASED` son terminales, una orden genera un único hold para siempre: un create posterior de la misma orden responde `HOLD_ALREADY_EXISTS`. Es lo que sostiene el retiro sin reingreso de una subasta. Tiene que resolverse con una restricción de unicidad en la base de datos (no alcanza con validarlo en el service), porque es la única forma de garantizar que ni siquiera un bug futuro pueda crear dos reservas para la misma orden. 

- La cuenta debe existir — si no, rechazo ( AccountNotFoundException ) y la cuenta debe estar activa (una cuenta inactiva rechaza cualquier hold nuevo). 

- Saldo disponible suficiente ( totalBalance - reservedBalance >= amount ), nunca se permite crear un hold que deje el saldo disponible negativo. 

- El monto del un hold debe ser mayor a 0. 

- newTotalAmount debe ser mayor o igual al amount actual, en un incremento (nunca se puede bajar una oferta). 

- TTL dentro de un rango razonable (ni segundos ni "para siempre"). 

- Toda transición de estado solo es válida desde PENDING — nunca desde un estado terminal. 

## **<mark>5. EVENTOS</mark>** 

### **5.a. Procesamiento de eventos** 

### **processed_events** 

|**Campo**|**Tipo dato**|**Qué es**|
|---|---|---|
|id|BIGINT<br>AUTO_INCREMENT|PK técnica (`V20261024030100`; excepción en `SchemaExceptions`)|
|organization_id|CHAR(36) NULL,<br>UNIQUE junto a event_id|Organización del mensaje (base multi-organización de Identidad): header `organization_id` o 7.º campo del sobre. Sin ella el mensaje va al DLT; el `CHECK` `chk_processed_events_organization_scope` solo la deja `NULL` en `GLOBAL_CONFIGURATION_CHANGED`|
|event_id|CHAR(36) NOT NULL|eventId del envoltorio. UNIQUE `(organization_id, event_id)`|
|global_event_id|CHAR(36), generada|`event_id` cuando `organization_id` es `NULL`; UNIQUE, para que un mensaje global tampoco se procese dos veces|
|event_type|VARCHAR(60) NOT<br>NULL|eventType del envoltorio|
|source_service|VARCHAR(60) NOT<br>NULL|producer del envoltorio|
|processed_at|DATETIME(6) NOT<br>NULL|Reloj de la base al insertar, no del cliente|
|result_payload|JSON NULL|Solo para comandos que exigen responder|
|created_user|CHAR(36)|NOT NULL|
|created_datetime|DATETIME(6)|NOT NULL, DEFAULT CURRENT_TIMESTAMP(6)|
|last_updated_user|CHAR(36)|NOT NULL|
|last_updated_datetim<br>e|DATETIME(6)|NOT NULL, DEFAULT CURRENT_DATETIME(6)|
|is_active|BOOL|NOT NULL|



Responde una sola pregunta: **¿este mensaje ya lo procesé?** Es lo que impide que una reentrega de Kafka produzca un efecto duplicado. Es **compartida por todo el microservicio** . 

La clave es `(organization_id, event_id)`, no `event_id` solo: el mismo `eventId` en dos organizaciones son dos mensajes distintos. `registerIfAbsent` y toda consulta a mano (por ejemplo, las de los runbooks) filtran por las dos columnas. 

No contiene datos de negocio. No se puede reconstruir un saldo a partir de ella. Borrarla no perdería dinero, pero dejaría a Accounting sin memoria de qué mensajes vio. 

Sin claves foráneas hacia ninguna otra tabla. 

result_payload existe para los comandos de respuesta que requieren ciertos eventos (Mercado, Motor, Roadmap y BackOffice: el pedido de reversión de monedas guarda la respuesta tal como salió, con su eventId, y un pedido repetido la reenvía con `OutboxEventPort.resend`): si reintentan, no alcanza con descartarlo en silencio, hay que reenviar el mismo evento de resultado o se quedan esperando. Nulo para los eventos, que solo se descartan. 

**La tabla crece sin techo.** Un registro por mensaje, sin borrado. A 120 usuarios no es un problema real, pero no hay política de retención. A diferencia del ledger, es una tabla técnica sin producción académica ni dato personal, solo identificadores de mensaje, así que argumentablemente queda fuera de la regla de no-borrado de RF-NFR-01. 

### **Repository** 



<!-- Start of picture text -->
a)<br>int registerIfAbsent(String eventId, String eventType, String sourceService);<br>t registerIfAbsent(String eventId, String eventType, String sourceService,<br>String resultPayload) ;<br>Optional<String> findResultPayload(String eventId);<br>}<br><!-- End of picture text -->

Un consumidor de eventos escribe if (repo.registerIfAbsent(...) == 0) return; y sigue. Un consumidor de comandos, si recibe 0, recupera el resultado guardado y lo republica. 

### **Decisión de diseño principal** 

registerIfAbsent se implementa como una sentencia nativa que no lanza excepción: 



<!-- Start of picture text -->
VALUES (:eventId, :eventType, :sourceService, NOW(6))<br>ON DUPLICATE KEY UPDATE event_id = event_id<br><!-- End of picture text -->

MySQL devuelve 1 fila afectada si insertó y 0 si ya existía. Descartamos tres alternativas por motivos concretos: 

**save() de Spring Data no sirve.** Con un @Id que asignamos nosotros y no autogenerado, save() ejecuta un merge : hace SELECT, ve que la fila existe y hace **UPDATE** . El duplicado no falla, pisa el processed_at anterior y devuelve todo bien. La idempotencia queda desactivada en silencio, y ningún test que solo verifique "no explota" lo detecta. 

**Consultar primero y decidir después tampoco.** Entre el SELECT y el INSERT queda una ventana donde dos hilos ven ambos que el mensaje no existe: 



<!-- Start of picture text -->
Consumer A Consumer B<br>| |<br>SELECT event_id --> vacio |<br>| SELECT event_id --> vacio<br>INSERT (ok) I<br>acredita 160 |<br>| INSERT (ok)<br>| acredita 106 <-- 200 monedas<br><!-- End of picture text -->

**Usar la excepción de duplicado como señal es frágil.** Si el registro de idempotencia vive dentro de la misma transacción que el crédito, tomar una decisión de flujo a partir de una excepción de base obliga a razonar sobre en qué estado quedó esa transacción, y ese comportamiento cambia según el motor. ON DUPLICATE KEY UPDATE evita el problema entero: nunca hay excepción, solo un número. 

**No usamos INSERT IGNORE** , que lograría lo mismo, porque degrada a advertencia **cualquier** error de la sentencia: un campo nulo o un truncamiento pasarían inadvertidos. 

**Sobre la carrera, que no desaparece sino que se traslada.** Cuando dos consumers procesan el mismo event_id a la vez, el segundo INSERT **espera** el lock que el primero tiene sobre la clave primaria. Si A commitea, B recibe 0 y descarta. Si A hace rollback, B recibe 1 y procesa. En los dos casos el resultado es exactamente un procesamiento, garantizado por el índice de la base y no por el orden de dos hilos de Java. El precio es una espera breve en el caso de duplicado concurrente, irrelevante a esta escala. 

### **5.b SALIDA DE EVENTOS** 

### **outbox_events** 

|**Campo**|**Tipo dato**|**Qué es**|
|---|---|---|
|id|BIGINT<br>AUTO_INCREMENT|PK, orden estricto de publicación|
|organization_id|CHAR(36) NULL|Organización de la cuenta, escrita en la misma transacción; el relay la pone en el sobre y en el header. El `CHECK` `chk_outbox_events_organization_scope` solo la deja `NULL` en `PARAMETER_CATALOG_DECLARED` (`V20261024030100`)|
|event_id|CHAR(36) NOT NULL,<br>UNIQUE|Es el evento que se publica|
|aggregate_type|VARCHAR(60) NOT<br>NULL|resuelve el tópico destino|
|aggregate_id|CHAR(36) NOT NULL|Reloj de la base al insertar, no del cliente|
|partition_key|VARCHAR(100) NOT<br>NULL|studentId:courseId, usado como key de Kafka|
|event_type|VARCHAR(100) NOT<br>NULL||
|payload|JSON NOT NULL||
|traceparent|VARCHAR(55), NULL|Traza W3C del trabajo que escribió la fila; el relay la manda como header `traceparent` (A1.1, `V20261004172124`). NULL si no había traza válida|
|published_at|DATETIME(6), NULL||
|created_user|CHAR(36)|NOT NULL|
|created_datetime|DATETIME(6)|NOT NULL, DEFAULT<br>CURRENT_TIMESTAMP(6)|
|last_updated_user|CHAR(36)|NOT NULL|
|last_updated_datetim<br>e|DATETIME(6)|NOT NULL, DEFAULT CURRENT_DATETIME(6)|
|is_active<br>|BOOL|NOT NULL|
|-|-|INDEX (published_at, id)|



Los eventos se publican directo al bus desde el código de negocio: 

1. Dentro de la **misma transacción** donde se inserta el cambio de negocio, se inserta también una fila en outbox_events con el payload ya armado y published_at = NULL . 

2. Como las dos inserciones son de la misma transacción en la misma base, MySQL garantiza atomicidad. Ya no hay mentira posible entre estado y evento. 

3. Un **proceso separado** , el relay, lee las filas sin publicar, las manda al bus, y marca published_at cuando el broker confirma. 

4. Si el relay se cae a mitad de camino, al reiniciar vuelve a leer las filas pendientes. Esto es **at-least-once** , no exactly-once, por eso los consumidores tienen que ser idempotentes ante entregas duplicadas. 

**Por qué la PK es un autoincremental y el event_id va aparte.** Dos razones. El relay publica en orden y dos filas insertadas en la misma transacción pueden compartir el created_at hasta el microsegundo, dejando el orden indefinido; un autoincremental no tiene empates. Y en InnoDB la clave primaria es el índice agrupado: un UUID aleatorio como PK hace que cada inserción caiga en una página distinta y provoque divisiones, que es justo el peor caso en una tabla de inserción y borrado constante. 

**El event_id se escribe en la transacción y el relay lo publica tal cual.** Si el relay lo generara al publicar, cada reintento produciría un evento distinto y rompería la idempotencia de todos los que nos consumen. 

##### **Quién escribe y quién lee** 

**Productores** — todo código que necesite publicar un hecho, siempre dentro de la transacción del cambio de negocio: 

- LedgerWriteService.recordEntry() → eventos de saldo de monedas. 

- LivesLedgerWriteService.recordEntry()  → eventos de saldo de vidas. 

- El listener de comandos de hold — eventos de hold como respuesta a Mercado. 

- HoldExpirationScheduler — HOLD_EXPIRED , el único caso que no responde a ningún comando. (Los life holds no tienen scheduler porque no vencen por tiempo: `LifeHoldExpirationScheduler` se eliminó con la #97, 2026-10-04.) 

- ChallengeResolutionService → publica BALANCE_CREDITED , el evento de vida correspondiente, ITEM_CONSUMED , LIQUIDATION_APPLIED en cada cierre procesado, y LIQUIDATION_REJECTED en cada rechazo 

- El listener de **equipItems / unequipItems** —> publica ITEM_EQUIP_RESULT . 

- El listener de compra de vidas/ítems ( applyPurchaseCredit , creditItem ) —> publica LIFE_CREDITED / ITEM_CREDITED 

**Lector** : únicamente el relay. La tabla es **privada de Accounting** : nadie de afuera la lee, ni Notifications. Lo que consumen los demás es el tópico de Kafka, río abajo del relay. Si otro servicio leyera esta tabla, sería la falta que la arquitectura prohíbe explícitamente.

##### **El relay** 

Proceso interno de Accounting con una sola responsabilidad: leer filas no publicadas, mandarlas al bus y marcarlas. 

Corre por @Scheduled cada pocos segundos, consulta WHERE published_at IS NULL ORDER BY id , arma el envoltorio estándar ( event_id → eventId , event_type → 

eventType , created_at → timestamp , eventVersion 1, producer tema-08-accounting-service desde accounting.messaging.producer , payload tal cual), valida el aggregate_type y publica en accounting.events , usa partition_key como key del mensaje, publica, y recién entonces escribe published_at .

Si la publicación falla o el proceso se cae, la fila queda pendiente y se reintenta en el ciclo siguiente, sin perder el evento ni requerir intervención manual. 

##### **Limpieza** 

La tabla crece indefinidamente si nunca se borra lo ya publicado. Un segundo job, mucho menos frecuente (diario), borra filas con published_at más viejo que N días. 

Borrar acá no viola ningún principio de inmutabilidad: el registro permanente es transaction_ledgers ; el outbox es un buzón de salida transitorio. 

### **Convención de tópicos de Accounting** 

**Fuente de verdad: la skill `contratos-kafka` v10 del Skill Hub (Notifications), copia en `.skill-hub/contratos-kafka.md`.** Reemplaza la convención anterior de un par `accounting.<dominio>.commands` / `accounting.<dominio>.events` por dominio interno, que el bus nunca iba a crear.

**Un dominio = un tópico.** Accounting tiene uno solo, `accounting.events` (+ `accounting.events.DLT`). Por ahí sale todo lo que publica Accounting (hechos de saldo, inventario, respuestas y rechazos) y ahí llega todo lo que otro servicio le pide (los `*_REQUESTED` de Mercado, BackOffice y Roadmap). Los eventos de otros dominios se leen de su propio tópico: `courses.events`, `challenges.events`, `market.events`, `administration.events`. Ningún equipo crea tópicos: los crea Notifications.

**Comandos son intenciones, eventos son hechos.** La diferencia se mantiene, pero ya no la marca el tópico sino el `eventType`: `HOLD_CREATE_REQUESTED` es un pedido que puede aceptarse o rechazarse; `HOLD_CREATED` es una consecuencia.

**Sobre de 6 campos obligatorios**, en orden: `eventId`, `eventType`, `eventVersion` (entero, siempre `1`), `timestamp` (texto ISO-8601 UTC), `producer` (`tema-08-accounting-service`) y `payload`, más `organization_id` como 7.º campo al final: obligatorio en un evento de tenant (igual al header) y en `null` en el único evento global, `PARAMETER_CATALOG_DECLARED` (contratos-kafka v13; ver "Multi-organización"). JSON plano con `StringSerializer`. Los ejemplos JSON de este documento omiten `eventVersion`; en el cable va siempre. La key del mensaje es `studentId:courseId`.

**eventType viaja como String en el JSON pero se mapea a un enum en el código.** En un tópico compartido viajan tipos de otros equipos y también los propios: el listener ignora (y confirma) los que no atiende, y manda al Dead Letter Topic solo los que atiende pero llegan mal formados.
