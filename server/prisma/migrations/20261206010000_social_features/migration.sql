ALTER TABLE "User"
  ADD COLUMN "bio" TEXT NOT NULL DEFAULT '',
  ADD COLUMN "avatarUrl" TEXT;

ALTER TABLE "Conversation"
  ADD COLUMN "announcement" TEXT;

ALTER TABLE "ConversationMember"
  ADD COLUMN "role" TEXT NOT NULL DEFAULT 'MEMBER',
  ADD COLUMN "nickname" TEXT;

ALTER TABLE "Message"
  ADD COLUMN "recalledAt" TIMESTAMP(3);

CREATE TABLE "FriendProfile" (
  "id" TEXT NOT NULL,
  "ownerId" TEXT NOT NULL,
  "friendId" TEXT NOT NULL,
  "remark" TEXT,
  "groupName" TEXT NOT NULL DEFAULT '我的好友',
  "specialCare" BOOLEAN NOT NULL DEFAULT false,
  "blocked" BOOLEAN NOT NULL DEFAULT false,
  CONSTRAINT "FriendProfile_pkey" PRIMARY KEY ("id")
);
CREATE UNIQUE INDEX "FriendProfile_ownerId_friendId_key" ON "FriendProfile"("ownerId", "friendId");
CREATE INDEX "FriendProfile_ownerId_groupName_idx" ON "FriendProfile"("ownerId", "groupName");
ALTER TABLE "FriendProfile" ADD CONSTRAINT "FriendProfile_ownerId_fkey"
  FOREIGN KEY ("ownerId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "FriendProfile" ADD CONSTRAINT "FriendProfile_friendId_fkey"
  FOREIGN KEY ("friendId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE;

CREATE TABLE "Moment" (
  "id" TEXT NOT NULL,
  "authorId" TEXT NOT NULL,
  "content" TEXT NOT NULL,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  "updatedAt" TIMESTAMP(3) NOT NULL,
  CONSTRAINT "Moment_pkey" PRIMARY KEY ("id")
);
CREATE INDEX "Moment_createdAt_idx" ON "Moment"("createdAt");
CREATE INDEX "Moment_authorId_createdAt_idx" ON "Moment"("authorId", "createdAt");
ALTER TABLE "Moment" ADD CONSTRAINT "Moment_authorId_fkey"
  FOREIGN KEY ("authorId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE;

CREATE TABLE "MomentLike" (
  "id" TEXT NOT NULL,
  "momentId" TEXT NOT NULL,
  "userId" TEXT NOT NULL,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT "MomentLike_pkey" PRIMARY KEY ("id")
);
CREATE UNIQUE INDEX "MomentLike_momentId_userId_key" ON "MomentLike"("momentId", "userId");
ALTER TABLE "MomentLike" ADD CONSTRAINT "MomentLike_momentId_fkey"
  FOREIGN KEY ("momentId") REFERENCES "Moment"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "MomentLike" ADD CONSTRAINT "MomentLike_userId_fkey"
  FOREIGN KEY ("userId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE;

CREATE TABLE "MomentComment" (
  "id" TEXT NOT NULL,
  "momentId" TEXT NOT NULL,
  "userId" TEXT NOT NULL,
  "content" TEXT NOT NULL,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT "MomentComment_pkey" PRIMARY KEY ("id")
);
CREATE INDEX "MomentComment_momentId_createdAt_idx" ON "MomentComment"("momentId", "createdAt");
ALTER TABLE "MomentComment" ADD CONSTRAINT "MomentComment_momentId_fkey"
  FOREIGN KEY ("momentId") REFERENCES "Moment"("id") ON DELETE CASCADE ON UPDATE CASCADE;
ALTER TABLE "MomentComment" ADD CONSTRAINT "MomentComment_userId_fkey"
  FOREIGN KEY ("userId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE;

CREATE TABLE "Favorite" (
  "id" TEXT NOT NULL,
  "userId" TEXT NOT NULL,
  "kind" TEXT NOT NULL,
  "content" TEXT NOT NULL,
  "sourceId" TEXT,
  "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT "Favorite_pkey" PRIMARY KEY ("id")
);
CREATE INDEX "Favorite_userId_createdAt_idx" ON "Favorite"("userId", "createdAt");
ALTER TABLE "Favorite" ADD CONSTRAINT "Favorite_userId_fkey"
  FOREIGN KEY ("userId") REFERENCES "User"("id") ON DELETE CASCADE ON UPDATE CASCADE;
