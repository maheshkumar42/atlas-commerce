#!/bin/bash
# Copies the emails from the database of the core to the notification service.
#
# Run it once, after the first start of the new service, and only when the old version of Atlas
# has stopped. It deletes nothing, and running it again changes nothing.
set -euo pipefail

docker compose exec -T postgres bash -euo pipefail -c '
  pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --data-only --inserts --on-conflict-do-nothing \
      --table notifications.order_customer --table notifications.notification |
    psql -v ON_ERROR_STOP=1 -q -U "$POSTGRES_USER" -d notifications --single-transaction -o /dev/null
  echo "The notification service now has this many emails:"
  psql -qtA -U "$POSTGRES_USER" -d notifications -c "SELECT count(*) FROM notifications.notification"'
