CREATE TABLE "NovelSourceSyncCursor" (
  "id" TEXT NOT NULL,
  "provider" TEXT NOT NULL,
  "continuation" JSONB,
  "pendingCandidates" JSONB,
  "pagesScanned" INTEGER NOT NULL DEFAULT 0,
  "isExhausted" BOOLEAN NOT NULL DEFAULT FALSE,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "NovelSourceSyncCursor_pkey" PRIMARY KEY ("id")
);

CREATE UNIQUE INDEX "NovelSourceSyncCursor_provider_key"
  ON "NovelSourceSyncCursor"("provider");
