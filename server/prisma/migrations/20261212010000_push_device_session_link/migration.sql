ALTER TABLE "PushDevice" ADD COLUMN "authSessionId" TEXT;

CREATE INDEX "PushDevice_authSessionId_idx" ON "PushDevice"("authSessionId");

ALTER TABLE "PushDevice" ADD CONSTRAINT "PushDevice_authSessionId_fkey"
FOREIGN KEY ("authSessionId") REFERENCES "AuthSession"("id") ON DELETE SET NULL ON UPDATE CASCADE;
