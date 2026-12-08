# Testing backend

## Objetivo

Todo cambio funcional del backend debe incluir pruebas unitarias que validen el comportamiento esperado.

La cobertura mínima requerida es del **80% en services y controllers**.

## Alcance obligatorio

- Crear pruebas unitarias para todos los `service` que contengan lógica de negocio.
- Crear pruebas unitarias para todos los `controller` que expongan endpoints HTTP.
- Validar casos exitosos y casos de error relevantes.
- Mantener nombres de tests descriptivos y orientados al comportamiento.

## Services

Las pruebas de services deben validar:

- Reglas de negocio.
- Validaciones propias del caso de uso.
- Llamadas esperadas a repositories o dependencias mockeadas.
- Excepciones de negocio, como `ResourceNotFoundException`, `BadRequestException` o similares.
- Conversión correcta entre entity, DTO y response cuando aplique.

Los services deben probarse con mocks usando Mockito.  
No deben depender de una base de datos real.

## Controllers

Las pruebas de controllers deben validar:

- Status HTTP esperado.
- Request body y response body.
- Validaciones con `@Valid`.
- Manejo correcto de errores.
- Llamada al service correspondiente.

Los controllers deben probarse como unidad de la capa web, preferentemente con `@WebMvcTest` y mocks del service.

## Repositories

No crear tests de repositories por defecto.

No testear métodos heredados de Spring Data JPA como:

- `findAll`
- `findById`
- `save`
- `deleteById`

Solo probar repository si existe una query personalizada importante y el enunciado lo justifica.

## Mappers

Testear mappers solo si tienen lógica relevante.

Si el mapper solo copia campos simples, no es obligatorio testearlo de forma aislada si ya queda cubierto desde service o controller.

## Cobertura

La cobertura mínima esperada es:

- `service`: 80% o más.
- `controller`: 80% o más.

La cobertura debe servir como guía, pero no reemplaza buenos casos de prueba.

No escribir tests vacíos o artificiales solo para subir el porcentaje.

## Fixtures compartidos para tests de integración (MySQL)

Los tests que necesitan datos reales contra MySQL 8 (Testcontainers) parten de `AbstractDomainMySqlIntegrationTest` (paquete `support`). Su `createAccount(...)` es la forma de crear una cuenta de test en los tests nuevos: delega en `StudentAccountFixtures`, y borra la cuenta al terminar cada test. Algunos tests anteriores (por ejemplo `HoldCommandsMySqlIntegrationTest`, `LifeHoldServicesMySqlIntegrationTest`, `LifeHoldMySqlIntegrationTest` y `RankingSummaryIntegrationTest`) todavía arman sus cuentas a mano; se migran cuando se toquen, no hace falta hacerlo de golpe. Si el dominio escribe filas propias atadas a la cuenta (ledger, holds, ítems, outbox), se sobreescribe `deleteDomainData` para borrarlas antes que la cuenta. Ese borrado incluye `coins_ledgers` y `lives_ledgers`, y es válido **solo en los fixtures de test**, contra la base de prueba: para la aplicación los ledgers son inmutables (nunca `UPDATE` ni `DELETE`, ver `CLAUDE.md`), y ningún código de `src/main` ni test de comportamiento los borra. No se reimplementa la lista de cuentas ni el `@AfterEach`.

Fixtures disponibles, todos pasan por el servicio real (nunca `INSERT` a mano en las tablas del dominio):

| Fixture | Qué deja armado | Flags que necesita |
|---|---|---|
| `StudentAccountFixtures` | cuenta persistida, con un customizer opcional para fijar estado | ninguno |
| `CoinsCreditFixtures` | crédito de monedas por desafío (`CHALLENGE_CREDIT`) con su outbox | `app.coins.writer.enabled` |
| `LifeHoldFixtures` | hold de vida `PENDING` con una vida reservada | `app.lifeholds.enabled`, `app.lives.writer.enabled` y un bean `InventoryItemService` (`app.inventory.writer.enabled` para el real, o un mock) |
| `ChallengeReservationFixtures` | reserva de desafío: hold `PENDING` + ítems equipados aplicables | `app.lifeholds.enabled`, `app.lives.writer.enabled`, `app.inventory.writer.enabled`, `app.challenges.reservations.enabled` |
| `InventoryItemFixtures` | ítem en un estado conocido, por dos caminos reales. Por mensajes: `buyAndEquipItem` compra (`ITEM_CONFIRMED`) y equipa (`ITEM_EQUIP_REQUESTED`) con los handlers; el test pasa `trackEvent` para borrar los `processed_events`. Por servicios: `createAvailable`, `createEquipped`, `reserve` y `createConsumed` (un ítem de 2 cargas vuelve a `AVAILABLE`); reciben el `TransactionTemplate` y se llaman **fuera** de una transacción, una por paso. Limitación: sin `applicable_challenge_scope` (la API real no lo permite; depende de una decisión pendiente con Mercado sobre el catálogo de ítems). `deleteItemsOf` limpia sus filas y los dos outbox | `app.inventory.writer.enabled` |

Cada fixture tiene su `*FixturesIntegrationTest`, que sirve de ejemplo de uso. El evento de equipar de `InventoryItemFixtures` queda en `outbox_events` con el id de la **cuenta** (el de compra, con el del ítem): la limpieza de `deleteDomainData` tiene que borrar por los dos (`InventoryItemFixtures.deleteItemsOf` lo hace). Los flags de `src/main/resources/application.properties` no aplican en tests (el `application.properties` de `src/test/resources` los tapa): cada test los declara con `@TestPropertySource`, y dos tests con exactamente los mismos comparten contexto de Spring.

Una clase **nueva** con `accounting.messaging.consumers-enabled=true` necesita su propio grupo (`accounting.messaging.consumer-group-id`) y su propio broker, para no repartirse particiones con otros contextos cacheados (ejemplo: `AbstractChallengeKafkaFlowMySqlIntegrationTest`). **Deuda conocida:** `HoldCommandsKafkaIntegrationTest` e `InboundEventsListenerIntegrationTest` usan el grupo por defecto y el broker de `AbstractKafkaIntegrationTest`, y son dos contextos distintos (sus propiedades difieren) que comparten ese grupo y ese broker, así que se reparten las particiones; se resuelve dándoles grupo propio.

Cuidado con `StudentAccountFixtures`: no aplica las vidas iniciales del alta, y su customizer fija saldo o vidas sin escribir ningún asiento en el ledger. Una cuenta armada así no concilia contra su ledger: no usarla en tests de conciliación (para eso, acreditar con `CoinsCreditFixtures`).

## Comandos

Ejecutar tests:

```bash
./mvnw test