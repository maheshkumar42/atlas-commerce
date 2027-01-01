#!/bin/bash
# Keeps backups of all databases, and restores them. It runs in containers, see compose.yaml:
#
#   docker compose --profile backup up -d     makes a backup every day, and saves every change at once
#   docker compose exec backup backup now     makes one now
#   docker compose exec backup backup list    shows to which times we can go back
#
# To restore, use scripts/restore.py. docs/backup.md explains everything.
#
# Each backup is a folder with a copy of all files of PostgreSQL ("base"), and with everything that
# changed from then on ("wal"). Together, they lead to any moment until the next backup.
set -euo pipefail

BACKUPS=/backups
EVERY=${BACKUP_EVERY_SECONDS:-86400}
KEEP=${BACKUPS_TO_KEEP:-7}
export PGUSER=backup PGDATABASE=postgres

# The volumes belong to root at first, but PostgreSQL refuses to run as root.
if [ "$(id -u)" = 0 ]; then
  mkdir -p "$(dirname "$PGDATA")"
  chown postgres: "$BACKUPS" /var/lib/postgresql "$(dirname "$PGDATA")"
  PGPASSWORD=$(cat /run/secrets/DB_PASSWORD)
  export PGPASSWORD
  exec gosu postgres bash "$0" "$@"
fi

log() {
  echo "$(date -u +%FT%TZ) $*"
}

