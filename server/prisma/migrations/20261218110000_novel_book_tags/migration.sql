-- Add the normalized tag array expected by the current NovelBook Prisma model.
-- Additive and safe for both clean installs and existing production catalogs.
ALTER TABLE "NovelBook"
  ADD COLUMN IF NOT EXISTS "tags" TEXT[] NOT NULL DEFAULT ARRAY[]::TEXT[];
