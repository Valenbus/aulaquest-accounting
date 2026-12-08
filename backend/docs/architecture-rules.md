# Reglas de arquitectura (ArchUnit)

Las reglas de `CLAUDE.md` que se pueden ver en el bytecode se controlan con
[ArchUnit](https://www.archunit.org/) dentro de `./mvnw verify`. Si alguien rompe
una, el build falla, y el mensaje dice qué clase la rompe y qué regla protege (el
`because(...)` de cada regla).

- Código: `src/test/java/ar/edu/utn/frc/tup/p4/architecture/`, una clase por tema.
- Se analiza solo `src/main` (`ImportOption.DoNotIncludeTests`), y nada que venga de un jar
  (`ImportOption.DoNotIncludeJars`): el `authz-starter` de Identidad comparte el prefijo
  `ar.edu.utn.frc.tup.p4` (paquete `...authz`) y hace lo que nuestras reglas prohiben en
  nuestro codigo (su propio `RestClient` a Users, un `@KafkaListener` de invalidacion y el
  MDC). Es una libreria de otro equipo: las reglas controlan lo que escribimos nosotros.
- Cada clase prueba además que sus reglas **detectan** una violación, sobre clases
  armadas para romperlas (`src/test/java/ar/edu/utn/frc/tup/archfixtures/`). Sin
  eso, una regla con un paquete mal escrito pasaría siempre sin controlar nada.
  Esas clases viven fuera de `ar.edu.utn.frc.tup.p4` a propósito: adentro, el
  escaneo de componentes y de entidades de los tests de Spring levantaría sus
  controllers y entidades.

## Las reglas

| Clase | Regla | De dónde sale |
|---|---|---|
| `LedgerImmutabilityArchTest` | Las entidades de asiento (`*LedgerEntryEntity`) son `@Immutable` y no tienen setters | Ledgers inmutables (Reglas del dinero) |
| | Ningún repositorio de Spring Data usa una entidad de asiento (trae `save`, que hace merge, y `delete`) | Ídem |
| | Los repositorios de `coins` y `lives` no llaman a `EntityManager.merge` | Ídem |
| | Nadie llama a `EntityManager.remove` | Baja lógica, nunca `DELETE` |
| | Solo `OutboxCleanupJob` llama a un `delete*` de un repositorio de Spring Data | Las dos excepciones al borrado físico (CLAUDE.md, "Normas de la cátedra — Base de datos") |
| | Solo `AuditRetentionJob` usa el borrado de la retención de auditoría, por la interfaz `AuditRetentionPurger` o por su implementación `JdbcAuditRetentionPurger` (que, como implementación, queda exceptuada) | Ídem: el job es el único que decide qué cohorte venció |
| `PhysicalDeleteStatementsTest` (textual) | Solo `JpaOutboxEventRepository` y `JdbcAuditRetentionPurger` escriben un borrado físico en `src/main/java`: un `DELETE ... FROM` (también `DELETE t FROM`, en mayúsculas o minúsculas), un `TRUNCATE` o un `DROP TABLE`, en cualquier parte del archivo. ArchUnit no ve el SQL escrito a mano. **Límite:** un SQL partido a propósito (`"DELE" + "TE"`), uno armado en tiempo de ejecución o uno fuera de `src/main/java` no se ve. Tampoco un `JdbcTemplate` usado directo para borrar sin pasar por el purgador: eso lo ataja solo este test, por el texto | Ídem |
| `LedgerCleanupVariableTest` (textual) | Ningún archivo de `src/main/java`, de `src/main/resources` (salvo las migraciones de `db/migration`) ni de `.compose`, `.tpi/platform` o `.github` nombra la variable de sesión `accounting_ledger_cleanup`, la única que deja pasar un `DELETE` en `coins_ledgers` y `lives_ledgers` (`V20261117184244__ledgers_db_immutability.sql`). Solo la usa `LedgerCleanup`, en `src/test`, para limpiar los tests de integración. Además, ningún test de `src/test/java` escribe un `DELETE` o un `UPDATE` de un ledger sin pasar por `LedgerCleanup.delete`, salvo los dos archivos de `DIRECT_WRITES_ALLOWED`, cada uno con su motivo (el que prueba el rechazo y uno de H2, que no tiene los triggers); otro test falla si uno de esos archivos ya no existe. **Límite:** el mismo que el de `PhysicalDeleteStatementsTest`: un nombre partido o armado en tiempo de ejecución no se ve, una excepción exime el archivo entero, y `TRUNCATE` y `DROP TABLE` no se buscan | Ledgers inmutables, también en la base |
| `ApiLayerArchTest` | El `@RequestMapping` de cada controller empieza con `${app.api.private-path`; solo `PublicHealthController` usa `${app.api.public-path` | Ruta base nunca escrita a mano |
| | Ni los controllers ni sus métodos son `@Transactional` | La transacción es del caso de uso |
| | Los controllers no dependen de `entity` ni de `repositories` | Capas |
| | Nada fuera de `controllers` depende de `controllers` | Capas |
| `MessagingArchTest` | `@KafkaListener` (o su contenedor `@KafkaListeners`, que es lo que compila al repetirlo) solo en `CoursesEventsListener`, `InboundEventsListener` (un método por tópico, `accounting.events` y `market.events`, desde MSG-02) y `ChallengeEventsListener` (este desde #440), y nunca a nivel de clase. Controla dónde puede vivir un listener, no cuántos tópicos escucha cada uno | Un solo listener por tópico |
| | Nadie usa los serializadores JSON de spring-kafka (`JsonSerializer`, `JacksonJsonSerde`, etc.) | JSON plano, sin headers de tipo |
| `OutboundCallsArchTest` | `RestClient`, `RestTemplate`, `WebClient`, `HttpClient`, `URLConnection` (lo que devuelve `URL.openConnection`), `HttpURLConnection` y `Socket` solo en `services/impl/gateway` y en `configs.GatewayClientConfig` (y sus clases anidadas). Otra clase de `configs` con su propio cliente no pasa | Toda llamada pasa por `GatewayClient` |
| | Nadie usa `DiscoveryClient`, `LoadBalancerClient`, `@LoadBalanced` ni `EurekaClient` | Nunca resolver por Eureka |
| `ObservabilityArchTest` | Escriben el MDC solo `TraceContext`, `TraceCorrelationFilter`, `TracePropagation` y los cuatro jobs que ponen su `requestId` por corrida (`CoinHoldExpirationScheduler`, `StaleReservationReleaseJob`, `CoinsReconciliationJob`, `LivesReconciliationJob`). Leerlo (`MDC.get`) no cuenta | Nunca el MDC a mano (`observability/tracing.md`, `observability/logs.md`) |
| | Las métricas se registran solo en clases `*Metrics` | `observability/metrics.md` |
| | Sin `System.out`, `System.err`, `printStackTrace`, `java.util.logging` ni la API de Log4j. Única excepción a la API de Log4j: `CriticalLogMetrics`, que no loguea, sino que engancha el filtro que cuenta los `CRITICAL:` (`observability/logs.md`) | Se loguea con SLF4J |
| `CodingRulesArchTest` | `new ErrorApi(...)` solo dentro de `ErrorApi` | `ErrorApi.of`, nunca `new` |
| | Sin `java.util.Date`, `Calendar` ni los tipos de fecha de `java.sql` | Fechas con `java.time` |
| | Los campos de entidad terminados en `Date`, `Datetime` o `At` no son `String` | Fechas nunca como texto |
| | Ningún campo con `@Autowired` | Inyección por constructor |
| | Solo `GatewayActors` lee el `SecurityContextHolder`, además de quien escribe la identidad (`GatewayIdentityFilter`) y `OrganizationContextInterceptor`, que solo distingue persona de servicio antes del handler. Cada dominio arma su vista sobre `GatewayActors.current()` | Un único lector de la identidad (PAT-04, #525): el mismo sujeto, roles y scopes en todos los dominios, y los roles con la regla del filtro (SEC-03) |
| `DomainBoundariesArchTest` | Cada clase de `services/impl/<dominio>` usa solo `repositories/<dominio>` y `repositories/messaging` (idempotencia y outbox, comunes a todos). Para leer lo de otro dominio usa la consulta que ese dominio expone en `services/<dominio>`, sin flag y de solo lectura: `CoinHoldLookup`, `CoinsLedgerLookup`, `CohortArchiveLookup`, `LivesLedgerLookup`, `LifeHoldLookup`, `InventoryAttemptLookup` | Límites entre dominios (#519, ARQ-02): un cambio en un dominio no cambia en silencio lo que otro reconstruye. Por eso `HistoricalLifeOutcomeResolver` clasifica los asientos por `transactionPhase()` (`FIX`, `UNDO`), que cada tipo de movimiento declara en su `switch` exhaustivo |
| | Las clases `*Parser` y `*PayloadReader` viven en `listeners` | Lo que manda otro equipo se lee en `listeners/<dominio>`, junto a su handler (#519, ARQ-07) |
| | `shared` (`OrganizationContext`, `SystemActor`, `ActorRole`, `TransactionPhase`, `Uuids`) no depende de ninguna otra clase del servicio | El núcleo común que usan todos los dominios no puede usar ninguno (#519, ARQ-05) |
| | Dentro de cada capa (`services/impl`, `services`, `repositories`, `entity`, `dtos`, `listeners`, `controllers`), los dominios no forman ciclos | Ídem: un dominio se puede leer y cambiar sin arrastrar a otro |
| `AccountStateArchTest` | Ninguna clase, salvo `StudentAccountEntity`, llama a sus setters de saldo y de vidas (`setTotalBalance`, `setReservedBalance`, `setCurrentLives`, `setReservedLives`, `setTotalLivesLost`). Los saldos y las vidas cambian con las operaciones de dominio (`moveBalance`, `reserveBalance`, `creditLives`, etc.), y el saldo de monedas, con su asiento (`LedgerWriteService.post`). Los tests arman un estado inicial con `support.AccountState`, que no se analiza | `reservedBalance` nunca supera a `totalBalance` y las vidas nunca son negativas: un setter salteaba esos controles (#517, PAT-01) |
| `ReadCommittedArchTest` | Un `@Transactional` (`REQUIRED` o `REQUIRES_NEW`, no `readOnly`) sin `isolation` que llega, por las llamadas del bytecode, a un `lock*` o a una consulta con `LockModeType` no pasa: tiene que declarar `Isolation.READ_COMMITTED`. Sigue las interfaces hacia sus implementaciones y las lambdas de un método. Los `MANDATORY` se unen a la transacción de quien los llama y no cuentan. Una excepción va en `EXCEPTIONS`, con su motivo, y otro test falla si queda vieja. **Límite:** no ve lo que abre un `TransactionTemplate` ni una cadena que pasa por una función (`Supplier`, `Runnable`): eso lo cubre el control de runtime de abajo | Todo flujo que bloquea la cuenta y después lee corre en READ COMMITTED (#55, #209, #579) |

## Control en runtime: `ReadCommittedStatementInspector`

Complementa la regla de arriba, con lo que el bytecode no ve (#579, TEST-04).

- Es un `StatementInspector` de Hibernate: anota cada `SELECT ... FOR UPDATE` que corre dentro de una transacción de producción cuyo aislamiento no es READ COMMITTED.
- **Dónde está prendido:** en los tests de Spring Boot, por `src/test/resources/application.properties`; en los tests de H2 que arman su propio `EntityManagerFactory`, por `ReadCommittedStatementInspector.h2JpaProperties()`, que es lo que pasan a `setJpaPropertyMap`. Una configuración nueva de ese tipo usa ese helper: `ReadCommittedControlWiringTest` falla si no.
- `ReadCommittedGuardExtension` (JUnit, se registra por `META-INF/services` y `junit-platform.properties` la autodetecta, acotada a `ar.edu.utn.frc.tup.p4.support.*`) hace fallar al test durante el que se anotó algo, con el nombre del flujo.
- **Que está conectado lo prueban** `ReadCommittedControlWiringTest` (la extensión corre, la propiedad de Boot está, ninguna configuración propia la olvida) y `ReadCommittedInspectorContextTest` (un `FOR UPDATE` real en un contexto de H2 queda anotado).
- Una transacción que abre un test (`@Transactional` en el test, o un `TransactionTemplate` del test) no cuenta.
- **Límite:** controla solo lo que los tests ejercitan, y un `FOR UPDATE` que otro hilo ejecuta después de terminar el test se anota en el siguiente. Una excepción va en `ReadCommittedStatementInspector.EXCEPTIONS`, con su motivo, y un test falla si queda vieja.
- **Límite:** ni este control ni el estático ven un `FOR SHARE` (hoy, `JpaRevokedOrderRepository.isRevoked`, nativo): solo buscan `FOR UPDATE`, `lock*` y `LockModeType`. Hoy corre dentro de flujos en READ COMMITTED.

## Lo que no se controla acá

- Ya lo controla otro test: `@PreAuthorize` y la matriz de permisos
  (`EndpointPermissionMatrixTest`), el logger de auditoría
  (`AuditLoggerSingleWriterTest`), snake_case en HTTP y Kafka
  (`SnakeCaseContractTest`, `KafkaSnakeCaseWireTest`), el esquema
  (`SchemaConformanceTest`) y el dashboard (`GrafanaDashboardTest`).
- Capas estrictas (`layeredArchitecture()`): hoy `entity` usa enums y records de `dtos` (`AccountKey`, `LifeParameters`, `ItemSnapshot`, `CohortArchiveWork`), y
  `mapper`, `dtos`, `configs` y `listeners` usan clases de `repositories`. Son
  decisiones de diseño, no errores; una regla así fallaría en más de diez lugares.
- Ciclos entre capas: `configs` arma los beans de todas y las demás usan sus properties y su
  `OrganizationContextInterceptor`, así que `slices().matching("..p4.(*)..")` encuentra ciclos.
  Lo que sí se controla es que no haya ciclos entre dominios dentro de cada capa
  (`DomainBoundariesArchTest`).
- **Puertos (decisión de la #519, ARQ-03):** un puerto (interfaz más adaptador) existe solo
  donde hay una frontera real: otro dominio, la mensajería (`OutboxEventPort`,
  `ProcessedEventRepository`), el Gateway (`GatewayClient`) o una tienda externa
  (`AuditEntryStore`). No se crean puertos por dominio que copian uno común: los de
  idempotencia y outbox de monedas, inventario y desafíos se borraron en la #519. Lo que
  protege la cuenta son sus operaciones con nombre de negocio (#517), no un handle por dominio.
- **Interfaz + implementación (decisión de la #519, PAT-06):** una interfaz nueva va solo en
  esa frontera (un servicio que usa otro dominio, un puerto real). Un servicio que solo usa
  su dominio se escribe como clase concreta. Las interfaces que ya existen con una sola
  implementación no se borran de una vez: se sacan cuando se toca ese código por otro motivo.
  No hay regla de ArchUnit para esto, porque las existentes la romperían.
- El SQL escrito a mano (`@Query("UPDATE ...")`, sentencias nativas): ArchUnit ve
  llamadas entre clases, no el texto de una consulta.
- Las constantes: Java copia el valor de un `static final` primitivo o `String` en
  quien lo usa, así que esa dependencia no queda en el bytecode. Por eso
  `LivesHistoryController`, que usa `JpaLivesLedgerRepository.MAX_PAGE_SIZE` en un
  texto de Swagger, no rompe la regla de controllers aunque lo importe.

## Cuando una regla no deja pasar algo

1. Leer el mensaje: nombra la clase, la línea (`0` cuando la violación es de la clase entera, como una anotación que falta) y, en el `because`, el motivo y casi siempre la regla de `CLAUDE.md` o el documento de donde sale.
2. Si el código está mal, se arregla el código.
3. Si es una excepción legítima (por ejemplo, un tópico nuevo con un solo dueño en
   Accounting, que necesita su propio `@KafkaListener`), se ajusta la regla en el
   mismo PR que la necesita: se suma a su lista cuando la tiene (listeners,
   escritores del MDC) o se cambia su predicado (fechas, `ErrorApi`), siempre con un
   comentario de por qué. No se
   desactiva la regla ni se usa `@ArchIgnore`.
4. Una regla nueva entra con su test de que detecta la violación y su fila en la
   tabla de arriba.
