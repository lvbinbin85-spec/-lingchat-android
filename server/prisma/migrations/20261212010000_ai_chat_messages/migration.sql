CREATE TABLE "AiChatMessage" (
    "id" TEXT NOT NULL,
    "userId" TEXT NOT NULL,
    "clientMessageId" TEXT NOT NULL,
    "text" TEXT NOT NULL,
    "fromMe" BOOLEAN NOT NULL,
    "time" TEXT NOT NULL DEFAULT '现在',
    "type" TEXT NOT NULL DEFAULT 'TEXT',
    "attachmentKey" TEXT,
    "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT "AiChatMessage_pkey" PRIMARY KEY ("id")
);

CREATE UNIQUE INDEX "AiChatMessage_userId_clientMessageId_key"
    ON "AiChatMessage"("userId", "clientMessageId");

CREATE INDEX "AiChatMessage_userId_createdAt_idx"
    ON "AiChatMessage"("userId", "createdAt");

ALTER TABLE "AiChatMessage"
    ADD CONSTRAINT "AiChatMessage_userId_fkey"
    FOREIGN KEY ("userId") REFERENCES "User"("id")
    ON DELETE CASCADE ON UPDATE CASCADE;

ALTER TABLE "User" ADD COLUMN "aiHistoryClearedAt" TIMESTAMP(3);
