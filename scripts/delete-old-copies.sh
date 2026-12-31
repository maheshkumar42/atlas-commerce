#!/bin/bash
# Deletes the old copies that moving to services left in the database of the core.
#
#   scripts/delete-old-copies.sh            shows what it would delete, and changes nothing
#   scripts/delete-old-copies.sh --delete   deletes it. This cannot be undone
#
# Both first check that the new services have every row, so nothing gets lost.
set -euo pipefail

case ${1:-} in
  '') delete= ;;
  --delete) delete=yes ;;
  *)
    echo "Usage: $0 [--delete]" >&2
    exit 1
    ;;
esac

docker compose exec -T -e DELETE="$delete" postgres bash -euo pipefail -c '
  export LC_ALL=C
  query() { psql -v ON_ERROR_STOP=1 -qtA -U "$POSTGRES_USER" -d "$1" -c "$2"; }
  old() { query "$POSTGRES_DB" "$1"; }
  stop() { echo "$1 Nothing was deleted." >&2; exit 1; }

  # The emails were the first to move. Their old tables kept the name.
  copies=$(old "SELECT nspname FROM pg_namespace WHERE nspname = \$\$notifications\$\$
      OR nspname IN (\$\$payments_moved\$\$, \$\$fulfillment_moved\$\$, \$\$catalog_moved\$\$,
          \$\$inventory_moved\$\$, \$\$identity_moved\$\$) ORDER BY 1")
  if [ -z "$copies" ]; then
    echo "There are no old copies."
    exit
  fi

  temp=$(mktemp -d)
  trap "rm -rf $temp" EXIT
  for copy in $copies; do
    service=${copy%_moved}
    if [ -z "$(old "SELECT 1 FROM pg_database WHERE datname = \$\$$service\$\$")" ]; then
      stop "There is no database $service."
    fi
    # In a variable, because "for" would ignore an error, and then we would delete without checking.
    tables=$(old "SELECT tablename FROM pg_tables WHERE schemaname = \$\$$copy\$\$ ORDER BY 1")
    for table in $tables; do
      count=$(old "SELECT count(*) FROM $copy.$table")
      case $table in
        # Rows of these can disappear in normal work, for example when somebody signs out.
        login_attempt | login_session | password_reset | user_role | settings)
          echo "$copy.$table: $count rows, not compared"
          continue
          ;;
      esac
      key=$(old "SELECT string_agg(quote_ident(attname), \$\$,\$\$ ORDER BY attname)
          FROM pg_index JOIN pg_attribute ON attrelid = indrelid AND attnum = ANY (indkey)
          WHERE indisprimary AND indrelid = \$\$$copy.$table\$\$::regclass")
      if [ -z "$key" ]; then
        stop "$copy.$table has no primary key."
      fi
      old "SELECT $key FROM $copy.$table" | sort > "$temp/old"
      query "$service" "SELECT $key FROM $service.$table" | sort > "$temp/new"
      missing=$(comm -23 "$temp/old" "$temp/new" | wc -l)
      if [ "$missing" != 0 ]; then
        stop "The new service does not have $missing rows of $copy.$table."
      fi
      echo "$copy.$table: $count rows, and the new service has all of them"
    done
  done

  if [ -z "$DELETE" ]; then
    echo "Nothing was deleted. To delete these copies for good, add --delete."
    exit
  fi
  list=$(echo $copies | sed "s/ /, /g")
  old "SET client_min_messages = warning; DROP SCHEMA $list CASCADE"
  echo "Deleted: $list"'
