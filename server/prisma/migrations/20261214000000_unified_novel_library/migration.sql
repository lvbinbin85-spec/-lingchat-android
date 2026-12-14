CREATE TYPE "NovelSourceKind" AS ENUM ('OPEN_LICENSE', 'PARTNER_FEED');
CREATE TYPE "NovelLicenseStatus" AS ENUM ('PENDING', 'ACTIVE', 'SUSPENDED', 'REVOKED');

CREATE TABLE "NovelSource" (
  "id" TEXT NOT NULL,
  "slug" TEXT NOT NULL,
  "displayName" TEXT NOT NULL,
  "kind" "NovelSourceKind" NOT NULL,
  "adapterKey" TEXT NOT NULL,
  "enabled" BOOLEAN NOT NULL DEFAULT false,
  "licenseStatus" "NovelLicenseStatus" NOT NULL DEFAULT 'PENDING',
  "licenseReference" TEXT,
  "termsUrl" TEXT,
  "attributionText" TEXT,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "NovelSource_pkey" PRIMARY KEY ("id")
);
CREATE UNIQUE INDEX "NovelSource_slug_key" ON "NovelSource"("slug");
CREATE INDEX "NovelSource_enabled_licenseStatus_idx" ON "NovelSource"("enabled", "licenseStatus");

CREATE TABLE "NovelBook" (
  "id" TEXT NOT NULL,
  "sourceId" TEXT NOT NULL,
  "externalId" TEXT NOT NULL,
  "title" TEXT NOT NULL,
  "author" TEXT,
  "description" TEXT,
  "coverUrl" TEXT,
  "language" TEXT NOT NULL DEFAULT 'zh',
  "categories" TEXT[] NOT NULL DEFAULT ARRAY[]::TEXT[],
  "tags" TEXT[] NOT NULL DEFAULT ARRAY[]::TEXT[],
  "licenseStatus" "NovelLicenseStatus" NOT NULL DEFAULT 'PENDING',
  "licenseReference" TEXT,
  "attributionText" TEXT,
  "isVisible" BOOLEAN NOT NULL DEFAULT false,
  "totalChapters" INTEGER NOT NULL DEFAULT 0,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "NovelBook_pkey" PRIMARY KEY ("id"),
  CONSTRAINT "NovelBook_sourceId_fkey" FOREIGN KEY ("sourceId") REFERENCES "NovelSource"("id") ON DELETE CASCADE ON UPDATE CASCADE
);
CREATE UNIQUE INDEX "NovelBook_sourceId_externalId_key" ON "NovelBook"("sourceId", "externalId");
CREATE INDEX "NovelBook_isVisible_licenseStatus_title_idx" ON "NovelBook"("isVisible", "licenseStatus", "title");
CREATE INDEX "NovelBook_sourceId_updatedAt_idx" ON "NovelBook"("sourceId", "updatedAt");
CREATE INDEX "NovelBook_categories_idx" ON "NovelBook" USING GIN ("categories");

CREATE TABLE "NovelChapter" (
  "id" TEXT NOT NULL,
  "bookId" TEXT NOT NULL,
  "externalId" TEXT NOT NULL,
  "chapterNumber" INTEGER NOT NULL,
  "title" TEXT NOT NULL,
  "content" TEXT NOT NULL,
  "isFree" BOOLEAN NOT NULL DEFAULT true,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "NovelChapter_pkey" PRIMARY KEY ("id"),
  CONSTRAINT "NovelChapter_bookId_fkey" FOREIGN KEY ("bookId") REFERENCES "NovelBook"("id") ON DELETE CASCADE ON UPDATE CASCADE
);
CREATE UNIQUE INDEX "NovelChapter_bookId_externalId_key" ON "NovelChapter"("bookId", "externalId");
CREATE UNIQUE INDEX "NovelChapter_bookId_chapterNumber_key" ON "NovelChapter"("bookId", "chapterNumber");
CREATE INDEX "NovelChapter_bookId_chapterNumber_idx" ON "NovelChapter"("bookId", "chapterNumber");

CREATE TABLE "NovelShelfItem" (
  "id" TEXT NOT NULL,
  "userId" TEXT NOT NULL,
  "bookId" TEXT NOT NULL,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "NovelShelfItem_pkey" PRIMARY KEY ("id"),
  CONSTRAINT "NovelShelfItem_userId_fkey" FOREIGN KEY ("userId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE,
  CONSTRAINT "NovelShelfItem_bookId_fkey" FOREIGN KEY ("bookId") REFERENCES "NovelBook"("id") ON DELETE CASCADE ON UPDATE CASCADE
);
CREATE UNIQUE INDEX "NovelShelfItem_userId_bookId_key" ON "NovelShelfItem"("userId", "bookId");
CREATE INDEX "NovelShelfItem_userId_updatedAt_idx" ON "NovelShelfItem"("userId", "updatedAt");

CREATE TABLE "NovelReadingProgress" (
  "id" TEXT NOT NULL,
  "userId" TEXT NOT NULL,
  "bookId" TEXT NOT NULL,
  "chapterId" TEXT,
  "progressPercent" DOUBLE PRECISION NOT NULL DEFAULT 0,
  "scrollOffset" INTEGER NOT NULL DEFAULT 0,
  "lastReadAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT "NovelReadingProgress_pkey" PRIMARY KEY ("id"),
  CONSTRAINT "NovelReadingProgress_userId_fkey" FOREIGN KEY ("userId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE,
  CONSTRAINT "NovelReadingProgress_bookId_fkey" FOREIGN KEY ("bookId") REFERENCES "NovelBook"("id") ON DELETE CASCADE ON UPDATE CASCADE,
  CONSTRAINT "NovelReadingProgress_chapterId_fkey" FOREIGN KEY ("chapterId") REFERENCES "NovelChapter"("id") ON DELETE SET NULL ON UPDATE CASCADE
);
CREATE UNIQUE INDEX "NovelReadingProgress_userId_bookId_key" ON "NovelReadingProgress"("userId", "bookId");
CREATE INDEX "NovelReadingProgress_userId_lastReadAt_idx" ON "NovelReadingProgress"("userId", "lastReadAt");
