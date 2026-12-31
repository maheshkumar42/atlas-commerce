#!/bin/bash
# Tests the alerts, and that each one has instructions. It needs Docker, but no running Atlas.
set -euo pipefail
cd "$(dirname "$0")/.."

run() {
  docker run --rm --volume "$PWD/monitoring:/monitoring:ro" --workdir /monitoring --entrypoint "$@"
}
image() {
  sed -n "s/^ *image: \(prom\/$1:.*\)/\1/p" compose.yaml
}

run promtool "$(image prometheus)" test rules alerts.test.yaml
run amtool "$(image alertmanager)" check-config alertmanager.yaml

missing=
for alert in $(sed -n 's/^ *- alert: //p' monitoring/alerts.yaml); do
  if ! grep -q "^## $alert\$" docs/runbooks.md; then
    echo "docs/runbooks.md says nothing about $alert" >&2
    missing=yes
  fi
  if ! grep -q "alertname: $alert\$" monitoring/alerts.test.yaml; then
    echo "monitoring/alerts.test.yaml does not test $alert" >&2
    missing=yes
  fi
done
[ -z "$missing" ]
echo "Every alert has a test and instructions."
