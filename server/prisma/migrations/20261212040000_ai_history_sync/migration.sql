ALTER TABLE "User"
ADD COLUMN "aiHistoryInitializedAt" TIMESTAMP(3);

CREATE TABLE "AiChatMessage" (
    "id" TEXT NOT NULL,
    "sequence" BIGSERIAL NOT NULL,
    "userId" TEXT NOT NULL,
    "role" TEXT NOT NULL,
    "mode" TEXT NOT NULL DEFAULT 'chat',
    "content" TEXT NOT NULL,
    "type" TEXT NOT NULL DEFAULT 'TEXT',
    "attachmentKey" TEXT,
    "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT "AiChatMessage_pkey" PRIMARY KEY ("id")
);

CREATE UNIQUE INDEX "AiChatMessage_sequence_key" ON "AiChatMessage"("sequence");
CREATE INDEX "AiChatMessage_userId_sequence_idx" ON "AiChatMessage"("userId", "sequence");

ALTER TABLE "AiChatMessage"
ADD CONSTRAINT "AiChatMessage_userId_fkey"
FOREIGN KEY ("userId") REFERENCES "User"("id")
ON DELETE CASCADE ON UPDATE CASCADE;
