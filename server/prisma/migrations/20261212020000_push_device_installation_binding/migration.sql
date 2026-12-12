ALTER TABLE "PushDevice"
ADD COLUMN "deviceId" TEXT;

-- NULL values are permitted for older installations until they auto re-register.
-- A logged-in installation can own only one current FCM token per account.
CREATE UNIQUE INDEX "PushDevice_userId_deviceId_key"
ON "PushDevice"("userId", "deviceId");

CREATE INDEX "PushDevice_deviceId_idx"
ON "PushDevice"("deviceId");
