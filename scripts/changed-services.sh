#!/bin/bash
# Prints the services that a change affects, as a JSON list for GitHub Actions.
#
#   scripts/changed-services.sh <old commit>
#
# Without an old commit, or with an unknown one, it prints all of them.
set -euo pipefail

all='["gateway","core","notification-service","payment-service","fulfillment-service","catalog-service","inventory-service","identity-service"]'
old=${1:-}
if [ -z "$old" ] || ! git cat-file -e "$old^{commit}" 2>/dev/null; then
  echo "$all"
  exit
fi

gateway='' core='' notification='' payment='' fulfillment='' catalog='' inventory='' identity=''
while IFS= read -r file; do
  case $file in
    gateway/*) gateway=1 ;;
    core/*) core=1 ;;
    payment-service/* | payment-simulator/*) payment=1 ;;
    fulfillment-service/*) fulfillment=1 ;;
    catalog-service/*) catalog=1 ;;
    inventory-service/*) inventory=1 ;;
    identity-service/*) identity=1 ;;
    notification-service/*) notification=1 ;;
    platform/* | test-support/* | contracts/*.json) core=1 notification=1 payment=1 fulfillment=1 catalog=1 inventory=1 identity=1 ;;
    *.md | docs/* | monitoring/* | compose.yaml | .env.example | scripts/* | deploy/*) ;;
    # Tests of the whole of Atlas. Only a full run of CI needs them.
    load-test/* | system-tests/*) ;;
    # Something for all of them, such as pom.xml, or something new that this list does not know.
    *) gateway=1 core=1 notification=1 payment=1 fulfillment=1 catalog=1 inventory=1 identity=1 ;;
  esac
done < <(git diff --name-only --no-renames "$old" HEAD)

names=()
[ -n "$gateway" ] && names+=('"gateway"')
[ -n "$core" ] && names+=('"core"')
[ -n "$notification" ] && names+=('"notification-service"')
[ -n "$payment" ] && names+=('"payment-service"')
[ -n "$fulfillment" ] && names+=('"fulfillment-service"')
[ -n "$catalog" ] && names+=('"catalog-service"')
[ -n "$inventory" ] && names+=('"inventory-service"')
[ -n "$identity" ] && names+=('"identity-service"')
(IFS=, && echo "[${names[*]-}]")
