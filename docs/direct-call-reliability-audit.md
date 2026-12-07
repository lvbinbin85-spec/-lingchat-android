# Direct friend-call reliability audit

## Verified current implementation

- The API creates one-to-one calls through `POST /v1/calls`, sends a `call.invite` event over the authenticated app WebSocket, and expires unanswered invitations after 45 seconds.
- The Android app displays the incoming-call dialog only after receiving that WebSocket event.
- The app-level realtime WebSocket is intentionally closed on Android `ON_STOP` and reconnected on `ON_START`. Therefore incoming call delivery is foreground-only today; a locked/background/killed app is not guaranteed to receive an invite.
- There is no Firebase Messaging dependency, `google-services.json`, push-token registration endpoint, or push-token table in the current repository. Reliable background/killed-process incoming-call notifications require a push delivery integration and Android notification handling.
- Active calls and their 45-second timeout are stored in process-local `Map` instances in the API. A server restart or multiple API instances can lose or disagree about ringing-call state. This must be moved to shared persistent/atomic state before production reliability claims.
- The P2P API response currently supplies only Cloudflare STUN. The Android P2P client constructs its PeerConnection with a hard-coded STUN-only ICE configuration and does not consume server-provided ICE server configuration. Symmetric NAT and restrictive carrier networks can therefore fail to establish media.
- The P2P client reports the UI as connected when ICE reaches CONNECTED/COMPLETED. This is transport state, not proof that remote audio packets are being received and rendered. A later media-health check should use WebRTC stats and audio-track state before displaying a fully connected state.

## Changes made in this branch

- Separate the signaling state "accepted" from actual P2P media connection. The caller now starts P2P negotiation after the accept event, while the call UI remains in the accepted/connecting phase until the WebRTC client reports its connection state.
- Keep the existing one-to-one API and P2P signaling protocol intact; no deployment or paid service has been enabled.

## Required next implementation work

1. Add FCM token registration, secure token storage, server-side push delivery, Android notification channels, full-screen incoming-call notification where permitted, and notification actions for answer/reject. This requires Firebase project configuration and server credentials; do not commit credentials to Git.
2. Move active call lifecycle to shared database/atomic state with idempotent accept/reject/end transitions and multi-instance-safe timeout handling.
3. Add optional TURN ICE server support with short-lived credentials held behind the backend. Do not activate Cloudflare TURN until the user explicitly approves and a provider-enforced no-overage hard stop is verified.
4. Pass ICE server configuration from the authenticated call API response into the Android PeerConnection rather than hard-coding STUN.
5. Add WebRTC media-health checks, call-state telemetry, and bounded recovery. Do not equate invitation acceptance or ICE connectivity alone with audible media.
6. Run automated Android compilation, then real-device two-account call tests in both directions, foreground/background/locked states, Wi-Fi/mobile transitions, and all four mainland operators where available.

## Release gate

A successful CI build proves compilation only. It does not prove that Android push notifications arrive, that two devices can exchange audio, or that China Mobile, China Unicom, China Telecom, and China Broadcasting Network paths work. Production release remains blocked until those device tests pass.
