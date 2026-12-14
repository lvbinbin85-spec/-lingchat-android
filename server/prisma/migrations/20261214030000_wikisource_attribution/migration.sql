ALTER TABLE "NovelBook"
  ADD COLUMN "licenseReference" TEXT,
  ADD COLUMN "attributionText" TEXT;

ALTER TABLE "NovelChapter"
  ADD COLUMN "sourceUrl" TEXT,
  ADD COLUMN "licenseReference" TEXT,
  ADD COLUMN "attributionText" TEXT;
