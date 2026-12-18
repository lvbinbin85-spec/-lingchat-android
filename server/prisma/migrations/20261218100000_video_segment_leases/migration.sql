ALTER TABLE "VideoSegment"
  ADD COLUMN "attemptCount" INTEGER NOT NULL DEFAULT 0,
  ADD COLUMN "lockedAt" TIMESTAMP(3),
  ADD COLUMN "leaseExpiresAt" TIMESTAMP(3),
  ADD COLUMN "nextAttemptAt" TIMESTAMP(3);

CREATE INDEX "VideoSegment_status_nextAttemptAt_leaseExpiresAt_createdAt_idx"
  ON "VideoSegment"("status", "nextAttemptAt", "leaseExpiresAt", "createdAt");
