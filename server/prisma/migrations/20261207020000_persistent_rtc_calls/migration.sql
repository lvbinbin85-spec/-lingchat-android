CREATE TABLE "RtcCall" (
    "callId" TEXT NOT NULL,
    "conversationId" TEXT NOT NULL,
    "callerId" TEXT NOT NULL,
    "callerName" TEXT NOT NULL,
    "calleeId" TEXT NOT NULL,
    "calleeName" TEXT NOT NULL,
    "participantsJson" TEXT NOT NULL,
    "mediaType" TEXT NOT NULL,
    "roomName" TEXT NOT NULL,
    "transport" TEXT NOT NULL,
    "status" TEXT NOT NULL,
    "expiresAt" TIMESTAMP(3),
    "createdAt" TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "updatedAt" TIMESTAMP(3) NOT NULL,
    "endedAt" TIMESTAMP(3),

    CONSTRAINT "RtcCall_pkey" PRIMARY KEY ("callId")
);

CREATE INDEX "RtcCall_status_expiresAt_idx" ON "RtcCall"("status", "expiresAt");
CREATE INDEX "RtcCall_conversationId_createdAt_idx" ON "RtcCall"("conversationId", "createdAt");
CREATE INDEX "RtcCall_callerId_createdAt_idx" ON "RtcCall"("callerId", "createdAt");
