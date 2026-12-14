#!/bin/sh
set -eu

# Render may briefly start the previous and new instances together during a
# rolling deploy. Serialize Prisma's PostgreSQL advisory lock by retrying
# transient P1002 lock-acquisition timeouts before starting the API.
attempt=1
max_attempts=6
while [ "$attempt" -le "$max_attempts" ]; do
  if DATABASE_URL="${DATABASE_URL_UNPOOLED:-$DATABASE_URL}" npx prisma migrate deploy; then
    echo "Database migrations are ready."
    break
  fi

  if [ "$attempt" -ge "$max_attempts" ]; then
    echo "Database migration failed after $max_attempts attempts; refusing to start API."
    exit 1
  fi

  case "$attempt" in
    1) delay=3 ;;
    2) delay=6 ;;
    3) delay=12 ;;
    4) delay=20 ;;
    *) delay=30 ;;
  esac
  echo "Database migration attempt $attempt failed; retrying in $delay seconds."
  sleep "$delay"
  attempt=$((attempt + 1))
done

if [ "${WIKISOURCE_AUTO_SYNC:-}" = "once" ]; then
  echo "Starting the first verified Wikisource catalog import."
  node dist/scripts/sync-wikisource.js
fi

exec node dist/server.js
