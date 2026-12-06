CREATE TABLE "VideoGenerationJob" (
  "id" TEXT NOT NULL,
  "userId" TEXT NOT NULL,
  "providerTaskId" TEXT NOT NULL,
  "prompt" TEXT NOT NULL,
  "modelName" TEXT NOT NULL,
  "modelVersion" TEXT NOT NULL,
  "duration" INTEGER NOT NULL,
  "aspectRatio" TEXT NOT NULL,
  "resolution" TEXT NOT NULL,
  "status" TEXT NOT NULL DEFAULT 'WAIT',
  "videoObjectKey" TEXT,
  "failureMessage" TEXT,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "VideoGenerationJob_pkey" PRIMARY KEY ("id")
);
CREATE UNIQUE INDEX "VideoGenerationJob_providerTaskId_key" ON "VideoGenerationJob"("providerTaskId");
CREATE INDEX "VideoGenerationJob_userId_createdAt_idx" ON "VideoGenerationJob"("userId", "createdAt");
ALTER TABLE "VideoGenerationJob" ADD CONSTRAINT "VideoGenerationJob_userId_fkey" FOREIGN KEY ("userId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE;
