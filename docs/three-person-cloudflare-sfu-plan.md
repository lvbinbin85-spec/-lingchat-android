# Cloudflare Realtime SFU — one-to-one friend calling

## Product requirement

This feature is for WeChat/QQ-style **one-to-one calls from any individual friend chat**. It is not group calling.

- A user may add and keep any number of friends; friend count is not the call participant limit.
- From each direct friend conversation, either person can initiate a voice or video call.
- Every call contains exactly two participants: the caller and the selected friend.
- Calls to different friends are independent sessions. A user may have only the app's explicitly supported concurrent-call policy at a time; separate calls must never mix media or expose another friend's tracks.
- Audio/video should work across geographic distance whenever both devices have a usable network path. No provider can guarantee connectivity on every carrier, firewall, VPN, or weak network.
- Incoming call, accept, decline, cancel, busy, missed, hang-up, reconnect, mute, camera, speaker/earpiece, and Bluetooth behavior must reflect actual call state.

## Architecture

- Cloudflare Realtime SFU forwards media; the application backend handles authentication, friend authorization, call invitations, participant discovery, and credentials.
- Each accepted participant owns one publish session and one subscribe session per call.
- Each participant publishes microphone audio and optionally camera video.
- Each participant subscribes only to the other accepted friend in that same call.
- Every endpoint verifies the remote publisher belongs to the one authorized friend in that call.
- Keep Cloudflare App ID/Secret only in backend environment variables:
  - `CLOUDFLARE_REALTIME_APP_ID`
  - `CLOUDFLARE_REALTIME_APP_SECRET`
- Keep Cloudflare TURN key ID/secret only in backend environment variables:
  - `CLOUDFLARE_TURN_KEY_ID`
  - `CLOUDFLARE_TURN_KEY_SECRET`
- Never embed any long-lived Cloudflare secret in Android source, build configuration, or APK.
- The backend issues short-lived TURN ICE credentials to authenticated, accepted call participants; the TURN key itself never leaves the backend.

## Implemented scaffolding

Backend routes currently added:
- `GET /v1/calls/:callId/sfu/ice-servers`: issues short-lived Cloudflare TURN credentials for an accepted call participant; falls back to Cloudflare STUN only when TURN keys are not configured.
- `POST /v1/calls/:callId/sfu/session`: creates and records participant-owned publish/subscribe sessions.
- `POST /v1/calls/:callId/sfu/publish`: forwards the local microphone/camera offer to Cloudflare and returns the SFU answer.
- `GET /v1/calls/:callId/sfu/remote-publication`: exposes the one accepted friend's authorized publication only.
- `POST /v1/calls/:callId/sfu/subscribe`: requests the friend's audio and optional video tracks and returns an SFU offer.
- `POST /v1/calls/:callId/sfu/renegotiate`: completes the SFU offer/answer exchange.

Android's active direct-call UI now routes Cloudflare calls to `CloudflareSfuCallClient.kt`. The client requests ICE configuration from the backend and uses short-lived TURN credentials when configured. Android compile and backend smoke tests do not prove real media connectivity.

## Remaining work

1. Android now waits briefly for transient ICE disconnections, then makes up to three fresh-session recovery attempts with increasing delays; a manual reconnect action is available after those attempts fail. Remaining work: network-change callbacks, session/track observability, and TURN credential refresh for calls longer than the credential TTL.
2. Ensure the call is not marked connected until both PeerConnections are connected and remote audio is actually received.
3. Implement safe cleanup on hang-up, decline, cancellation, process death, and failed negotiation.
4. Verify remote audio, video, mute, camera toggle, speaker/earpiece, Bluetooth, background, lock screen, and notification behavior.
5. Add backend tests proving:
   - direct conversations with exactly two members can call;
   - group conversations cannot start calls;
   - every call has exactly two participants;
   - a user's many separate friend conversations do not create a global friend-count restriction;
   - one user's publication is never exposed to another call.
6. Run two-device tests in both directions, then test China Mobile, China Unicom, China Telecom, China Broadcasting Network, Wi-Fi, VPN, and UDP-restricted networks where available. Record observed results rather than promising universal carrier coverage.

## Network and cost safeguards

- Geographic distance itself is not a call restriction; actual connectivity depends on routing, firewall/NAT behavior, and available ICE/TURN paths.
- Cloudflare's global SFU does not guarantee every mainland-China carrier path. Validate on physical devices and actual networks.
- Cloudflare TURN credentials are short-lived (currently requested with a 24-hour TTL) and the TURN key remains backend-only.
- The 1,000 GB Realtime allowance is shared account egress, not free mobile data for users.
- Do not enable paid overages or production media traffic until billing controls are verified.
- Do not deploy the feature branch to production or generate the release APK until development and device testing are complete and the user confirms release.
