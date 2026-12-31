#!/bin/bash
# Moves the tables of a service from the database of the core to its own database.
#
#   scripts/move-service.sh fulfillment
#
# Stop the core first, and start the new service once, so that its tables exist. The new core does
# not start before this script has finished. The old tables stay, with "_moved" after their name.
set -euo pipefail

service=${1:-}
case $service in
  payments) topic=atlas.payments ;;
  fulfillment) topic=atlas.shipments ;;
  # It has no events.
  catalog) topic= ;;
  *)
    echo "Usage: $0 payments|fulfillment|catalog" >&2
    exit 1
    ;;
esac

docker compose exec -T -e SERVICE="$service" -e TOPIC="$topic" postgres bash -euo pipefail -c '
  old() { psql -v ON_ERROR_STOP=1 -qtA -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"; }
  new() { psql -v ON_ERROR_STOP=1 -qtA -U "$POSTGRES_USER" -d "$SERVICE" "$@"; }
  stop() { echo "$1" >&2; exit 1; }

  tables=$(old -c "SELECT tablename FROM pg_tables WHERE schemaname = \$\$$SERVICE\$\$ ORDER BY 1")
  if [ -z "$tables" ]; then
    echo "There is nothing to move."
    exit
  fi
  if [ "$(old -c "SELECT count(*) FROM pg_stat_activity
      WHERE datname = current_database() AND application_name LIKE \$\$PostgreSQL JDBC%\$\$")" != 0 ]; then
    stop "The core is still running. Stop it first, so that nothing changes during the move."
  fi
  # Otherwise, a new event could overtake an old one of the same order.
  if [ "$(old -c "SELECT count(*) FROM platform.outbox_event
      WHERE sent_at IS NULL AND topic = \$\$$TOPIC\$\$")" != 0 ]; then
    stop "Some events are not in Kafka yet. Start the old core with Kafka for a minute, and stop it again."
  fi
  if [ -z "$(old -c "SELECT 1 FROM pg_database WHERE datname = \$\$$SERVICE\$\$")" ]; then
    stop "Create the database first. Run create-databases.sh, as described in that file."
  fi
  for table in $tables; do
    if [ -z "$(new -c "SELECT to_regclass(\$\$$SERVICE.$table\$\$)")" ]; then
      stop "Start the new service first, because it creates the tables."
    fi
  done

  pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --data-only --rows-per-insert 1000 --on-conflict-do-nothing \
      --schema "$SERVICE" | new --single-transaction -o /dev/null

  new -c ANALYZE
  for table in $tables; do
    before=$(old -c "SELECT count(*) FROM $SERVICE.$table")
    after=$(new -c "SELECT count(*) FROM $SERVICE.$table")
    echo "$table: $after of $before"
    if [ "$before" != "$after" ]; then
      stop "The numbers differ, so nothing was changed in the core. Do not start it."
    fi
  done

  old -c "ALTER SCHEMA $SERVICE RENAME TO ${SERVICE}_moved"
  echo "Everything has moved. You can start the core now."'
