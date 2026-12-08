# Fila de equipamiento `ALL_CHALLENGES` (contrato con el front, tpi-accounting#470)

## Resumen

`EquipmentRow` pasa de dos filas a tres. Que un ítem entre en exámenes no lo decide la fila: lo decide `usable_in_exams`, que en el front se marca con una "E" en el ícono.

| Fila             | En pantalla        | Texto                                     | Admite                                          | Entra en                      |
| ---------------- | ------------------ | ----------------------------------------- | ----------------------------------------------- | ----------------------------- |
| `PRACTICAL`      | Prácticos          | Ítems para desafíos prácticos.            | alcance `ALL` o `PRACTICAL_ONLY`                | desafíos prácticos            |
| `THEORETICAL`    | Teóricos           | Ítems para desafíos teóricos.             | alcance `ALL` o `THEORETICAL_ONLY`              | desafíos teóricos             |
| `ALL_CHALLENGES` | Todos los desafíos | Ítems para desafíos prácticos y teóricos. | alcance `ALL`                                   | desafíos prácticos y teóricos |

En cualquier fila, un examen (`is_exam = true`) reserva el ítem solo si `usable_in_exams = true`. Esa regla es la que ya tiene la PR.

## Contrato

### `EquipmentRow`

```java
public enum EquipmentRow {
    PRACTICAL,
    THEORETICAL,
    ALL_CHALLENGES;
}
```

### `EquipmentRow.admits(scope)`

| Fila             | Admite                                 |
| ---------------- | -------------------------------------- |
| `PRACTICAL`      | `ALL`, `PRACTICAL_ONLY`                |
| `THEORETICAL`    | `ALL`, `THEORETICAL_ONLY`              |
| `ALL_CHALLENGES` | `ALL`                                  |

Si la fila no admite el ítem, la respuesta es `ROW_NOT_ALLOWED` en `rejected`, igual que ahora.

### Reserva (`ChallengeItemSelector`)

Para un desafío con `content_type` (`PRACTICAL` / `THEORETICAL`) e `is_exam`, un ítem `EQUIPPED` entra si:

1. La fila aplica:
   - `PRACTICAL` con `content_type = PRACTICAL`.
   - `THEORETICAL` con `content_type = THEORETICAL`.
   - `ALL_CHALLENGES` siempre.
2. Y, si `is_exam = true`, además `usable_in_exams = true`.

No cambia:

- Uno por efecto entre todas las filas que entran al desafío. Ahora son la fila del `content_type` y `ALL_CHALLENGES`. El más antiguo va primero (`SELECTION_ORDER`).
- La política del profesor (efectos permitidos, tope) se aplica después.

### API

- `PUT .../accounts/me/items/equipped`: `row` acepta `ALL_CHALLENGES`.
- `GET` de inventario y `equip-summary`: `equipped_row` puede venir con `ALL_CHALLENGES`.
- `EquipSelectionResponse.items[].row`: también puede traer `ALL_CHALLENGES`.
- Comando Kafka de equipar: el `row` opcional acepta `ALL_CHALLENGES`. Sin `row`, cada ítem va a la fila de su alcance: `ALL` a `ALL_CHALLENGES`, `PRACTICAL_ONLY` a `PRACTICAL` y `THEORETICAL_ONLY` a `THEORETICAL` (`EquipmentRow.defaultRowFor`).

### Base de datos

- `inventory_items.equipped_row`: `ALL_CHALLENGES` se suma al `ENUM`, también en la tabla espejo (por `SchemaConformanceTest`), en `V20261108003100__inventory_items_all_challenges_row.sql`.
- `CHECK` nuevo `chk_inventory_items_all_challenges_row`: `equipped_row = 'ALL_CHALLENGES'` solo con `applicable_challenge_scope = 'ALL'`.
- `applicable_challenge_scope` pasa a `NOT NULL`, sin `DEFAULT`: las filas con `NULL` pasan a `ALL` en la misma migración.
- Migración de datos: no hace falta. Los ítems que hoy están en `PRACTICAL` o `THEORETICAL` siguen funcionando igual.

### AsyncAPI

- Va en la 2.32.0, la misma versión de `usable_in_exams`.
- Documentar el valor nuevo de `row` / `equipped_row` y la regla de la reserva.

## Front (`2026-PIV-TPI-FE`, rama `feature/equip-usable-in-exams`)

El front ya tiene:

- `BACKEND_EQUIPMENT_ROWS = ['PRACTICAL', 'THEORETICAL', 'ALL_CHALLENGES']`, con 3 lugares por fila (9 en total).
- Las mismas reglas de `admits` y de reserva (`equip-layout.ts`, `item-use.ts`).
- Al equipar un ítem general sin elegir fila, el front busca lugar primero en Todos los desafíos.
- La "E" en los ítems con `usable_in_exams = true`.

Hasta que el backend acepte `ALL_CHALLENGES`, el `PUT` de equipar rechaza esa fila con `ROW_NOT_ALLOWED`. Por eso esta PR y el front tienen que mergearse juntos, el mismo día que Mercado (tpi-market#352).

## Decisión (2026-11-07)

Todo ítem tiene alcance: `ALL`, `PRACTICAL_ONLY` o `THEORETICAL_ONLY`. El comando Kafka sin `row` manda cada ítem a la fila de su alcance, así que un `ALL` va a `ALL_CHALLENGES`. El alcance es obligatorio: `ITEM_CONFIRMED` sin alcance se responde `ITEM_CREDIT_FAILED` con `INVALID_ITEM`, y la columna es `NOT NULL`.
