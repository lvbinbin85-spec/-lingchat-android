# Android incoming-call push status and prerequisites

## Current implementation status

The repository already contains the Android and API integration for incoming-call FCM:

- Android includes Firebase Messaging and a `FirebaseMessagingService`.
- When Firebase is initialized, the app obtains its FCM registration token and registers/unregisters it with the authenticated API at `/v1/push/devices`.
- Token refresh is persisted locally and re-registered when a signed-in session becomes active.
- The API stores device tokens per user and sends high-priority FCM data messages for incoming call invitations.
- The Android service treats FCM as a wake-up hint and verifies the call against the authenticated `/v1/calls/incoming` endpoint before showing a notification.
- Invalid/unregistered FCM tokens are removed by the API.
- Foreground WebSocket delivery remains the real-time path while the app is open.

## Current limitation

**Production FCM delivery is not enabled or verified yet.** The Android repository does not contain the app owner's matching `google-services.json`, and the Render production service does not have `FIREBASE_SERVICE_ACCOUNT_JSON`. Without both sides configured, Firebase initialization/token registration and server-side FCM delivery cannot be exercised end-to-end.

The app's foreground WebSocket is deliberately connected only while the app is foregrounded. Therefore an incoming call is not guaranteed to reach a phone in the background until the Firebase setup below is completed and tested.

A foreground service for an already active call does not replace push delivery for a new incoming call.

## Required Firebase setup

Create a Firebase project owned by the app owner and add an Android app with package name:

```
com.lingchat.app
```

Required project-side items:

1. Enable Firebase Cloud Messaging.
2. Download the matching `google-services.json` for the Android app.
3. Create a Firebase Admin service-account credential for the backend.
4. Keep the Admin credential out of Git and source files. Store it only as a protected Render environment secret named `FIREBASE_SERVICE_ACCOUNT_JSON`.
5. Provide the Android configuration to the build securely; do not commit private credentials or paste them into chat.
6. Verify that the Firebase project ID used by the Android app matches the service-account `project_id`.

## Acceptance tests after configuration

- Confirm Firebase initializes on a real Android device and the FCM token is registered to the signed-in user.
- Confirm token refresh re-registers the device and logout unregisters it.
- Test foregrounded, backgrounded, screen locked, process reclaimed, and user logged out.
- Test Wi-Fi to mobile-data handoff and airplane-mode recovery.
- Test China Mobile, China Unicom, China Telecom, and China Broadcasting Network where available.
- Test incoming call, caller cancellation, reject, timeout, duplicate notification, expired invitation, and already-busy recipient.
- Test notification permission denied and battery optimization enabled.
- Confirm a force-stopped app may not receive FCM until the user launches it again; do not promise guaranteed delivery in that state.

## Cost and security guardrails

- Do not enable a paid messaging or media service without explicit approval.
- Do not put Firebase Admin service-account JSON, TURN passwords, or signing secrets in the repository.
- FCM push delivery does not carry audio/video. Media still requires the separately configured LiveKit SFU.
