CREATE TABLE "VideoProject" (
  "id" TEXT NOT NULL,
  "userId" TEXT NOT NULL,
  "title" TEXT NOT NULL,
  "prompt" TEXT NOT NULL,
  "targetDuration" INTEGER NOT NULL,
  "aspectRatio" TEXT NOT NULL DEFAULT '16:9',
  "style" TEXT NOT NULL DEFAULT '',
  "status" TEXT NOT NULL DEFAULT 'DRAFT',
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "VideoProject_pkey" PRIMARY KEY ("id")
);

CREATE TABLE "VideoCharacterReference" (
  "id" TEXT NOT NULL,
  "projectId" TEXT NOT NULL,
  "name" TEXT NOT NULL,
  "description" TEXT NOT NULL,
  "imageObjectKey" TEXT,
  "version" INTEGER NOT NULL DEFAULT 1,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "VideoCharacterReference_pkey" PRIMARY KEY ("id")
);

CREATE TABLE "VideoSceneReference" (
  "id" TEXT NOT NULL,
  "projectId" TEXT NOT NULL,
  "name" TEXT NOT NULL,
  "description" TEXT NOT NULL,
  "imageObjectKey" TEXT,
  "version" INTEGER NOT NULL DEFAULT 1,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "VideoSceneReference_pkey" PRIMARY KEY ("id")
);

CREATE TABLE "VideoSegment" (
  "id" TEXT NOT NULL,
  "projectId" TEXT NOT NULL,
  "sequence" INTEGER NOT NULL,
  "duration" INTEGER NOT NULL,
  "prompt" TEXT NOT NULL,
  "continuityPrompt" TEXT NOT NULL DEFAULT '',
  "status" TEXT NOT NULL DEFAULT 'PLANNED',
  "firstFrameObjectKey" TEXT,
  "lastFrameObjectKey" TEXT,
  "videoObjectKey" TEXT,
  "providerTaskId" TEXT,
  "failureMessage" TEXT,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "VideoSegment_pkey" PRIMARY KEY ("id")
);

CREATE INDEX "VideoProject_userId_updatedAt_idx" ON "VideoProject"("userId", "updatedAt");
CREATE INDEX "VideoProject_userId_status_createdAt_idx" ON "VideoProject"("userId", "status", "createdAt");
CREATE INDEX "VideoCharacterReference_projectId_createdAt_idx" ON "VideoCharacterReference"("projectId", "createdAt");
CREATE INDEX "VideoSceneReference_projectId_createdAt_idx" ON "VideoSceneReference"("projectId", "createdAt");
CREATE UNIQUE INDEX "VideoSegment_projectId_sequence_key" ON "VideoSegment"("projectId", "sequence");
CREATE INDEX "VideoSegment_projectId_status_sequence_idx" ON "VideoSegment"("projectId", "status", "sequence");
CREATE INDEX "VideoSegment_providerTaskId_idx" ON "VideoSegment"("providerTaskId");

ALTER TABLE "VideoProject" ADD CONSTRAINT "VideoProject_userId_fkey"
  FOREIGN KEY ("userId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "VideoCharacterReference" ADD CONSTRAINT "VideoCharacterReference_projectId_fkey"
  FOREIGN KEY ("projectId") REFERENCES "VideoProject"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "VideoSceneReference" ADD CONSTRAINT "VideoSceneReference_projectId_fkey"
  FOREIGN KEY ("projectId") REFERENCES "VideoProject"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "VideoSegment" ADD CONSTRAINT "VideoSegment_projectId_fkey"
  FOREIGN KEY ("projectId") REFERENCES "VideoProject"("id") ON DELETE CASCADE ON UPDATE CASCADE;
