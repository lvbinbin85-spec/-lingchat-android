ALTER TABLE "NovelBook"
  ADD COLUMN "rightsEvidenceReference" TEXT,
  ADD COLUMN "authorizationReference" TEXT,
  ADD COLUMN "coverLicenseReference" TEXT;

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
