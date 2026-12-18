#!/bin/sh
set -eu

# Migrations are applied once per service start. No paid worker service is created.
npx prisma migrate deploy

# The worker shares this existing API container. It stays disabled unless every
# paid-provider and private-storage prerequisite is explicitly configured.
export API_BASE_URL="${API_BASE_URL:-https://xiaxiaoji-api-difc.onrender.com}"
if [ -n "${MINIMAX_API_KEY:-}" ] \
  && [ "${VIDEO_PROVIDER:-}" = "minimax-h3" ] \
  && [ -n "${VIDEO_WORKER_TOKEN:-}" ] \
  && [ -n "${AWS_ENDPOINT_URL_S3:-}" ] \
  && [ -n "${AWS_ACCESS_KEY_ID:-}" ] \
  && [ -n "${AWS_SECRET_ACCESS_KEY:-}" ] \
  && [ -n "${XIA_XIAOJI_STORAGE_BUCKET:-}" ]; then
  echo "[startup] Starting single-concurrency H3 worker inside the existing API service."
  node dist/workers/minimax-h3-video-worker.js &
else
  echo "[startup] H3 worker disabled; API remains available and no provider calls will be made."
fi

exec node dist/server.js
