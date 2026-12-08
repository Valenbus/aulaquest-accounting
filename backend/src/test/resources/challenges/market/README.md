# Mensajes de Mercado en `market.events`

Fixtures para `ItemEffectContractMySqlIntegrationTest`. Se copiaron de
`tpi-market` (solo lectura), archivo
`src/test/java/ar/edu/utn/frc/tup/p4/dtos/events/ItemConfirmedPayloadDtoTest.java`.
Ultimo commit de ese archivo: `58129b0`; `develop` de Mercado al copiarlos:
`e20584e` (2026-10-19).

Desde el 2026-11-07 no son copias exactas de lo que publica hoy Mercado, sino
del contrato acordado para el merge coordinado con Accounting (esta rama y la
PR tpi-market#371):

- `usable_in_exams` (booleano obligatorio, tpi-market#352): se agrego en los dos
  mensajes, en `true` (la #371 lo manda siempre, y en `true` en los boosts).
- `applicable_challenge_scope` es obligatorio en todo item, tambien en los
  boosts (tpi-market#379). El `develop` de Mercado y la #371 todavia lo mandan
  en `null` en `BOOST_XP` y `BOOST_COINS`; la #379 les pide completarlo en la
  misma #371. Hasta ese cambio, Accounting rechaza esos boosts con
  `ITEM_CREDIT_FAILED` e `INVALID_ITEM`.

- `item-confirmed-shield.json`: el payload del builder `shield()` del test (los
  12 campos del cable de ese commit, en su orden, mas `usable_in_exams`):
  `item_type` `SHIELD` y `effect` `ABSORB_FAILURE`, con `max_charges` 3. Un
  valor distinto del original: `applicable_challenge_scope` es `ALL` y no
  `PRACTICAL_ONLY`, para que el escudo aplique al desafio `THEORETICAL` del
  pedido de Motor guardado en `../motor-reservation/`.
- `item-confirmed-boost-xp.json`: el payload del test de deserializacion
  (`item_type` `BOOST_XP`, `effect` `BOOST_XP`), con `applicable_challenge_scope`
  `ALL` (en el original, `null`) y `usable_in_exams`.

El test de Mercado solo tiene el payload. El sobre (`event_id`, `event_type`,
`event_version`, `timestamp`, `producer`) se completo a mano con el formato de
`contratos-kafka`, con el producer `market-service` que Mercado publica. El test
de Accounting solo usa el `payload`, y le reemplaza `student_id`, `course_id` y
`order_id` por los de la cuenta que crea.

Son copias atadas a un commit: no prueban a Mercado en vivo.
