ALTER TABLE "NovelBook"
  ADD COLUMN "rightsEvidenceReference" TEXT,
  ADD COLUMN "authorizationReference" TEXT,
  ADD COLUMN "coverLicenseReference" TEXT,
  ADD COLUMN "rightsBasis" TEXT,
  ADD COLUMN "metadataDisplayAllowed" BOOLEAN NOT NULL DEFAULT FALSE,
  ADD COLUMN "readerAccessMode" TEXT;

-- Keep currently published, previously rights-checked titles visible. The
-- specific chapter source is the best existing evidence pointer available for
-- legacy open-license imports; new imports must provide an explicit reference.
UPDATE "NovelBook" AS book
SET "rightsEvidenceReference" = COALESCE(
  (
    SELECT chapter."sourceUrl"
    FROM "NovelChapter" AS chapter
    WHERE chapter."bookId" = book."id"
      AND chapter."sourceUrl" IS NOT NULL
    ORDER BY chapter."chapterNumber" ASC
    LIMIT 1
  ),
  book."licenseReference"
)
WHERE book."isPublished" = TRUE
  AND book."rightsStatus" = 'LICENSED';

-- The previously imported Wikisource text was checked against its work-page
-- worldwide public-domain template and its CC BY-SA transcription notice.
-- It has no separate cover asset, so it remains eligible without cover rights.
UPDATE "NovelBook"
SET "rightsBasis" = 'OPEN_LICENSE',
    "metadataDisplayAllowed" = TRUE,
    "readerAccessMode" = 'IN_APP_GRANTED'
WHERE "isPublished" = TRUE
  AND "rightsStatus" = 'LICENSED'
  AND "provider" = 'wikisource-zh'
  AND "coverUrl" IS NULL;
