# Cloudflare Realtime SFU migration plan

## Product priority

The goal is a dependable, familiar voice/video calling experience for both one-to-one and group conversations:
- A caller can start an audio or video call from a direct or group conversation.
- Each invited friend receives an incoming-call prompt and can answer or decline independently.
- Accepted participants can hear one another; video is optional and can be switched on/off.
- Mute, camera toggle, speaker/earpiece route, participant list, hang-up, call states, and cleanup must reflect real device/connection state.
- Temporary network loss should produce a clear reconnecting state and bounded recovery.
- The first group-call release target is up to 16 simultaneous participants including the caller. This is a practical initial product limit for mobile bandwidth, CPU, and video rendering—not a Cloudflare hard limit. The room model must remain extensible, and the limit should be raised only after load and device testing.

## Cloudflare Realtime SFU and the 1,000 GB allowance

Cloudflare Realtime SFU is the intended media relay. It is not a mobile-data provider and does not give each app user 1,000 GB of free phone data.

Cloudflare's published allowance is 1,000 GB per account per month of outbound data from Cloudflare to clients, shared by Realtime SFU and TURN. Traffic sent by clients into Cloudflare is not charged as SFU egress. Usage above the allowance is published at $0.05/GB. The allowance reduces the operator's media-relay bill; users still use their own Wi-Fi or mobile-data plan.

The app must not assume the allowance is unlimited, per-user, or a provider-enforced hard spending cap. Track usage, set conservative application-side warnings/limits, and do not activate billable production usage until account billing controls and overage behavior have been verified.

## Current implementation status (do not misrepresent)

- `workers/rtc-signal` is a pairwise WebRTC signaling relay. It forwards offer/answer/ICE messages; it does not carry media and is not a Cloudflare Realtime SFU integration.
- Android's current call screen uses LiveKit `RoomScope` and the `io.livekit:livekit-android` SDK for media.
- The backend currently issues LiveKit room URLs/tokens for the active SFU media path.
- Therefore, Cloudflare Realtime SFU media is **not yet integrated**. A Cloudflare signaling Worker alone does not route voice/video through the 1,000 GB Realtime SFU allowance.

## Target architecture

- Android owns native WebRTC PeerConnections, microphone/camera capture, audio routing, remote-track rendering, ICE state, and reconnect behavior.
- The existing application backend authenticates users, checks friend/call membership, creates Cloudflare SFU sessions, performs authorized Connection API operations, tracks published tracks, and returns only session-scoped connection data to Android.
- The Cloudflare Realtime App Secret remains server-side and must never be placed in the APK, client config, logs, or chat.
- Each accepted endpoint publishes its audio/video tracks to Cloudflare Realtime SFU. Each endpoint subscribes to all other accepted and authorized publishers in the room. A receiving session may subscribe to multiple publishers in one batch; the backend remains responsible for participant discovery, authorization, and track-to-member mapping.
- Group subscriptions must respect Cloudflare's 64-track-per-request limit, serialize mutations on each session, and avoid duplicate subscriptions. The app should use selective video subscription/quality policies as group size grows.
- Keep call invitations, ringing/accept/decline, call history, and user presence in the existing app backend/WebSocket/FCM path; do not overload media signaling with business state.

## Implementation sequence

1. Confirm the Cloudflare Connection API request/response flow and choose a maintained Android WebRTC implementation. Build a small compile-only native WebRTC proof before replacing the current LiveKit call screen.
2. Add server-side Cloudflare SFU app credentials and session/track lifecycle APIs. Store App ID and App Secret only as backend secrets. Never expose the App Secret to Android.
3. Implement two-party media first on the native Cloudflare client: publish microphone, subscribe to the other participant, negotiate SDP, and verify actual two-way audio.
4. Add optional camera publication/subscription, remote video rendering, speaker/earpiece/Bluetooth routing, mute/camera synchronization, and safe cleanup.
5. Extend the same SFU room model to group calls: publish once per participant, discover all accepted publishers, subscribe to every other participant, map remote tracks back to member identities, and handle joins/leaves/rejections.
6. Add late-join subscription updates and bounded reconnect. Serialize all mutations per SFU session, avoid duplicate subscriptions, and replace sessions after uncertain/failed negotiation outcomes.
7. Keep existing call invite/answer/decline/cancel/timeout behavior, and test direct and group incoming-call paths separately from media.
8. Test group audio first, then multi-video with selective quality/subscription policies. The initial group target is up to 16 total participants.
9. Test Wi-Fi/mobile handoff, UDP-restricted networks, temporary packet loss, background/lock-screen behavior, and real devices on China Mobile, China Unicom, China Telecom, and China Broadcasting Network (中国广电), where available. Record actual results; do not claim universal coverage without measurements.
10. Generate the release APK only after the user confirms all development work is complete.

