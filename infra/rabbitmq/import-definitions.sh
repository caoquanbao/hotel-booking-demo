#!/bin/sh
# One-shot: imports the messaging topology (exchanges, consumer queues, DLQs, bindings) through the management API
# before any service starts, so events published before a consumer is up are queued instead of dropped as
# unroutable. Definitions are imported over HTTP rather than at broker boot because a boot-time definitions file
# replaces the default user, and user credentials must come from the environment, not from a file in the repo.
# Importing is idempotent: existing objects with the same arguments are left as they are.
set -eu
: "${RABBITMQ_USERNAME:?}" "${RABBITMQ_PASSWORD:?}"
url="http://rabbitmq:15672/api/definitions"
for i in $(seq 1 30); do
  if curl -fsS -u "${RABBITMQ_USERNAME}:${RABBITMQ_PASSWORD}" -H 'content-type: application/json' \
       -X POST --data-binary @/definitions.json "$url" -o /dev/null; then
    echo "rabbitmq topology imported"
    exit 0
  fi
  echo "waiting for rabbitmq management API ($i)"
  sleep 2
done
echo "could not import rabbitmq topology" >&2
exit 1
