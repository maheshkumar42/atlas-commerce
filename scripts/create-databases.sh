#!/bin/bash
# Creates a database and a user for each service, and a user for backups. It is safe to run again.
#
# A new PostgreSQL container runs it by itself. If yours already exists, run it once:
#   docker compose exec -T postgres bash -s < scripts/create-databases.sh
set -euo pipefail

admin() {
  psql -v ON_ERROR_STOP=1 -qtA -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"
}

for service in notifications payments fulfillment catalog inventory identity; do
  if [ -z "$(admin -c "SELECT 1 FROM pg_roles WHERE rolname = '$service'")" ]; then
    # Locally, all services share one password. Elsewhere, give each its own.
    admin -v password="$POSTGRES_PASSWORD" <<<"CREATE ROLE $service LOGIN PASSWORD :'password';"
  fi
  if [ -z "$(admin -c "SELECT 1 FROM pg_database WHERE datname = '$service'")" ]; then
    admin -c "CREATE DATABASE $service OWNER $service"
  fi
  admin -c "REVOKE CONNECT ON DATABASE $service FROM PUBLIC"
done

# No service may look into the database of the core.
admin -c "REVOKE CONNECT ON DATABASE \"$POSTGRES_DB\" FROM PUBLIC"
# May copy all files of PostgreSQL and see how far that is, but not change anything.
if [ -z "$(admin -c "SELECT 1 FROM pg_roles WHERE rolname = 'backup'")" ]; then
  admin -v password="$POSTGRES_PASSWORD" <<<"CREATE ROLE backup LOGIN REPLICATION PASSWORD :'password';"
  admin -c "GRANT pg_read_all_stats TO backup"
fi
rule="host replication backup all scram-sha-256"
if ! grep -qxF "$rule" "$PGDATA/pg_hba.conf"; then
  echo "$rule" >> "$PGDATA/pg_hba.conf"
  admin -c "SELECT pg_reload_conf()" > /dev/null
fi
echo "The databases are ready."