## Current backend scaffolding

The API now has authenticated Cloudflare Realtime session primitives for group rooms:
- `POST /v1/calls/:callId/sfu/session` with `purpose: "publish"` or `"subscribe"` creates and records a participant-owned SFU session.
- `POST /v1/calls/:callId/sfu/publish` registers one participant's microphone/camera offer and returns the SFU answer.
- `GET /v1/calls/:callId/sfu/remote-publication` returns all accepted friends' authorized publisher sessions and track names, plus a readiness flag.
- `POST /v1/calls/:callId/sfu/subscribe` requests every other accepted participant's published audio (and video for video calls) in one receiving session, and returns the SFU offer plus publisher identity mapped to each receiving MID.
- `POST /v1/calls/:callId/sfu/renegotiate` submits the endpoint's answer to complete an SFU-offer exchange.
- Group call admission currently allows up to 16 total participants, including the caller. The conversation may have more members, but the current call-start route rejects groups larger than 16.
- Android now has a compile-checked native SFU client scaffold that can request the group publisher set and map returned video MIDs to participant IDs. It is not yet connected to the call UI or verified on two or more physical devices.

Backend-only environment variables:
- `CLOUDFLARE_REALTIME_APP_ID`
- `CLOUDFLARE_REALTIME_APP_SECRET`

The App Secret must exist only in the backend secret store. Do not add it to Android build configuration, source control, or logs.

These endpoints and the Android client are scaffolding, not a completed call path. The active call UI still uses LiveKit `RoomScope`, and call creation/capability selection has not yet been switched to Cloudflare. Late-join subscription updates, reconnect, full participant video UI, credentials, and physical-device validation remain outstanding. Do not advertise Cloudflare calls as available until the native Android PeerConnection flow consumes these endpoints and real two-or-more-device media is verified.

## Mainland China connectivity qualification

Cloudflare Realtime SFU uses WebRTC and ICE. STUN helps discover network paths; TURN may be needed where direct UDP connectivity fails. Cloudflare's global edge does not guarantee every mainland-China carrier/network path will connect reliably. Treat China Mobile, China Unicom, China Telecom, China Broadcasting Network, Wi-Fi, and restrictive networks as real-device test cases, not guaranteed coverage.

## Cost and release safeguards

- The 1,000 GB allowance is shared account-level Cloudflare Realtime egress, not per user and not mobile data supplied to app users.
- Do not place the Cloudflare App Secret in the Android app.
- Do not assume an application-side byte counter is a hard billing cap.
- Do not enable paid overages or deploy production media traffic until account-side billing controls and spending behavior have been verified.
- Automated compile/API tests are not proof of real media connectivity, carrier compatibility, or billing enforcement.

## Acceptance criteria: direct and group calls

- Two friends on separate Android devices can call each other in both directions.
- A group call can admit up to 16 participants including the caller; each accepted participant can hear all other accepted participants.
- Group participants can join, decline, or leave without ending the call for everyone else.
- In video group calls, each remote video track is associated with the correct participant and the UI remains usable on supported Android devices.
- Incoming-call delivery, answer, decline, cancel, busy, missed, and unreachable states are accurate.
- Both directions of audio work with no persistent one-way audio.
- Audio-only calls do not activate the camera.
- Video can be enabled/disabled without dropping audio.
- Mute, speaker/earpiece, Bluetooth, and hang-up work and reflect actual device state.
- Temporary network loss shows reconnecting, recovers within a bounded interval when possible, or reports a clear failure.
- Backgrounding, screen lock, process recreation, and notification behavior are tested within Android platform restrictions.
- Hang-up releases microphone/camera and removes stale call state.
- Automated tests and successful compilation are reported separately from real-device/carrier tests.
