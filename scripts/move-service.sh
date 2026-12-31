#!/bin/bash
# Moves the tables of a service from the database of the core to its own database.
#
#   scripts/move-service.sh inventory
#
# Stop the core first, and start the new service once, so that its tables exist. The new core does
# not start before this script has finished. The old tables stay, with "_moved" after their name.
#
# If something goes wrong, nothing has moved, and you can run it again.
set -euo pipefail

service=${1:-}
case $service in
  payments) topic=atlas.payments ;;
  fulfillment) topic=atlas.shipments ;;
  # They have no events.
  catalog | inventory | identity) topic= ;;
  *)
    echo "Usage: $0 payments|fulfillment|catalog|inventory|identity" >&2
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

  # The new service is running and may work with the data at once. So the numbers are compared
  # before it can see anything, and data that was copied once is never copied again.
  copied=$(new -c "SELECT obj_description(to_regnamespace(\$\$$SERVICE\$\$), \$\$pg_namespace\$\$)")
  if [ "$copied" != "Copied from the core" ]; then
    {
      # At its first start, the new service created the first administrator. The core has that
      # account too. If there is more, somebody used the new service, and the numbers will differ.
      if [ "$SERVICE" = identity ]; then
        echo "DO \$check\$ BEGIN
          IF (SELECT count(*) FROM identity.user_account) = 1
              AND EXISTS (SELECT 1 FROM identity.user_role WHERE role = \$\$SYSTEM_ADMIN\$\$) THEN
            DELETE FROM identity.login_session;
            DELETE FROM identity.password_reset;
            DELETE FROM identity.login_attempt;
            DELETE FROM identity.user_role;
            DELETE FROM identity.user_account;
          END IF;
        END \$check\$;"
      fi
      pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --data-only --column-inserts \
          --rows-per-insert 1000 --schema "$SERVICE" || echo "SELECT \$\$The dump failed\$\$::int;"
      for table in $tables; do
        count=$(old -c "SELECT count(*) FROM $SERVICE.$table")
        echo "DO \$check\$ BEGIN
          IF (SELECT count(*) FROM $SERVICE.$table) <> $count THEN
            RAISE EXCEPTION \$\$The numbers of $table differ. Was the new service already used?\$\$;
          END IF;
        END \$check\$;"
        echo "$table: $count" >&2
      done
      echo "COMMENT ON SCHEMA $SERVICE IS \$\$Copied from the core\$\$;"
    } | new --single-transaction -o /dev/null || stop "Nothing has moved. Do not start the new core."
    new -c ANALYZE
  fi

  old -c "ALTER SCHEMA $SERVICE RENAME TO ${SERVICE}_moved"
  echo "Everything has moved. You can start the core now."'
