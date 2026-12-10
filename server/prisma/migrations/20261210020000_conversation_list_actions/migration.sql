ALTER TABLE "ConversationMember"
  ADD COLUMN "isHidden" BOOLEAN NOT NULL DEFAULT false,
  ADD COLUMN "isMarkedUnread" BOOLEAN NOT NULL DEFAULT false;
