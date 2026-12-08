# Pedidos de reserva de Motor

Fixtures para `ItemEffectContractMySqlIntegrationTest`: el cuerpo de
`POST .../courses/{courseId}/challenge-reservations` tal como lo arma Motor,
ya con la traduccion de efectos. El del escudo se copio de `tpi-engine-challenge`
(solo lectura), archivo
`src/test/java/ar/edu/utn/frc/tup/p4/shared/integration/market/GatewayChallengeReservationClientTest.java`.
Ultimo commit de ese archivo: `f4cf72a`; `develop` de Motor al copiarlo:
`b91e5d2` (2026-10-19).

- `reservation-allowing-shield.json`: el cuerpo que espera el test
  `sendsTheCompleteReservationBodyWithTheAttemptIdentityAndTranslatedEffects`,
  con entrada `SHIELD` y salida `["ABSORB_FAILURE"]` (Motor PR #319,
  tpi-engine-challenge#313).
- `reservation-allowing-boost-xp.json`: derivado a mano del anterior, con
  `["BOOST_XP"]`. Ningun test de Motor tiene un cuerpo con `BOOST_XP`: no es una
  copia.

`student_id` y `challenge_id` son los marcadores `__STUDENT_ID__` y `__ATTEMPT_ID__`:
el test los reemplaza por la cuenta que crea y un id de intento nuevo. Son copias
atadas a un commit: no prueban a Motor en vivo.

- `reservation-exam.json` y `reservation-not-exam.json`: derivados a mano, con
  `"is_exam": true` y `false` y el filtro `unrestricted()` de Motor
  (`items_allowed` true, `allowed_effects` vacio, `max_items` null). Salen de los
  tests `sendsReportedExamStatusAndOmitsItWhenUnknown` y
  `sendsAnExplicitFalseExamStatus` (Motor PR #337), mismo archivo de Motor.
  Ultimo commit del archivo: `d9670bf`; `develop` de Motor: `81b6cdd`
  (2026-10-24). Esos tests verifican `is_exam` campo por campo, no el cuerpo
  entero: no son copias. Que Motor omita el campo cuando Roadmap no lo informa
  lo fija el test de cuerpo completo (sin `is_exam`), que respalda a los
  fixtures `reservation-allowing-*`.
