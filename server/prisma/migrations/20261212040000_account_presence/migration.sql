ALTER TABLE "User"
  ADD COLUMN "presenceStatus" TEXT NOT NULL DEFAULT '在线',
  ADD COLUMN "presenceCustomText" TEXT NOT NULL DEFAULT '',
  ADD COLUMN "presenceSymbol" TEXT NOT NULL DEFAULT '●';
