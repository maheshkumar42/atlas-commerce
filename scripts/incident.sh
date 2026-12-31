#!/bin/bash
# Practises incidents. It breaks a part of Atlas on this computer, and you find out which one.
#
#   scripts/incident.sh start         breaks something, but does not say what
#   scripts/incident.sh start kafka   breaks this: kafka, redis, mail, payment-simulator or postgres
#   scripts/incident.sh end           repairs it, and says what it was
#
# It only pauses a container, so no data gets lost. Paused programs do not answer, which is harder
# to notice than a program that has stopped.
set -euo pipefail
cd "$(dirname "$0")/.."

parts=(kafka redis mail payment-simulator postgres)

paused() {
  docker compose ps --status paused --services
}

case ${1:-} in
  start)
    if [ -n "$(paused)" ]; then
      echo "There is already an incident. Finish it with: $0 end" >&2
      exit 1
    fi
    part=${2:-${parts[RANDOM % ${#parts[@]}]}}
    if [[ " ${parts[*]} " != *" $part "* ]]; then
      echo "Choose one of: ${parts[*]}" >&2
      exit 1
    fi
    docker compose pause "$part" >/dev/null 2>&1
    echo "Something is broken since $(date +%H:%M:%S). Place some orders, and find out what it is."
    echo "The alerts arrive at http://localhost:8025, and the dashboard is at http://localhost:3000."
    ;;
  end)
    part=$(paused)
    if [ -z "$part" ]; then
      echo "There is no incident."
      exit
    fi
    # The names have no spaces, and there can be several if somebody paused one by hand.
    # shellcheck disable=SC2086
    docker compose unpause $part >/dev/null 2>&1
    echo "It was: $part. It works again since $(date +%H:%M:%S)."
    echo "Now check that Atlas recovers, and that you get an email for each solved alert."
    ;;
  *)
    sed -n '2,9s/^# \{0,1\}//p' "$0"
    exit 1
    ;;
esac
