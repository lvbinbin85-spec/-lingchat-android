# Android incoming-call push prerequisites

## Current limitation

The app-level realtime WebSocket is deliberately connected only while the app is foregrounded. The API sends `call.invite` to connected sockets in the current server process. Therefore an incoming call is not guaranteed to reach a phone after the app is backgrounded, force-stopped, disconnected, or the server restarts.

A foreground service for an already active call does not replace push delivery for a new incoming call.

## Required Firebase setup

Before implementing and enabling FCM delivery, create a Firebase project owned by the app owner and add an Android app with package name:

```
com.lingchat.app
```

Required project-side items:

1. Enable Firebase Cloud Messaging.
2. Download the matching `google-services.json` for the Android app.
3. Create a Firebase Admin service-account credential for the backend.
4. Keep the Admin credential out of Git and source files. Store it only as a protected Render environment secret (for example, `FIREBASE_SERVICE_ACCOUNT_JSON`).
5. Provide the Android configuration to the build securely; do not commit private credentials or paste them into chat.

## Implementation sequence after configuration is available

1. Add Firebase Messaging to Android and register a `FirebaseMessagingService`.
2. Request Android 13+ notification permission and create a high-importance incoming-call notification channel.
3. Obtain the FCM registration token and send it to an authenticated API endpoint.
4. Persist tokens per user/device in PostgreSQL; support token refresh, logout/unregister, and invalid-token cleanup.
5. Send high-priority FCM data messages for incoming invitations and call cancellation/rejection/end events.
6. On receipt, validate the call with the authenticated API before presenting the incoming-call UI. Never trust notification payloads as authorization.
7. Add a properly declared Android foreground call service for an accepted/active call, with the required microphone/camera foreground-service types and runtime permissions.
8. Keep WebSocket as the foreground real-time path; use FCM as the wake-up/invitation path, not as a media transport.

## Acceptance tests

- App foregrounded, backgrounded, screen locked, process reclaimed, and user logged out.
- Wi-Fi to mobile-data handoff and airplane-mode recovery.
- Both phones on China Mobile, China Unicom, China Telecom, and China Broadcasting Network where available.
- Incoming call, caller cancellation, reject, timeout, duplicate notification, expired invitation, and already-busy recipient.
- Android notification permission denied and battery optimization enabled.
- Confirm that a force-stopped app may not receive FCM until the user launches it again; do not promise guaranteed delivery in that state.

## Cost and security guardrails

- Do not enable a paid messaging or media service without explicit approval.
- Do not put Firebase Admin service-account JSON, TURN passwords, or signing secrets in the repository.
- FCM push delivery does not carry audio/video. Media still requires the separately configured WebRTC transport.