# Only folders with this file are complete. It contains the first moment to which they can go back.
tested() {
  local file
  for file in "$BACKUPS"/*/tested; do
    [ ! -e "$file" ] || dirname "$file"
  done
}
newest() {
  tested | tail -1
}

# A restored database continues with a new timeline, so its changes do not fit the old backup.
server() {
  psql "replication=true" -qtAc IDENTIFY_SYSTEM | cut -d '|' -f 1,2
}

# Saves changes as they happen. Ends when the connection does.
receive() {
  PGAPPNAME=$(basename "$1") pg_receivewal --no-loop --synchronous --no-password \
    --directory "$1/wal" &
}

has_everything() {
  local now
  now=$(psql -qtAc "SELECT pg_current_wal_flush_lsn()") && [ t = "$(psql -qtAc "
    SELECT coalesce(bool_or(flush_lsn >= '$now'), false) FROM pg_stat_replication
    WHERE application_name = '$(basename "$1")'")" ]
}

wait_for_everything() {
  local _
  for _ in {1..60}; do
    receiving || break
    ! has_everything "$1" || return 0
    sleep 1
  done
  log "The changes do not arrive."
  return 1
}

# Starts a second PostgreSQL with the files of a backup, and lets it repeat all changes until a moment.
#   recover <folder of the backup> <new folder> [<time>]
recover() {
  local backup=$1 files=$2 time=${3:-}
  mkdir -m 700 "$files" &&
    tar -xzf "$backup/base/base.tar.gz" -C "$files" &&
    cp "$backup/base/backup_manifest" "$files" &&
    # Compares every file with its checksum.
    pg_verifybackup --quiet --no-parse-wal "$files" &&
    cp "$files/postgresql.auto.conf" "$files/before-recovery.conf" &&
    touch "$files/recovery.signal" &&
    cat >> "$files/postgresql.auto.conf" <<SETTINGS || return 1
restore_command = 'cp "$backup/wal/%f" "%p" 2>/dev/null || cp "$backup/wal/%f.partial" "%p" 2>/dev/null'
recovery_target_action = 'promote'
# Nobody can connect before it has reached the moment, and never from outside.
hot_standby = off
listen_addresses = ''
unix_socket_directories = '/tmp'
shared_buffers = '64MB'
SETTINGS
  if [ -n "$time" ]; then
    # PostgreSQL does not know the "Z" for UTC here.
    echo "recovery_target_time = '${time%Z}+00'" >> "$files/postgresql.auto.conf"
  fi
  pg_ctl --pgdata "$files" --log "$files/recovery.log" --silent start || true
  # It accepts connections when it has reached the moment, or stops if it cannot.
  until pg_isready --quiet --host /tmp; do
    if ! pg_ctl --pgdata "$files" status > /dev/null; then
      grep -E 'FATAL|PANIC' "$files/recovery.log" | grep -v 'not accepting connections' >&2 || tail -5 "$files/recovery.log" >&2
      return 1
    fi
    sleep 0.5
  done
}

finish_recovery() {
  pg_ctl --pgdata "$1" --mode fast --timeout 600 --silent stop &&
    mv "$1/before-recovery.conf" "$1/postgresql.auto.conf" &&
    rm -f "$1/recovery.log"
}

# The user of the restored PostgreSQL that may do everything.
restored() {
  PGHOST=/tmp PGUSER=$POSTGRES_USER "$@"
}

databases() {
  psql -qtAc "SELECT datname FROM pg_database WHERE datallowconn AND NOT datistemplate"
}

# A backup that nobody has restored is only a hope. This also reads every row of every table.
try() {
  local files=$1/trial result=0
  recover "$1" "$files" &&
    restored pg_dumpall --no-role-passwords > /dev/null || result=1
  if [ -e "$files/postmaster.pid" ]; then
    pg_ctl --pgdata "$files" --mode immediate --silent stop || true
  fi
  rm -rf "$files"
  return $result
}

create() {
  local old=$receiver new since start=$SECONDS
  new=$BACKUPS/$(date -u +%Y-%m-%dT%H%M%SZ)
  log "Making the backup $(basename "$new")"
  mkdir -p "$new/wal"
  # First, so that no change is missing between the copy and the first saved change.
  receive "$new"
  receiver=$!
  if server > "$new/server" &&
    wait_for_everything "$new" &&
    pg_basebackup --pgdata "$new/base" --format tar --gzip --wal-method none --checkpoint fast \
      --no-password 2> >(grep -v 'NOTICE\|HINT' >&2) &&
    since=$(date -u -d "+1 second" +%FT%TZ) &&
    wait_for_everything "$new" &&
    try "$new"; then
    echo "$since" > "$new/tested"
    folder=$new
    log "The backup works. It took $((SECONDS - start)) seconds, and has $(du -sh "$new/base" | cut -f 1)"
    stop_receiver "$old"
    delete_old
  else
    log "ERROR: This backup does not work."
    stop_receiver "$receiver"
    receiver=$old
    rm -rf "$new"
    return 1
  fi
}

stop_receiver() {
  if [ -n "$1" ]; then
    kill "$1" 2>/dev/null || true
    wait "$1" 2>/dev/null || true
  fi
}

delete_old() {
  local old
  for old in $(tested | head -n "-$KEEP"); do
    log "Deleting the old backup $(basename "$old")"
    rm -rf "$old"
  done
}

receiving() {
  [ -n "$receiver" ] && kill -0 "$receiver" 2>/dev/null
}

# For the alert BackupsFail. Without monitoring, nobody listens, which is fine.
report() {
  [ "${METRICS_ENABLED:-false}" = true ] || return 0
  local host path body now number name points=
  host=${METRICS_URL#http://}
  path=/${host#*/}
  host=${host%%/*}
  now=$(date +%s)
  for name in tested received; do
    number=${!name}
    [ "$number" -gt 0 ] || continue
    points+="${points:+,}{\"name\":\"atlas.backup.$name\",\"gauge\":{\"dataPoints\":[{\"timeUnixNano\":\"${now}000000000\",\"asInt\":\"$number\"}]}}"
  done
  body="{\"resourceMetrics\":[{\"resource\":{\"attributes\":[{\"key\":\"service.name\",\"value\":{\"stringValue\":\"atlas-backup\"}}]},\"scopeMetrics\":[{\"metrics\":[$points]}]}]}"
  timeout 5 bash -c 'exec 3<>"/dev/tcp/${1%:*}/${1#*:}" &&
    printf "POST %s HTTP/1.1\r\nHost: %s\r\nContent-Type: application/json\r\nContent-Length: %s\r\nConnection: close\r\n\r\n%s" \
      "$2" "$1" "${#3}" "$3" >&3 && head -1 <&3 | grep -q " 200 "' \
    _ "$host" "$path" "$body" 2>/dev/null && reported=yes && return 0
  # Once is enough, for example if Prometheus is off on purpose.
  [ "$reported" = no ] || log "The metrics do not arrive."
  reported=no
}

run() {
  receiver=
  reported=
  folder=$(newest)
  local next_try=0 next_report=0 tested=0 received=0 seen
  trap 'stop_receiver "$receiver"; exit 0' TERM INT
  # What a crash left behind.
  for seen in "$BACKUPS"/*/; do
    [ ! -d "$seen" ] || [ -e "$seen/tested" ] || rm -rf "$seen"
  done
  rm -f "$BACKUPS/now"
  while true; do
    if pg_isready --quiet; then
      if [ -n "$folder" ] && ! receiving; then
        if [ "$(server)" = "$(cat "$folder/server")" ]; then
          receive "$folder"
          receiver=$!
          sleep 2
        fi
        # It was away for too long, or this is another database.
        receiving || folder=
      fi
      if [ -z "$folder" ] || [ -e "$BACKUPS/now" ] ||
        [ $(($(date +%s) - $(stat -c %Y "$folder/tested"))) -ge "$EVERY" ]; then
        if [ -e "$BACKUPS/now" ] || [ "$SECONDS" -ge "$next_try" ]; then
          # Sooner if nothing saves the changes now.
          create || next_try=$((SECONDS + (${#folder} > 0 ? 600 : 20)))
          rm -f "$BACKUPS/now"
        fi
      fi
      [ -z "$folder" ] || ! receiving || received=$(date +%s)
    fi
    if [ "$SECONDS" -ge "$next_report" ]; then
      [ -z "$(newest)" ] || tested=$(stat -c %Y "$(newest)/tested")
      report
      next_report=$((SECONDS + 30))
    fi
    # Ends at once when Docker stops this container.
    sleep 1 &
    wait $!
  done
}

now() {
  local before
  before=$(newest)
  touch "$BACKUPS/now"
  while [ -e "$BACKUPS/now" ]; do
    sleep 1
  done
  if [ "$(newest)" = "$before" ]; then
    echo "It did not work. See: docker compose logs backup" >&2
    exit 1
  fi
  list
}

# Prints the first and the last moment of each backup.
list() {
  local backup
  for backup in $(tested); do
    echo "$(cat "$backup/tested") $(date -u -r "$(ls -t "$backup"/wal/* | head -1)" +%FT%TZ)"
  done
}

# Puts the databases of an earlier moment in the place of the current ones. PostgreSQL must not run.
#   restore latest|<time>
restore() {
  local time=$1 backup= candidate files=/var/lib/postgresql/restored database old
  if pg_isready --quiet; then
    echo "PostgreSQL still runs. Use scripts/restore.py." >&2
    exit 1
  fi
  [ "$time" != latest ] || time=
  for candidate in $(tested); do
    if [ -z "$time" ] || [[ ! "$(cat "$candidate/tested")" > "$time" ]]; then
      backup=$candidate
    fi
  done
  if [ -z "$backup" ]; then
    echo "There is no backup from before this moment." >&2
    exit 1
  fi
  log "Restoring from the backup $(basename "$backup")"
  # From an attempt that failed.
  rm -rf "$files"
  if ! recover "$backup" "$files" "$time"; then
    rm -rf "$files"
    echo "Nothing was changed. See to which times you can go back: scripts/restore.py --list" >&2
    exit 1
  fi
  for database in $(restored databases); do
    restored psql -v ON_ERROR_STOP=1 -v moment="${time:-the last saved change}" -q \
      -d "$database" -f /after-restore.sql
  done
  finish_recovery "$files"
  if [ -e "$PGDATA" ]; then
    old=/var/lib/postgresql/before-restore-$(date -u +%Y-%m-%dT%H%M%SZ)
    mv "$PGDATA" "$old"
    log "The old files are now in $old"
  fi
  mv "$files" "$PGDATA"
  log "The databases are restored."
}

case ${1:-} in
  run | now | list) "$1" ;;
  restore) restore "${2:?Say to which time, or latest}" ;;
  *)
    echo "Use one of: now, list" >&2
    exit 1
    ;;
esac
