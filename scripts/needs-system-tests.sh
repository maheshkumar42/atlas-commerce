#!/bin/bash
# Prints whether a change can break the services together: true, unless it is only about texts and
# monitoring.
#
#   scripts/needs-system-tests.sh <old commit>
set -euo pipefail

old=${1:-}
if [ -z "$old" ] || ! git cat-file -e "$old^{commit}" 2>/dev/null; then
  echo true
elif git diff --name-only "$old" HEAD | grep -qvE '\.md$|^docs/|^monitoring/'; then
  echo true
else
  echo false
fi
