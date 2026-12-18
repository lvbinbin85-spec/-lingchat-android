-- Establish the legacy novel-catalog baseline for clean databases.
-- Production databases that already contain these tables are left untouched;
-- the following normalization migration then upgrades them additively.
DO $$ BEGIN
  CREATE TYPE "NovelSourceKind" AS ENUM ('OPEN_LICENSE', 'PARTNER_FEED');
EXCEPTION WHEN duplicate_object THEN NULL;
END $$;

DO $$ BEGIN
  CREATE TYPE "NovelLicenseStatus" AS ENUM ('PENDING', 'ACTIVE', 'SUSPENDED', 'REVOKED');
EXCEPTION WHEN duplicate_object THEN NULL;
END $$;

CREATE TABLE IF NOT EXISTS "NovelSource" (
  "id" TEXT NOT NULL,
  "slug" TEXT NOT NULL,
  "displayName" TEXT NOT NULL,
  "kind" "NovelSourceKind" NOT NULL DEFAULT 'OPEN_LICENSE',
  "adapterKey" TEXT NOT NULL DEFAULT '',
  "enabled" BOOLEAN NOT NULL DEFAULT false,
  "licenseStatus" "NovelLicenseStatus" NOT NULL DEFAULT 'PENDING',
  "licenseReference" TEXT,
  "termsUrl" TEXT,
  "attributionText" TEXT,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT "NovelSource_pkey" PRIMARY KEY ("id")
);
CREATE UNIQUE INDEX IF NOT EXISTS "NovelSource_slug_key" ON "NovelSource"("slug");

CREATE TABLE IF NOT EXISTS "NovelBook" (
  "id" TEXT NOT NULL,
  "title" TEXT NOT NULL,
  "author" TEXT,
  "description" TEXT,
  "coverUrl" TEXT,
  "provider" TEXT NOT NULL DEFAULT 'legacy',
  "providerBookId" TEXT,
  "category" TEXT,
  "rightsStatus" TEXT NOT NULL DEFAULT 'PENDING',
  "rightsEvidenceReference" TEXT,
  "authorizationReference" TEXT,
  "attributionText" TEXT,
  "isPublished" BOOLEAN NOT NULL DEFAULT false,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT "NovelBook_pkey" PRIMARY KEY ("id")
);

CREATE TABLE IF NOT EXISTS "NovelChapter" (
  "id" TEXT NOT NULL,
  "bookId" TEXT NOT NULL,
  "chapterNumber" INTEGER NOT NULL,
  "title" TEXT NOT NULL,
  "content" TEXT NOT NULL,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT "NovelChapter_pkey" PRIMARY KEY ("id"),
  CONSTRAINT "NovelChapter_bookId_fkey" FOREIGN KEY ("bookId") REFERENCES "NovelBook"("id") ON DELETE CASCADE ON UPDATE CASCADE
);
CREATE INDEX IF NOT EXISTS "NovelChapter_bookId_chapterNumber_idx" ON "NovelChapter"("bookId","chapterNumber");

CREATE TABLE IF NOT EXISTS "NovelShelfItem" (
  "id" TEXT NOT NULL,
  "userId" TEXT NOT NULL,
  "bookId" TEXT NOT NULL,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT "NovelShelfItem_pkey" PRIMARY KEY ("id"),
  CONSTRAINT "NovelShelfItem_userId_fkey" FOREIGN KEY ("userId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE,
  CONSTRAINT "NovelShelfItem_bookId_fkey" FOREIGN KEY ("bookId") REFERENCES "NovelBook"("id") ON DELETE CASCADE ON UPDATE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS "NovelShelfItem_userId_bookId_key" ON "NovelShelfItem"("userId","bookId");

CREATE TABLE IF NOT EXISTS "NovelReadingProgress" (
  "id" TEXT NOT NULL,
  "userId" TEXT NOT NULL,
  "bookId" TEXT NOT NULL,
  "chapterId" TEXT,
  "paragraphIndex" INTEGER NOT NULL DEFAULT 0,
  "updatedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT "NovelReadingProgress_pkey" PRIMARY KEY ("id"),
  CONSTRAINT "NovelReadingProgress_userId_fkey" FOREIGN KEY ("userId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE,
  CONSTRAINT "NovelReadingProgress_bookId_fkey" FOREIGN KEY ("bookId") REFERENCES "NovelBook"("id") ON DELETE CASCADE ON UPDATE CASCADE,
  CONSTRAINT "NovelReadingProgress_chapterId_fkey" FOREIGN KEY ("chapterId") REFERENCES "NovelChapter"("id") ON DELETE SET NULL ON UPDATE CASCADE
);
CREATE UNIQUE INDEX IF NOT EXISTS "NovelReadingProgress_userId_bookId_key" ON "NovelReadingProgress"("userId","bookId");
