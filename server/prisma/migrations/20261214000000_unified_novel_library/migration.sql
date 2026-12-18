
-- Reconcile the normalized licensed-novel schema with the legacy catalog
-- already present in production. This migration is additive and preserves
-- all existing book, chapter, shelf, and reading-progress rows.
ALTER TABLE "NovelBook"
  ADD COLUMN IF NOT EXISTS "sourceId" TEXT,
  ADD COLUMN IF NOT EXISTS "externalId" TEXT,
  ADD COLUMN IF NOT EXISTS "language" TEXT NOT NULL DEFAULT 'zh',
  ADD COLUMN IF NOT EXISTS "categories" TEXT[] NOT NULL DEFAULT ARRAY[]::TEXT[],
  ADD COLUMN IF NOT EXISTS "licenseStatus" "NovelLicenseStatus" NOT NULL DEFAULT 'PENDING',
  ADD COLUMN IF NOT EXISTS "licenseReference" TEXT,
  ADD COLUMN IF NOT EXISTS "attributionText" TEXT,
  ADD COLUMN IF NOT EXISTS "isVisible" BOOLEAN NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS "totalChapters" INTEGER NOT NULL DEFAULT 0;

INSERT INTO "NovelSource" ("id","slug","displayName","kind","adapterKey","enabled","licenseStatus","updatedAt")
VALUES
 ('source-wikisource-zh','wikisource-zh','维基文库中文','OPEN_LICENSE','wikisource-zh',true,'ACTIVE',CURRENT_TIMESTAMP),
 ('source-wikisource-zh-batch','wikisource-zh-batch','维基文库中文批量目录','OPEN_LICENSE','wikisource-zh-batch',true,'ACTIVE',CURRENT_TIMESTAMP)
ON CONFLICT ("slug") DO NOTHING;

UPDATE "NovelBook" b
SET "sourceId" = CASE
      WHEN b."provider" = 'wikisource-zh-batch' THEN 'source-wikisource-zh-batch'
      ELSE 'source-wikisource-zh'
    END,
    "externalId" = COALESCE(NULLIF(b."providerBookId",''), b."id"),
    "categories" = CASE WHEN b."category" IS NULL OR b."category" = '' THEN ARRAY[]::TEXT[] ELSE ARRAY[b."category"] END,
    "licenseStatus" = CASE WHEN b."rightsStatus" = 'LICENSED' THEN 'ACTIVE'::"NovelLicenseStatus" ELSE 'PENDING'::"NovelLicenseStatus" END,
    "licenseReference" = COALESCE(b."licenseReference", b."rightsEvidenceReference", b."authorizationReference"),
    "attributionText" = b."attributionText",
    "isVisible" = (b."isPublished" AND b."rightsStatus" = 'LICENSED'),
    "totalChapters" = (SELECT COUNT(*)::INTEGER FROM "NovelChapter" c WHERE c."bookId" = b."id");

ALTER TABLE "NovelBook" ALTER COLUMN "sourceId" SET NOT NULL;
ALTER TABLE "NovelBook" ALTER COLUMN "externalId" SET NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS "NovelBook_sourceId_externalId_key" ON "NovelBook"("sourceId","externalId");
CREATE INDEX IF NOT EXISTS "NovelBook_isVisible_licenseStatus_title_idx" ON "NovelBook"("isVisible","licenseStatus","title");
CREATE INDEX IF NOT EXISTS "NovelBook_sourceId_updatedAt_idx" ON "NovelBook"("sourceId","updatedAt");
CREATE INDEX IF NOT EXISTS "NovelBook_categories_idx" ON "NovelBook" USING GIN ("categories");
ALTER TABLE "NovelBook" ADD CONSTRAINT "NovelBook_sourceId_fkey" FOREIGN KEY ("sourceId") REFERENCES "NovelSource"("id") ON DELETE CASCADE ON UPDATE CASCADE;

ALTER TABLE "NovelChapter"
  ADD COLUMN IF NOT EXISTS "externalId" TEXT,
  ADD COLUMN IF NOT EXISTS "isFree" BOOLEAN NOT NULL DEFAULT true;
UPDATE "NovelChapter" SET "externalId" = "id" WHERE "externalId" IS NULL;
ALTER TABLE "NovelChapter" ALTER COLUMN "externalId" SET NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS "NovelChapter_bookId_externalId_key" ON "NovelChapter"("bookId","externalId");

ALTER TABLE "NovelShelfItem" ADD COLUMN IF NOT EXISTS "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP;
CREATE INDEX IF NOT EXISTS "NovelShelfItem_userId_updatedAt_idx" ON "NovelShelfItem"("userId","updatedAt");

ALTER TABLE "NovelReadingProgress"
  ADD COLUMN IF NOT EXISTS "progressPercent" DOUBLE PRECISION NOT NULL DEFAULT 0,
  ADD COLUMN IF NOT EXISTS "scrollOffset" INTEGER NOT NULL DEFAULT 0,
  ADD COLUMN IF NOT EXISTS "lastReadAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP;
UPDATE "NovelReadingProgress" SET "lastReadAt" = "updatedAt", "scrollOffset" = "paragraphIndex";
CREATE INDEX IF NOT EXISTS "NovelReadingProgress_userId_lastReadAt_idx" ON "NovelReadingProgress"("userId","lastReadAt");
