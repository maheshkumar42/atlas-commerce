#!/bin/bash
# Moves the payments. The core asks for this script if they are still in its database.
exec "$(dirname "$0")/move-service.sh" payments
