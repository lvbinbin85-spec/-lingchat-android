ALTER TABLE "NovelChapter"
  ADD COLUMN IF NOT EXISTS "sourceUrl" TEXT,
  ADD COLUMN IF NOT EXISTS "licenseReference" TEXT,
  ADD COLUMN IF NOT EXISTS "attributionText" TEXT;
