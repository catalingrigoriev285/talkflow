# Talkflow

Talkflow is a one-to-one chat app for Android in the style of WhatsApp, with a blue accent. It runs entirely on Firebase's free **Spark** plan: there is no app server, no Cloud Functions and no Cloud Storage. The Android client does the work that a backend would usually do, such as delivering notifications, storing media and setting up calls.

## Features

- **Messaging**: text, photos, voice messages, files and round video messages ("video circles", up to 30 s). Replies (also by swiping right), forward, edit, copy, delete for me or for everyone, and emoji reactions (long-press, or double-tap for 👍). Unsent text is kept as a draft.
- **Delivery state**: sent, delivered and read ticks, typing indicator, online and last-seen status.
- **Status and stats**: set a mood (an emoji and a few words, with an optional expiry) that others see next to your name. Contact info shows your streak (days in a row you both wrote), message counts and most used emoji.
- **Live typing preview**: optionally let the other person see your message while you write it (off by default).
- **Chat list**: pin, mute and archive chats (long-press a chat). These are private to you and follow your account to another phone.
- **Saved Messages**: a private chat with yourself. Any message can be saved there.
- **Voice and video calls**: peer-to-peer WebRTC, with a call history screen.
- **Nearby**: a radar that finds other Talkflow phones over Bluetooth and Wi-Fi and calls them without internet, as long as both phones share a network (the same Wi-Fi, or one phone's hotspot). Shake both phones at the same time to open a chat with each other.
- **Accounts**: email and password or Google sign-in, with a profile (name, unique username, bio, photo).
- **Privacy**: profiles can't be listed or searched. People find each other only by exact username, email or phone number, and each user chooses whether their email and phone are shown or searchable.
- **Notifications**: per-chat, stacked notifications with configurable sound, vibration and previews, plus an optional "Instant notifications" mode.
- **Data and storage**: per-category cache usage, cache limits, automatic-download rules for mobile data and Wi-Fi.
- **Appearance and language**: light, dark or system theme, chat wallpaper and text size. English and Romanian.

## Tech stack

| Area | Technology |
| --- | --- |
| Language and UI | Java 11, XML layouts, AndroidX AppCompat, Material Components, ConstraintLayout. No Kotlin or Compose. |
| Android | `minSdk` 24, `compileSdk`/`targetSdk` 37, Android Gradle Plugin 9.x with a version catalog (`gradle/libs.versions.toml`), R8 for release builds |
| Backend | Firebase Authentication, Cloud Firestore (with security rules in `firestore.rules`) |
| Sign-in | Credential Manager with Sign in with Google (`androidx.credentials`, `googleid`) |
| Calls | WebRTC (`io.getstream:stream-webrtc-android`), with signaling over Firestore |
| Offline discovery | Google Nearby Connections (`play-services-nearby`) |
| Camera and media | CameraX for video circles, `MediaRecorder` (AAC) for voice, ExifInterface for photo orientation |
| Background work | WorkManager, foreground services, `lifecycle-process` |
| Other | AndroidX Emoji Picker, libphonenumber (`libphonenumber-android`) |
| Optional server push | Firebase Cloud Messaging and a Cloud Function in `functions/` (Node.js 22). Not deployed, because it needs the paid Blaze plan. |

## How it works

### App structure

The client is plain Activities: no Fragments, ViewModels or dependency injection. Each screen reads and writes Firestore directly and uses real-time snapshot listeners, so changes from the other phone appear immediately. `BaseActivity` holds what screens share: the signed-in user check, profile repair, edge-to-edge insets, chat id helpers and the new-chat dialog.

Main flow: splash (`MainActivity`) → `LoginActivity` / `RegisterActivity` → `ChatListActivity` → `ChatActivity` → `ContactInfoActivity`. From there, `CallActivity` handles calls, `CallsActivity` the call history, `NearbyActivity` the radar, and `SettingsActivity` leads to the notification, privacy, chat and storage settings.

### Data in Firestore

| Collection | Contents |
| --- | --- |
| `users/{uid}` | Public profile: name, username, bio, photo version, online and last-seen, privacy settings |
| `usernames/{name}`, `lookups/{key}` | Exact-match search indexes for usernames, emails and phone numbers |
| `avatars/{uid}` | Profile photo as JPEG bytes |
| `chats/{chatId}` | The two members, last-message preview, unread counters, typing and delivered markers, active call marker |
| `chats/{chatId}/messages` | The messages themselves |
| `chats/{chatId}/media` | Media bytes for messages |
| `chats/{chatId}/calls` | Call setup (WebRTC offer, answer and ICE candidates) |

A chat's id is the two user ids, sorted and joined with `_`. The security rules use this to check membership without an extra read, so they and the client code must change together.

Sending a message is one atomic batch that writes the message, its media and the chat preview, and increments the other person's unread counter. Read ticks come from that counter: when the other person opens the chat, their counter goes back to 0.

### Media without Cloud Storage

Spark projects don't get Cloud Storage, so media is stored as bytes in Firestore documents. A document is capped at 1 MiB, so the app compresses before sending: photos are re-encoded to JPEG at up to 1280 px, voice is AAC at 24 kbps (3 minutes maximum), and video circles are recorded at about 300 kbps. Anything over 900 KB is split across several documents and reassembled on the receiving phone. Downloaded media is cached on the device, and the cache size is limited in Settings.

### Notifications without a server

Without Cloud Functions, nothing on the server can send a push notification. The app delivers its own instead:

1. While the app process is alive, one listener watches all of the user's chats. It marks new messages as delivered and shows a notification when a chat has unread messages it hasn't notified about yet.
2. When the process isn't running, a WorkManager job checks for new messages every 15 minutes.
3. "Instant notifications" (off by default) keeps a small foreground service running, so the listener stays alive and messages arrive immediately.

If the project moves to the Blaze plan, deploying `functions/` adds real push notifications. The app already handles them.

### Calls

Calls are peer-to-peer WebRTC. Firestore carries only the setup: the caller writes the call with its offer and puts a ring marker on the chat, the other phone's chat listener sees the marker and rings, and the answer and network candidates are exchanged through the same call document. Audio and video then go directly between the phones. Google's public STUN servers are used by default, and a TURN relay can be added for networks where a direct connection fails (see below).

On Spark, a call only rings while the callee's app process is alive (recently used, or with Instant notifications on). Otherwise the callee sees a missed call later.

Nearby calls use the same call screens, but send the setup messages over a Nearby Connections link instead of Firestore, so they work with no internet.

## Getting started

### Requirements

- Android Studio with a JDK that supports AGP 9.x
- Access to the Firebase project `talkflow-158c6`, or your own Firebase project with Authentication (Email/Password, and optionally Google) and Firestore enabled
- The [Firebase CLI](https://firebase.google.com/docs/cli), to deploy the security rules

### Setup

1. Download `google-services.json` from the Firebase console and put it in `app/`. It is not checked in.
2. For Google sign-in, enable Google in Firebase Authentication, add your signing key's SHA-1 to the Android app in the Firebase console, then download `google-services.json` again so it includes the web OAuth client. Without it, the app still builds and simply hides the Google buttons.
3. Optional: add a TURN relay for calls to `local.properties`:

   ```properties
   turn.urls=turn:example.com:3478,turns:example.com:443?transport=tcp
   turn.username=...
   turn.password=...
   ```

4. Deploy the Firestore security rules:

   ```sh
   firebase deploy --only firestore:rules
   ```

### Build and test

```sh
./gradlew assembleDebug          # build the debug APK
./gradlew lint                   # Android lint
./gradlew test                   # JVM unit tests
./gradlew connectedAndroidTest   # instrumented tests on a device or emulator
```

The test folders contain only the generated examples so far.

## Project layout

```
app/src/main/java/com/example/talkflow/   Android code: the app class, splash and BaseActivity, plus one package per feature
    auth/  chat/  media/  call/  nearby/  notifications/  profile/  settings/
app/src/main/res/                         Layouts, drawables, strings (values/ and values-ro/), night colors
app/src/main/keepRules/                   R8 keep rules for release builds
firestore.rules                           Firestore security rules
functions/                                Optional Cloud Function for push (Blaze plan only)
gradle/libs.versions.toml                 Dependency versions
CLAUDE.md                                 Detailed architecture notes and invariants
```

## Contributing notes

- User-facing text goes in both `res/values/strings.xml` and `res/values-ro/strings.xml`. Lint fails on a missing translation.
- Changes to the Firestore data model need matching changes in `firestore.rules`.
- `CLAUDE.md` documents each subsystem (notifications, calls, Nearby, reactions, video circles, storage) in more detail.
