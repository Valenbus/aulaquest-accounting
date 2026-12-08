# Plan: paginación del lado del servidor

> **Estado (2026-11-23): implementado** en tpi-accounting#574, mergeada el 2026-11-22. Queda como registro del plan; los endpoints y sus filtros están en `docs/app_doc/endpoints.md`.

> Origen: auditoría de paginación del 2026-11-21 sobre `develop` (`2291e860`) y el front (`2026-PIV-TPI-FE`, `fa5d6b98cc`).
> Objetivo: que el front pida una página por vez y deje de leer todas las páginas para filtrar, sumar y paginar en memoria.

## Contexto

Los endpoints paginados de Accounting ya paginan en la base (`LIMIT/OFFSET` con orden fijo y tamaño máximo). El front igual lee hasta 10 o 20 páginas y pagina en memoria en tres pantallas, porque al backend le faltan filtros y totales:

| Pantalla del front | Por qué lee todo | Dueño |
|---|---|---|
| Movimientos del equipo docente (`staff-economy-page.component.ts:440`) | Varios tipos combinados con OR; dirección y rango de montos; compra o cofre | Accounting (los tres primeros), Mercado (cofre) |
| Historial de un alumno en el panel docente (`:648`) | Calcula saldo, ganado y gastado sumando todo el curso (`studentFigures`) | Accounting |
| Billetera del alumno (`wallet-movements.component.ts:229`) | Junta monedas, vidas e ítems por transacción; totales del período; XP de Roadmap; cofre de Mercado; búsqueda por título traducido | Accounting (unión y totales), Roadmap (XP), Mercado (cofre), front (búsqueda) |

Además, `GET .../items` devuelve los `CONSUMED`, que el front descarta (`accounting-mapper.ts:137`). Ese inventario no se pagina a propósito: la mochila necesita todas las unidades libres.

Descartados en la segunda revisión: timeline, conciliaciones, coin holds, resultado de un intento y cuentas activas del ajuste manual.

## Reglas

