ALTER TABLE "User" ADD COLUMN "conversationPreferencesMigratedAt" TIMESTAMP(3);

ALTER TABLE "ConversationMember"
  ADD COLUMN "isPinned" BOOLEAN NOT NULL DEFAULT false,
  ADD COLUMN "isMuted" BOOLEAN NOT NULL DEFAULT false;
