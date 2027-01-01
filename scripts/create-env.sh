#!/bin/bash
# Creates .env with new random secrets, for your computer only. It never changes an existing one.
set -euo pipefail
cd "$(dirname "$0")/.."

if [ -e .env ]; then
  echo ".env already exists, so nothing was changed." >&2
  exit 1
fi

private_key=$(openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 2>/dev/null |
  openssl pkcs8 -topk8 -nocrypt -outform DER | openssl base64 -A)

# Nobody else on this computer may read it.
umask 077
while IFS= read -r line; do
  case $line in
    DB_PASSWORD=*) echo "DB_PASSWORD=$(openssl rand -hex 16)" ;;
    JWT_PRIVATE_KEY=*) echo "JWT_PRIVATE_KEY=$private_key" ;;
    CORE_SERVICE_SECRET=* | NOTIFICATION_SERVICE_SECRET=*) echo "${line%%=*}=$(openssl rand -hex 32)" ;;
    ADMIN_EMAIL=*) echo "ADMIN_EMAIL=admin@example.com" ;;
    ADMIN_PASSWORD=*) echo "ADMIN_PASSWORD=$(openssl rand -hex 12)" ;;
    *) printf '%s\n' "$line" ;;
  esac
done < .env.example > .env
echo "Created .env. The administrator is admin@example.com, and the password is in .env."
