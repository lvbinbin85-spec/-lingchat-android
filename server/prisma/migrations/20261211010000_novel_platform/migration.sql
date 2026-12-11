CREATE TABLE "NovelBook" (
  "id" TEXT NOT NULL,
  "title" TEXT NOT NULL,
  "author" TEXT NOT NULL,
  "description" TEXT NOT NULL DEFAULT '',
  "coverUrl" TEXT,
  "category" TEXT NOT NULL DEFAULT '其他',
  "tags" TEXT[] NOT NULL DEFAULT ARRAY[]::TEXT[],
  "sourceType" TEXT NOT NULL DEFAULT 'ORIGINAL',
  "provider" TEXT,
  "providerBookId" TEXT,
  "rightsStatus" TEXT NOT NULL DEFAULT 'PENDING',
  "rightsTerritory" TEXT NOT NULL DEFAULT 'CN',
  "rightsStartAt" TIMESTAMP(3),
  "rightsEndAt" TIMESTAMP(3),
  "isPublished" BOOLEAN NOT NULL DEFAULT false,
  "isCompleted" BOOLEAN NOT NULL DEFAULT false,
  "sortWeight" INTEGER NOT NULL DEFAULT 0,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "NovelBook_pkey" PRIMARY KEY ("id")
);
CREATE TABLE "NovelChapter" (
  "id" TEXT NOT NULL,
  "bookId" TEXT NOT NULL,
  "chapterNumber" INTEGER NOT NULL,
  "title" TEXT NOT NULL,
  "content" TEXT NOT NULL,
  "wordCount" INTEGER NOT NULL DEFAULT 0,
  "isPublished" BOOLEAN NOT NULL DEFAULT false,
  "publishedAt" TIMESTAMP(3),
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "NovelChapter_pkey" PRIMARY KEY ("id")
);
CREATE TABLE "NovelShelfItem" (
  "id" TEXT NOT NULL,
  "userId" TEXT NOT NULL,
  "bookId" TEXT NOT NULL,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT "NovelShelfItem_pkey" PRIMARY KEY ("id")
);
CREATE TABLE "NovelReadingProgress" (
  "id" TEXT NOT NULL,
  "userId" TEXT NOT NULL,
  "bookId" TEXT NOT NULL,
  "chapterId" TEXT,
  "chapterNumber" INTEGER NOT NULL DEFAULT 1,
  "paragraphIndex" INTEGER NOT NULL DEFAULT 0,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "NovelReadingProgress_pkey" PRIMARY KEY ("id")
);
CREATE UNIQUE INDEX "NovelBook_provider_providerBookId_key" ON "NovelBook"("provider","providerBookId");
CREATE INDEX "NovelBook_isPublished_category_sortWeight_updatedAt_idx" ON "NovelBook"("isPublished","category","sortWeight","updatedAt");
CREATE INDEX "NovelBook_title_author_idx" ON "NovelBook"("title","author");
CREATE UNIQUE INDEX "NovelChapter_bookId_chapterNumber_key" ON "NovelChapter"("bookId","chapterNumber");
CREATE INDEX "NovelChapter_bookId_isPublished_chapterNumber_idx" ON "NovelChapter"("bookId","isPublished","chapterNumber");
CREATE UNIQUE INDEX "NovelShelfItem_userId_bookId_key" ON "NovelShelfItem"("userId","bookId");
CREATE INDEX "NovelShelfItem_userId_createdAt_idx" ON "NovelShelfItem"("userId","createdAt");
CREATE UNIQUE INDEX "NovelReadingProgress_userId_bookId_key" ON "NovelReadingProgress"("userId","bookId");
CREATE INDEX "NovelReadingProgress_userId_updatedAt_idx" ON "NovelReadingProgress"("userId","updatedAt");
ALTER TABLE "NovelChapter" ADD CONSTRAINT "NovelChapter_bookId_fkey" FOREIGN KEY ("bookId") REFERENCES "NovelBook"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "NovelShelfItem" ADD CONSTRAINT "NovelShelfItem_userId_fkey" FOREIGN KEY ("userId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "NovelShelfItem" ADD CONSTRAINT "NovelShelfItem_bookId_fkey" FOREIGN KEY ("bookId") REFERENCES "NovelBook"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "NovelReadingProgress" ADD CONSTRAINT "NovelReadingProgress_userId_fkey" FOREIGN KEY ("userId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "NovelReadingProgress" ADD CONSTRAINT "NovelReadingProgress_bookId_fkey" FOREIGN KEY ("bookId") REFERENCES "NovelBook"("id") ON DELETE CASCADE ON UPDATE CASCADE;
