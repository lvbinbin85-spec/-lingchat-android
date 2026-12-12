ALTER TABLE "AuthSession"
ADD COLUMN "legacyJtiHash" TEXT;

CREATE UNIQUE INDEX "AuthSession_legacyJtiHash_key"
ON "AuthSession"("legacyJtiHash");
