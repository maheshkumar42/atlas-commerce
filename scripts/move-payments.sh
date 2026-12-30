#!/bin/bash
# Moves the payments from the database of the core to the payment service.
#
# Stop the core first, and start the payment service once, so that its tables exist. The new core
# does not start before this script has finished. The old tables stay as "payments_moved".
set -euo pipefail

docker compose exec -T postgres bash -euo pipefail -c '
  core() { psql -v ON_ERROR_STOP=1 -qtA -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"; }
  service() { psql -v ON_ERROR_STOP=1 -qtA -U "$POSTGRES_USER" -d payments "$@"; }

  if [ -z "$(core -c "SELECT to_regclass(\$\$payments.payment\$\$)")" ]; then
    echo "There is nothing to move."
    exit
  fi
  if [ "$(core -c "SELECT count(*) FROM pg_stat_activity
      WHERE datname = current_database() AND application_name LIKE \$\$PostgreSQL JDBC%\$\$")" != 0 ]; then
    echo "The core is still running. Stop it first, so that no payment changes during the move." >&2
    exit 1
  fi

  if [ -z "$(core -c "SELECT 1 FROM pg_database WHERE datname = \$\$payments\$\$")" ]; then
    echo "Create the database first. Run create-databases.sh, as described in that file." >&2
    exit 1
  fi
  if [ -z "$(service -c "SELECT to_regclass(\$\$payments.discrepancy\$\$)")" ]; then
    echo "Start the payment service first, because it creates the tables." >&2
    exit 1
  fi
  pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --data-only --inserts --on-conflict-do-nothing \
      --schema payments | service --single-transaction -o /dev/null

  for table in payment payment_operation refund reconciliation discrepancy; do
    old=$(core -c "SELECT count(*) FROM payments.$table")
    new=$(service -c "SELECT count(*) FROM payments.$table")
    echo "$table: $new of $old"
    if [ "$old" != "$new" ]; then
      echo "The numbers differ, so nothing was changed in the core. Do not start it." >&2
      exit 1
    fi
  done

  core -c "ALTER SCHEMA payments RENAME TO payments_moved"
  echo "The payments have moved. You can start the core now."'
