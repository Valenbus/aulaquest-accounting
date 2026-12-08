---
name: nueva-entidad
description: Crea una entidad JPA nueva de Accounting (clase Java en domain y su repositorio en infrastructure), por ejemplo StudentAccount o InventoryItem, con PK CHAR(36), campos de auditoría, baja lógica, @Version más lock pesimista donde corresponda y su test. No escribe el SQL de la tabla (para eso está migracion-mysql). No usar para asientos de coins_ledgers o lives_ledgers (para eso está nuevo-asiento-ledger).
---

# nueva-entidad

## Jerarquía de reglas

- Manda el `CLAUDE.md` del proyecto. Si algo de este skill choca con él, gana el `CLAUDE.md`.
- Los detalles (campos, tipos, relaciones) salen del modelo de Accounting, buscando la tabla con grep. El archivo no se lee entero. El `CLAUDE.md` lo ubica en `tpi-accounting/docs/accounting-modelo.md`; confirmar dónde está realmente, porque figura en sus pendientes.
- Si el modelo contradice al `CLAUDE.md`, se sigue el `CLAUDE.md` y se le avisa la diferencia al usuario.
- Si el tema está en "Pendientes" del `CLAUDE.md`, o la regla no está clara, preguntar. No inventar reglas de negocio.

## Antes de escribir código

1. Correr `no-pisar-trabajo`.
2. Explorar y proponer un plan. No escribir código hasta que el plan esté aprobado.
3. Si la entidad necesita tabla nueva, el script va con `migracion-mysql` en la misma tarea.
4. Este skill es solo para entidades nuevas. Si la tarea es modificar una entidad/tabla ya existente (por ejemplo agregar un campo), no alcanza con esto: ver `migraciones-flyway`, sección "Modificar una tabla existente" (son cuatro cambios que van juntos: el `ALTER`, el campo en la entidad, la columna en `<tabla>_audit` y recrear el trigger de auditoría).

## Ubicación (capas del `CLAUDE.md`)

Paquete base del repo: `ar.edu.utn.frc.tup.p4`. Paquetes por dominio y, dentro de cada uno, las capas:

```
<dominio>.domain          -> entidad, enums, invariantes del modelo
<dominio>.infrastructure  -> repositorio Spring Data, adaptadores
<dominio>.application     -> casos de uso
<dominio>.api             -> controllers
```

El esqueleto actual tiene `controllers/`, `dtos/` y `configs/` en la raíz, que no siguen esas capas.
**[TODO: Verificar con el equipo. Esta estructura se vio en el clon local y puede quedar desactualizada si se refactorizan los paquetes; revisarla en el repo antes de asumirla.]**
Preguntar si esos paquetes se migran o se conviven; no reorganizar por cuenta propia.

## Checklist obligatorio (toda entidad)

- [ ] Clase, campos y paquetes en inglés. Tabla y columnas en `snake_case`.
- [ ] **PK:**
  - Todas las entidades de negocio (`student_accounts`, `coins_ledgers`, `lives_ledgers`, holds, inventario) usan `id CHAR(36)` (UUID), mapeado en Java como `String` o `UUID`. Si se usa `UUID`, verificar que la columna quede como `CHAR(36)`. Cómo se genera el UUID se define en el plan.
  - La única excepción es `outbox_events`: `id BIGINT AUTO_INCREMENT` (`Long`, `GenerationType.IDENTITY`), porque necesita orden estricto de publicación.
- [ ] **Campos de auditoría** en todas las tablas, incluidos los ledgers, `outbox_events` y `processed_events`: `created_datetime`, `created_user`, `last_updated_datetime`, `last_updated_user` e `is_active`.
  - `created_user` y `last_updated_user` son `CHAR(36)`, el mismo tipo que `X-User-Id`.
  - En los ledgers, `is_active` y los `last_updated_*` no se modifican nunca después del insert, porque eso sería un UPDATE sobre una tabla inmutable.
- [ ] **Tabla espejo `<table>_audit`** con los mismos campos + `version`, también para los ledgers. El SQL lo escribe `migracion-mysql`.
- [ ] **Baja lógica real:** `is_active` siempre; `deleted_datetime` es opcional (CLAUDE.md) y va solo si los registros de la tabla se dan de baja lógica (en cuentas, también `deletion_reason`). Nunca DELETE. La única excepción documentada es el job de limpieza del outbox.
- [ ] Fechas con `LocalDate`, `LocalDateTime` o `ZonedDateTime`, nunca `String`. Columnas con sufijo `_date` (fecha) o `_datetime` (fecha y hora).
- [ ] FK con nombre `<tabla>_id`. Ledgers, holds e inventario cuelgan de la cuenta por `account_id`, que apunta a `student_accounts.id`.
- [ ] Bean Validation en los campos (`@NotNull`, `@PositiveOrZero`, etc.).

## Checklist de `StudentAccount`

