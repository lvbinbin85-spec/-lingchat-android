CREATE TABLE "MessageDeletion" (
  "messageId" TEXT NOT NULL,
  "userId" TEXT NOT NULL,
  "deletedAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT "MessageDeletion_pkey" PRIMARY KEY ("messageId", "userId")
);

CREATE INDEX "MessageDeletion_userId_deletedAt_idx"
  ON "MessageDeletion"("userId", "deletedAt");

ALTER TABLE "MessageDeletion"
  ADD CONSTRAINT "MessageDeletion_messageId_fkey"
  FOREIGN KEY ("messageId") REFERENCES "Message"("id")
  ON DELETE CASCADE ON UPDATE CASCADE;

ALTER TABLE "MessageDeletion"
  ADD CONSTRAINT "MessageDeletion_userId_fkey"
  FOREIGN KEY ("userId") REFERENCES "User"("id")
  ON DELETE CASCADE ON UPDATE CASCADE;
