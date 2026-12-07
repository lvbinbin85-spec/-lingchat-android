# Cloudflare Realtime SFU migration plan

Status: preparation only. This branch does not deploy services, configure billing, or enable paid products.

## Product requirements

- One room for three participants in different regions.
- Microphones are on by default and may remain connected continuously.
- Cameras are off by default and are enabled only by an explicit user action.
- Audio must be prioritized over video when network quality degrades.
- Reconnect after transient network loss and clearly report unrecoverable failures.
- The service must not incur charges beyond the free allowance. If this cannot be guaranteed by the provider, production activation is blocked.

## Current implementation findings

- `app/src/main/java/com/lingchat/app/P2pCallClient.kt` creates one WebRTC PeerConnection and uses Cloudflare STUN only. It is a peer-to-peer client, not a multi-party SFU client.
- The Android project already depends on LiveKit's Android SDK and its bundled WebRTC classes. The presence of this dependency does not make the client compatible with Cloudflare Realtime SFU automatically.
- The current signaling worker models a pair of peers (`sub` and `peerId`) and relays offer/answer/ICE messages. A three-person SFU room needs room membership and SFU-specific signaling/session setup, not a simple extension of the pairwise flow.
- Existing PR #2 and its source branch are intentionally left unchanged.

## Target media topology

Each Android device establishes one WebRTC connection to the SFU:
1. Publish one Opus microphone audio track.
2. Subscribe to the other two participants' audio tracks.
3. Publish a video track only after the user enables the camera.
4. Subscribe to remote video only when the UI and network policy allow it.

This avoids the full-mesh topology, where every participant maintains separate peer connections to every other participant.

## Required backend work

- Authenticate the user and authorize room membership before issuing SFU session credentials.
- Create a room/session abstraction with a maximum of three participants for the first release.
- Generate short-lived, participant-scoped connection credentials server-side. Never place account-level Cloudflare API secrets in the Android app.
- Keep room membership and active session state in durable storage; do not rely on a process-local map.
- Add server-side admission control and explicit room termination.
- Add reconnect handling with idempotent joins, stale participant cleanup, and bounded retries.

## Usage and billing safety gate

Cloudflare's published Realtime SFU/TURN allowance is shared. Provider-side hard-stop behavior for SFU egress has not been verified. Therefore:

- Do not attach a payment method or enable paid billing for this project.
- Do not deploy or activate SFU traffic until a provider-enforced hard cap or an account configuration that guarantees no billable overage is independently verified.
- An app-side counter is defense in depth only. It is not a substitute for provider billing enforcement because counters can lag, fail, or differ from billable egress.
- If a reliable usage signal becomes available, use conservative thresholds with a large safety reserve; block new video first, then new sessions, and terminate active sessions before the verified free allowance can be exceeded.
- Treat a failed, stale, or unavailable usage measurement as unsafe: deny new media sessions rather than assuming usage is zero.

## Android media behavior

- Default mode: microphone enabled, camera disabled.
- Camera permission and capture are requested only after the user taps the camera control.
- Preserve the audio session if video is disabled or the network is constrained.
- Adapt video resolution/frame rate and stop video before degrading audio.
- Run active calls in a correctly declared Android foreground service with call notification and required runtime permissions.
- Handle Bluetooth, wired headsets, speaker routing, audio focus, screen lock, process recreation, and notification-based hangup.
- Do not claim 24/7 reliability until tested on three physical devices over independent networks for at least 24 hours, including Wi-Fi/mobile handoffs and background operation.

## Acceptance gates before production

1. Official Cloudflare SFU API and native WebRTC interoperability are confirmed against a working sample.
2. Provider billing controls are verified to prevent billable overage; otherwise this project remains disabled.
3. Backend authorization, room limits, expiry, and reconnect tests pass.
4. Android tests cover three participants, audio-only, camera opt-in, network degradation, and app backgrounding.
5. A three-device soak test passes with measured actual egress and no unexplained usage.
6. User explicitly approves any deployment or billing-related configuration.

## Immediate next implementation steps

1. Verify the current Cloudflare Realtime SFU session/connection API and supported signaling flow.
2. Build a small isolated SFU proof of concept without changing the existing one-to-one call path.
3. Add room-scoped server authorization and usage telemetry.
4. Integrate the Android client behind a feature flag only after the proof of concept passes.
5. Keep the existing P2P path available as a fallback until the SFU path is tested.