- [ ] **Alumno y curso-cohorte:** columnas `student_id` y `course_cohort_id`, ambas `CHAR(36)`, con propiedades Java `studentId` y `courseCohortId`. `courseId` es el nombre que se usa en las rutas HTTP; en la base y en la entidad el campo es `course_cohort_id` / `courseCohortId`.
- [ ] **Unicidad en la base, no solo en código:** `@UniqueConstraint(columnNames = {"student_id", "course_cohort_id"})`. La PK es el `id` propio de la cuenta, no ese par.
- [ ] **Saldos persistidos y mapeados:** `totalBalance`, `reservedBalance`, `currentLives`, `reservedLives` y `totalLivesLost`.
  - `reservedBalance` y `reservedLives` son **obligatorios**: sobre ellos funciona el mecanismo de reservas en dos fases. Se actualizan en la misma transacción que el hold que los cambia. Su valor tiene que coincidir siempre con la suma de los holds `PENDING` de la cuenta; nunca se llevan como un contador aparte que se ajusta en paralelo.
  - `totalBalance` puede quedar negativo por reversiones. `reservedBalance`, `reservedLives`, `currentLives` y `totalLivesLost` nunca son negativos (`@PositiveOrZero`).
- [ ] **Concurrencia: `@Version` y además lock pesimista.** Toda escritura sobre `StudentAccount` lee la cuenta con un lock pesimista, para evitar carreras entre holds concurrentes. Por ejemplo, un método del repositorio con `@Lock(LockModeType.PESSIMISTIC_WRITE)`, o `SELECT ... FOR UPDATE`. Todo caso de uso que modifica la cuenta usa ese método. En el archivado de curso, el lock es por cuenta y no global.
- [ ] **Desactivación** (`is_active = false`): `reservedBalance` y `reservedLives` pasan a 0; `totalBalance`, `currentLives` y `totalLivesLost` quedan en su último valor. Se completan `deleted_datetime` y `deletion_reason` (`STUDENT_UNENROLLED` o `COURSE_ARCHIVED`).
- [ ] **Alta:** la cuenta nunca se crea por pedido explícito (no existe `POST /accounts`). Siempre nace del evento de matriculación de Cursos.

## Otras entidades

- **Holds** (`coin_holds` y el equivalente de vidas): solo puede haber un hold `PENDING` por cuenta + orden, garantizado con una restricción única en la base. Las transiciones válidas salen solo de `PENDING`. Ver la sección "Holds" del `CLAUDE.md`.
- **Inventario:** `CONSUMED` es terminal. `reserved_challenge_id` y `consumed_challenge_id` no pueden tener valores contradictorios.

## Lo que NO va en la entidad

- `availableBalance`: no se persiste. Se calcula como `totalBalance - reservedBalance` al armar la respuesta.
- Derivados calculables (3FN). Los valores persistidos por diseño son `totalBalance`, `currentLives` y `totalLivesLost`, y para las reservas `reservedBalance` y `reservedLives`.
- Nada de lo que Accounting no hace (sección "Qué NO hace" del `CLAUDE.md`): catálogo de ítems, reglas de subasta, matrícula, XP, insignias, ranking.

## Pendiente del `CLAUDE.md`: preguntar antes de asumir

- Qué valor fijo se guarda en `created_user` y `last_updated_user` cuando no hay ninguna persona detrás (consumers de Kafka, jobs). El tipo ya está definido (`CHAR(36)`); lo que falta es el valor (por ejemplo, un UUID fijo que signifique "sistema").

## Test obligatorio

No se entrega la entidad sin su test:
- **Repositorio:** persiste con PK `CHAR(36)`, respeta la unicidad `student_id + course_cohort_id` y completa los campos de auditoría.
- **Saldos:** `reservedBalance` y `reservedLives` se persisten y se leen bien, y ninguno de `reservedBalance`, `reservedLives`, `currentLives` o `totalLivesLost` acepta valores negativos.
- **`@Version`:** actualizar con una versión vieja falla (`ObjectOptimisticLockingFailureException`).
- **Lock pesimista:** el método que usan las escrituras aplica `PESSIMISTIC_WRITE`. Si con la base de tests no se puede probar la concurrencia real, dejarlo explícito en el plan.
- **Desactivación:** deja las reservas en 0, conserva los totales y completa `deleted_datetime` y `deletion_reason`.
- Tests unitarios de las invariantes que viven en la entidad.

Seguir el estilo de los tests de `src/test/java/ar/edu/utn/frc/tup/p4/`. Si se usa un slice como `@DataJpaTest`, verificar que compile con el `pom.xml` actual, que usa Spring Boot 4.0.0.
**[TODO: Verificar con el equipo. Es la versión que figura hoy en el `pom.xml` del clon local; confirmarla antes de apoyarse en APIs de esa versión.]**
Si falta una dependencia, preguntar antes de agregarla.

Correr los tests con `./mvnw verify`, con el wrapper y parado en `tpi-accounting/` (sección "Comandos" del `CLAUDE.md`). La tarea termina con los tests pasando.

## Al terminar

Explicar en lenguaje simple qué se hizo y por qué (campos, restricciones, decisiones).
