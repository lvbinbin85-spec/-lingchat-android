# Three-person Cloudflare Realtime SFU migration plan

## Product requirement

- One shared room for exactly three participants.
- Participants may be in different cities or provinces in mainland China.
- Microphones are on by default for a continuous voice room; cameras are off by default and can be enabled occasionally.
- The app must not configure a payment method or deploy a billable media service until a provider-enforced hard spending cap / hard stop is verified.
- Keep the existing one-to-one P2P implementation available until the SFU path passes device tests.

## Important connectivity qualification

This architecture cannot promise that every network in mainland China can connect under every condition. Cloudflare documents that mainland-China visitors may be served from outside mainland China and that traffic crossing China's network boundaries can have higher latency and lower reliability. Cloudflare Realtime TURN explicitly does not run on the Cloudflare China Network; TURN traffic from China connects to Cloudflare locations outside China.

Therefore:
- Treat mainland-China connectivity as a test requirement, not a guarantee.
- Test all four mainland mobile operators: China Mobile, China Unicom, China Telecom, and China Broadcasting Network (CBN / 中国广电), where available, plus Wi-Fi and mobile data.
- Include CBN SIMs as a distinct operator test even though CBN shares parts of its 5G radio access network with China Mobile; its core network, subscriber routing, APN/IMS configuration, and service path are not identical to a China Mobile subscription.
- Record the actual serving network / RAT / band when the handset exposes it; verify CBN 700 MHz (n28) handset compatibility and do not assume every handset supports it.
- Test UDP-restricted networks and the documented TURN transports (UDP/TCP/TLS) where supported.
- Report connection failures clearly; never imply a call is connected until media is flowing.
- Do not claim "any distance / anywhere in China" until real-device tests establish an acceptable success rate.

## Proposed topology

Three Android clients connect independently to one Cloudflare Realtime SFU room:
- Each client publishes one Opus audio track.
- Each client subscribes to the other two participants' audio tracks.
- Camera tracks are absent by default; enabling video adds a video publication and subscriptions only for authorized room members.
- The backend owns room membership, authorization, Cloudflare SFU App Secret, session creation, and publication/track discovery.
- Android clients receive only short-lived, room-scoped connection data; never expose the Cloudflare App Secret in the APK.

## Existing repository components to adapt

- Android: `app/src/main/java/com/lingchat/app/P2pCallClient.kt` currently creates a single PeerConnection and uses Cloudflare STUN only. It is not a three-person mesh/SFU client and has no TURN configuration.
- Signaling Worker: `workers/rtc-signal/src/index.js` currently authorizes a pair of users (`sub` and `peerId`) and forwards signals to that peer. It needs room membership and participant fan-out semantics, or a separately designed room signaling endpoint.
- API: `server/src/server.ts` currently has call transport selection and P2P ticket logic. SFU session creation must be server-side and authenticated.
- Android currently bundles LiveKit's WebRTC classes. This does not by itself make the client compatible with Cloudflare SFU; implement against Cloudflare's documented standard WebRTC + Connection API flow and verify the bundled WebRTC API/version.

## Implementation sequence

1. Confirm Cloudflare SFU API request/response shapes and Android WebRTC compatibility using official docs and a local compile-only prototype.
2. Add room-level backend contracts: create/join/leave, exactly-three participant cap, membership checks, short-lived endpoint credentials, session lifecycle, and track discovery.
3. Add Worker room signaling with authenticated room membership and fan-out; preserve the current P2P endpoints.
4. Implement Android SFU client lifecycle: create session, offer/answer exchange, publish audio, subscribe to remote audio, mute/unmute, optional camera publication, leave/cleanup, bounded reconnect.
5. Add metering and protective application thresholds. These are secondary safeguards only and must never be represented as a provider-enforced billing cap.
6. Add automated tests and build APKs through GitHub Actions.
7. Run a 24-hour three-device voice test, then test occasional video and poor-network recovery across China Mobile, China Unicom, China Telecom, and China Broadcasting Network (CBN / 中国广电).
8. Only after the user explicitly approves and a hard billing stop is verified, consider deployment.

## Non-negotiable cost safety

Cloudflare Realtime SFU and TURN share a 1,000 GB/month free egress allowance; traffic sent from Cloudflare to clients is the billable direction. Published pricing states $0.05/GB after the free allowance. Application-side counters can lag or differ from provider billing and cannot guarantee zero overage.

Until a provider-enforced cap is confirmed:
- Do not add a payment method.
- Do not deploy or activate the SFU app for real users.
- Do not configure automatic paid overages.
- Keep test traffic minimal and stop tests well below the free allowance.
- If hard-stop controls cannot be verified, this provider does not satisfy the user's zero-bill requirement.

## Acceptance criteria

- Exactly three participants can join the same room from separate networks.
- Each participant hears both other participants without echo/feedback under normal conditions.
- Audio continues with screen off/background operation subject to Android foreground-service and battery policy requirements.
- Camera is off by default and can be enabled/disabled without dropping audio.
- A participant leaving does not terminate the other two participants' room.
- Network loss produces a visible reconnecting state and a bounded timeout/failure state.
- Test results include carrier, access network, region, device/Android version, join success, time-to-first-audio, packet loss/jitter where measurable, reconnect result, and egress consumption.
- No billing-capable production deployment occurs without a verified provider-side hard stop.
