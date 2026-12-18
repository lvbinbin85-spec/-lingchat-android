ALTER TABLE "PushDevice" ADD COLUMN "deviceId" TEXT;
-- NULL is valid for older installations until they automatically re-register.
CREATE UNIQUE INDEX "PushDevice_userId_deviceId_key" ON "PushDevice"("userId", "deviceId");
CREATE INDEX "PushDevice_deviceId_idx" ON "PushDevice"("deviceId");
