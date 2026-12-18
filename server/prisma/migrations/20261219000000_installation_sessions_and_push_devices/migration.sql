-- Safely upgrade the existing PushDevice table created by
-- 20261207010000_push_devices. Preserve all existing device registrations.
ALTER TABLE "PushDevice" ADD COLUMN IF NOT EXISTS "deviceId" TEXT;

-- Existing installations may have NULL deviceId until they re-register.
CREATE UNIQUE INDEX IF NOT EXISTS "PushDevice_userId_deviceId_key"
  ON "PushDevice"("userId", "deviceId");
CREATE INDEX IF NOT EXISTS "PushDevice_deviceId_idx"
  ON "PushDevice"("deviceId");

-- The existing PushDevice primary key, token uniqueness, user/lastSeenAt
-- index, and User foreign key are retained; do not recreate them.

CREATE TABLE "AuthSession" (
    "id" TEXT NOT NULL,
    "userId" TEXT NOT NULL,
    "deviceId" TEXT NOT NULL,
    "refreshTokenHash" TEXT NOT NULL,
    "legacyJtiHash" TEXT,
    "expiresAt" TIMESTAMP(3) NOT NULL,
    "lastUsedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "revokedAt" TIMESTAMP(3),
    "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" TIMESTAMP(3) NOT NULL,
    CONSTRAINT "AuthSession_pkey" PRIMARY KEY ("id")
);
CREATE UNIQUE INDEX "AuthSession_userId_deviceId_key" ON "AuthSession"("userId", "deviceId");
CREATE UNIQUE INDEX "AuthSession_refreshTokenHash_key" ON "AuthSession"("refreshTokenHash");
CREATE UNIQUE INDEX "AuthSession_legacyJtiHash_key" ON "AuthSession"("legacyJtiHash");
CREATE INDEX "AuthSession_userId_revokedAt_expiresAt_idx" ON "AuthSession"("userId", "revokedAt", "expiresAt");
CREATE INDEX "AuthSession_expiresAt_idx" ON "AuthSession"("expiresAt");
ALTER TABLE "AuthSession" ADD CONSTRAINT "AuthSession_userId_fkey"
FOREIGN KEY ("userId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE;
