# Cloudflare Realtime SFU migration plan

## Product priority

The primary goal is a dependable, familiar one-to-one voice/video call between friends, like WeChat or QQ:
- A caller can start an audio or video call from a friend conversation.
- The recipient reliably sees an incoming-call prompt and can answer or decline.
- Both sides hear each other; video is optional and can be switched on/off during the call.
- Mute, camera toggle, speaker/earpiece route, hang-up, call states, and cleanup must reflect the real device/connection state.
- Temporary network loss should produce a clear reconnecting state and bounded recovery.
- Group calls are a later extension. Do not let group-call complexity delay or destabilize one-to-one calling.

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
- Endpoints publish audio/video tracks to Cloudflare Realtime SFU and subscribe to the other authorized participant's tracks. The app backend remains responsible for participant discovery and permissions.
- Keep call invitations, ringing/accept/decline, call history, and user presence in the existing app backend/WebSocket/FCM path; do not overload media signaling with business state.

## Implementation sequence

1. Confirm the Cloudflare Connection API request/response flow and choose a maintained Android WebRTC implementation. Build a small compile-only native WebRTC proof before replacing the current LiveKit call screen.
2. Add server-side Cloudflare SFU app credentials and session/track lifecycle APIs. Store App ID and App Secret only as backend secrets. Never expose the App Secret to Android.
3. Implement one-to-one media first: create endpoint session, publish microphone, subscribe to the friend's audio, negotiate SDP, and verify actual two-way audio.
4. Add optional camera publication/subscription and remote video rendering. Camera remains off for audio-only calls.
5. Add speaker/earpiece/Bluetooth routing, mute/camera state synchronization, connection-state reporting, and safe resource cleanup.
6. Add bounded reconnect: create a replacement session after a failed/closed PeerConnection, re-publish local tracks, rediscover and resubscribe to the other participant's tracks, and update backend state idempotently.
7. Keep existing call invite/answer/decline/cancel/timeout behavior, and test the entire one-to-one incoming-call path separately from media.
8. After one-to-one calls pass automated checks and real-device tests, extend the same room/session model to group calls without making group calls a release prerequisite.
9. Test Wi-Fi/mobile handoff, UDP-restricted networks, temporary packet loss, background/lock-screen behavior, and real devices on China Mobile, China Unicom, China Telecom, and China Broadcasting Network (中国广电), where available. Record actual results; do not claim universal coverage without measurements.
10. Generate the release APK only after the user confirms all development work is complete.

## Current backend scaffolding

The API now has authenticated Cloudflare Realtime session primitives for accepted one-to-one participants:
- `POST /v1/calls/:callId/sfu/session` with `purpose: "publish"` or `"subscribe"` creates and records a participant-owned SFU session.
- `POST /v1/calls/:callId/sfu/publish` registers the participant's microphone/camera offer and returns the SFU answer.
- `GET /v1/calls/:callId/sfu/remote-publication` exposes only the accepted friend's authorized publisher session and track names.
- `POST /v1/calls/:callId/sfu/subscribe` requests the accepted friend's published audio (and video for video calls) and returns the SFU offer.
- `POST /v1/calls/:callId/sfu/renegotiate` submits the endpoint's answer to complete an SFU-offer exchange.

Backend-only environment variables:
- `CLOUDFLARE_REALTIME_APP_ID`
- `CLOUDFLARE_REALTIME_APP_SECRET`

The App Secret must exist only in the backend secret store. Do not add it to Android build configuration, source control, or logs.

These endpoints are scaffolding, not a completed call path. The Android app still uses LiveKit `RoomScope` for the active media UI, and call creation/capability selection has not yet been switched to Cloudflare. Do not advertise Cloudflare calls as available until the native Android PeerConnection flow consumes these endpoints and real two-device media is verified.

## Mainland China connectivity qualification

Cloudflare Realtime SFU uses WebRTC and ICE. STUN helps discover network paths; TURN may be needed where direct UDP connectivity fails. Cloudflare's global edge does not guarantee every mainland-China carrier/network path will connect reliably. Treat China Mobile, China Unicom, China Telecom, China Broadcasting Network, Wi-Fi, and restrictive networks as real-device test cases, not guaranteed coverage.

## Cost and release safeguards

- The 1,000 GB allowance is shared account-level Cloudflare Realtime egress, not per user and not mobile data supplied to app users.
- Do not place the Cloudflare App Secret in the Android app.
- Do not assume an application-side byte counter is a hard billing cap.
- Do not enable paid overages or deploy production media traffic until account-side billing controls and spending behavior have been verified.
- Automated compile/API tests are not proof of real media connectivity, carrier compatibility, or billing enforcement.

## Acceptance criteria: one-to-one first

- Two friends on separate Android devices can call each other in both directions.
- Incoming-call delivery, answer, decline, cancel, busy, missed, and unreachable states are accurate.
- Both directions of audio work with no persistent one-way audio.
- Audio-only calls do not activate the camera.
- Video can be enabled/disabled without dropping audio.
- Mute, speaker/earpiece, Bluetooth, and hang-up work and reflect actual device state.
- Temporary network loss shows reconnecting, recovers within a bounded interval when possible, or reports a clear failure.
- Backgrounding, screen lock, process recreation, and notification behavior are tested within Android platform restrictions.
- Hang-up releases microphone/camera and removes stale call state.
- Automated tests and successful compilation are reported separately from real-device/carrier tests.