- Leer `CLAUDE.md`, sobre todo "Integración con el API Gateway" y "Normas de la cátedra, Backend".
- Todo cambio es **aditivo**: parámetros opcionales y endpoints nuevos. Sin parámetros nuevos, cada endpoint responde igual que hoy, así se mergea sin coordinar el despliegue con el front.
- Rama `feature/*` desde `origin/develop` actualizado, PR a `develop`, un commit por paso con su test. Antes de tocar archivos existentes, correr el skill `no-pisar-trabajo`: hay PRs abiertas sobre monedas y vidas (#558, #559).
- Cada endpoint nuevo: fila en `EndpointPermissionMatrixTest`, record HTTP en `SnakeCaseContractTest`, `docs/api_doc/swagger.json` regenerado y, si hay un código de error nuevo, su fila en `error-catalog.md`.
- Verificación: `./mvnw verify` directo, después el `revisor` y el skill `verificar-antes-de-pr`.

## Decidir antes de programar

- **D1, dirección y monto de una transacción:** ¿se comparan con el neto de monedas de la transacción o con el monto de la parte que muestra la fila? El front hoy usa la parte que muestra (`coinsAmountOf`). Propuesta: el neto de monedas de la transacción.
- **D2, combinar filtros con OR:** propuesta, un parámetro `match=any` (por defecto `all`, que es lo de hoy) que combina `resource` y `movement_type` con OR.
- **D3, billetera del alumno:** un `GET .../me/movements` agrupado por transacción, o filtros en cada uno de los tres historiales. Propuesta: el endpoint unido, que reusa `CourseMovementsSql`.
- **D4, totales de la billetera:** fijar con el front la semántica de `summarizeMovements` (una devolución neta contra lo gastado, una corrección de nota solo contra lo ganado) antes de llevarla al back.
- **D5, cofre o compra:** esperar a Mercado (ver su issue). Mientras tanto el front resuelve solo las órdenes de la página.
- **D6, XP en la billetera:** con el filtro de período de Roadmap, el front lee un período acotado y lo mezcla. Otra opción es mostrar XP aparte. La decisión es del front.

### Decisiones tomadas al implementar (2026-11-21)

Se aplicó lo propuesto, a pedido de correr el plan completo. Quedan para revisar en el PR:

- **D1:** neto de monedas de la transacción con `group=transaction`; por asiento, el monto del asiento. Una transacción o asiento sin monedas no pasa un filtro de monedas.
- **D2:** `match=any|all`, por defecto `all`.
- **D3:** endpoint unido `GET .../me/movements`, con los filtros de la cohorte salvo `student_id` y `requested_by`.
- **D4:** los totales usan la semántica del resumen de la cohorte (una reversión resta del lado que revierte), que coincide con cómo el front netea las devoluciones en `summarizeMovements`. Lo que el front suma aparte (XP, títulos) queda en el front.
- **P3, ruta:** `GET .../courses/{courseId}/economy/students/{studentId}/summary`, dentro del controller de economía de la cohorte (mismo flag, permiso y autorización docente que `economy/movements`), en vez de `.../accounts/{studentId}/economy-summary`.
- **P4, permisos:** la ruta lleva `accounting.coins-self.read`; el servicio exige además `accounting.lives-self.read` y `accounting.inventory-self.read`, porque la lista muestra los tres ledgers. No se declara un permiso nuevo en Compose.

## Pasos

### P1 · Chico · `GET .../items` con filtro `status`

- Agregar `status` opcional y repetible a `/me/items` y `/{studentId}/items` (`InventoryQueryController`, `InventoryQueryServiceImpl`, `JpaInventoryItemRepository.findViewsByAccountId`). Sin el parámetro, todo sigue igual.
- Un valor desconocido responde 400 `VALIDATION_*`, igual que el resto del inventario.
- Queda afuera `equip-summary`: lo consume Roadmap y hay que confirmar con ellos si los `CONSUMED` le sirven.
- **Test:** con `status=AVAILABLE&status=EQUIPPED` no viene ningún `CONSUMED`; sin parámetro vienen todos menos `REVOKED`.

### P2 · Mediano · `GET .../economy/movements`: OR, dirección y montos

- `match=any|all` (D2) en `CourseMovementsFilter` y `CourseMovementsSql.matches`.
- `direction=CREDIT|DEBIT`, `min_amount` y `max_amount` (enteros, en valor absoluto, según D1). Con `group=transaction` se filtra la transacción; por asiento, el asiento. Una transacción sin monedas no pasa si hay dirección o montos, como hoy en el front.
- Validación: `min_amount <= max_amount`, montos `>= 0`, 400 si no.
- **Test:** cada filtro solo y combinado, por asiento y por transacción; `total_elements` cuenta lo filtrado.

### P3 · Mediano · Totales por alumno para el panel docente

- `GET .../courses/{courseId}/accounts/{studentId}/economy-summary?from&to`: saldo actual, monedas ganadas y gastadas en la ventana (por defecto, todo el curso). Autorización igual que `economy/summary` (staff de la cohorte); el `studentId` se acota por `studentId + courseId`.
- Reusar las sumas de `CourseEconomyRepository` con el alumno como filtro, nunca sumando cursos distintos.
- **Test:** coincide con la suma de sus movimientos; otra cohorte responde 404 como una cuenta inexistente.

### P4 · Grande · Billetera del alumno: historial unido y resumen

- `GET .../me/movements` (D3): las filas de monedas, vidas e ítems del alumno de `X-User-Id`, con `group=transaction`, `resource`, `movement_type`, `match`, `direction`, montos, `from`, `to`, `page` y `size`. Reusa `CourseMovementsSql` con el alumno fijo.
- `GET .../me/economy-summary?from&to`: los totales del período según D4.
- Sin XP: el XP es de Roadmap y lo sigue mezclando el front (D6).
- **Test:** la ruta `/me` nunca toma un `student_id` del cliente; mismo contenido que los tres historiales para una misma ventana.

## Lo que pasa con el front y los otros equipos

- Front: [tpi-accounting#569](https://github.com/2026-P4-BE/tpi-accounting/issues/569), cambios en las pantallas de Accounting (leer una página con los filtros nuevos, dejar `readAllPages`).
- Mercado: [tpi-market#437](https://github.com/2026-P4-BE/tpi-market/issues/437), filtro `order_ref` repetible en `sales/history` y `/orders`, y propuesta de informar el tipo de orden en el hold.
- Roadmap: [tpi-roadmap#505](https://github.com/2026-P4-BE/tpi-roadmap/issues/505), filtro de período (`from`, `to`) en `xp-history`.

## Terminado cuando

- [ ] P1 a P4 mergeados con sus tests, o con la razón por la que se descartaron anotada en el PR.
- [ ] D1 a D4 anotadas en el PR que las usa.
- [ ] `swagger.json` y `error-catalog.md` al día; issue del front actualizada con los parámetros finales.
