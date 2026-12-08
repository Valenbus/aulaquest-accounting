#!/bin/bash
# Crea en el Kafka de desarrollo los topicos que usa Accounting, igual que
# event-bus/init-topics.sh de tpi-system-compose en el bus real: el broker no
# crea topicos solo, asi que uno mal escrito falla en dev en vez de aparecer.
# Mismos nombres, 3 particiones y replicacion 1. Si Accounting empieza a usar
# un topico nuevo (AccountingTopic o InboundTopic), se suma aca.
set -euo pipefail

BOOTSTRAP="${KAFKA_BOOTSTRAP:-accounting-kafka:29092}"

topics=(
  "accounting.events"
  "accounting.events.DLT"
  "courses.events"
  "courses.events.DLT"
  "challenges.events"
  "challenges.events.DLT"
  "market.events"
  "market.events.DLT"
  "administration.events"
  "administration.events.DLT"
)

for topic in "${topics[@]}"; do
  /opt/kafka/bin/kafka-topics.sh --create --if-not-exists \
    --bootstrap-server "${BOOTSTRAP}" \
    --topic "${topic}" \
    --partitions 3 \
    --replication-factor 1
done

echo "Topicos de Accounting listos: ${#topics[@]}"
