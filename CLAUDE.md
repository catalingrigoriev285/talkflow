# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

Talkflow is a Telegram-style one-to-one chat app: a native Android client (Java, XML layouts, no Kotlin/Compose) on Firebase Auth + Firestore, plus one Cloud Function that sends push notifications. Firebase project: `talkflow-158c6` (`.firebaserc`).

## Commands

Android (from repo root):

```sh
./gradlew assembleDebug                 # build debug APK
./gradlew lint                          # Android lint
./gradlew test                          # JVM unit tests (app/src/test)
./gradlew test --tests com.example.talkflow.ExampleUnitTest           # single test class
./gradlew connectedAndroidTest          # instrumented tests (needs a device/emulator)
```

Firebase (needs the Firebase CLI; functions require the Blaze plan):

```sh
firebase deploy --only firestore:rules
firebase deploy --only functions        # or: cd functions && npm run deploy
cd functions && npm run logs            # function logs
```

Tests are only the generated examples; there is no real test suite and no JS linter configured for `functions/`.

Build setup: AGP 9.x with version catalog (`gradle/libs.versions.toml`), `compileSdk`/`targetSdk` 37, `minSdk` 24, Java 11. Release builds use AGP's `optimization {}` block; R8 keep rules live in `app/src/main/keepRules/`, not `proguard-rules.pro`. `app/google-services.json` is committed.

## Architecture

### Android client (`app/src/main/java/com/example/talkflow/`)

Plain Activities, no ViewModel/DI/Fragments. Each screen talks to Firebase directly via `FirebaseFirestore.getInstance()` and real-time `addSnapshotListener`s.

- `BaseActivity` is the shared base for all screens except the splash `MainActivity`. It holds collection-name constants, the Firestore schema (documented in its class Javadoc), `requireUser()` (redirects to login if signed out), `ensureProfile()` (repairs/creates `users/{uid}`), edge-to-edge inset handling (`setupEdgeToEdge`), error-message mapping (`authErrorMessage`), and initials-avatar helpers reused by notifications.
- Flow: `MainActivity` (splash) → `LoginActivity`/`RegisterActivity` → `ChatListActivity` → `ChatActivity`; `SettingsActivity` → `NotificationSettingsActivity`. Post-auth transitions use `openClearingTask()` to reset the back stack.
- Local preferences are `SharedPreferences` accessed through static helpers on the owning activity (`SettingsActivity.applySavedNightMode`, `NotificationSettingsActivity.isEnabled/showPreview/sound/vibrate`), called from other classes.

### Firestore data model and invariants

```
users/{uid}                    name, email (lowercase), phone, createdAt
chats/{chatId}                 members [uid, uid], names {uid: name}, lastMessage,
                               lastMessageAt, lastSenderId, unread {uid: count}
chats/{chatId}/messages/{id}   senderId, text, createdAt
fcmTokens/{uid}                tokens [fcm token, ...]
```

Client code and `firestore.rules` depend on each other; change them together:
- **Chat id = the two uids sorted and joined with `_`** (`BaseActivity.chatIdFor`/`membersFor`). Rules derive membership by splitting the id and require `members` to be in that sorted order.
- Users find each other by querying `users` on the lowercase `email`; rules require every profile write to include `email == auth email (lowercased)`, which is why `ensureProfile` always re-sends it.
- Messages are immutable, text 1–4096 chars, `createdAt` must be `serverTimestamp()`.
- Sending (`ChatActivity.sendMessage`) is one `WriteBatch`: create the message + merge the chat doc (preview fields, `unread.{otherUid}` incremented). The chat doc is created lazily on first message. The open chat resets the reader's own `unread` counter; "read by other" ticks come from the other member's counter being 0.

### Push notifications

1. `functions/index.js` `notifyNewMessage` (Firestore `onDocumentCreated` on messages, region `europe-west1` to match the `eur3` database) sends a **data-only** FCM multicast to every token in the recipient's `fcmTokens` doc and prunes dead tokens.
2. `TalkflowMessagingService` receives it and builds the notification itself so it can apply the user's local settings (enabled, preview, sound, vibrate). It drops messages whose `recipientId` isn't the current user and skips the chat currently open (`ChatActivity.openChatId`).
3. Notifications are per-chat (`id = chatId.hashCode()`) and stack via `MessagingStyle`. Because Android 8+ locks sound/vibration per channel, a channel id is derived from the sound/vibrate combination and stale `messages*` channels are deleted.
4. Token lifecycle: `registerDevice()` is called from `ChatListActivity`; logout must go through `TalkflowMessagingService.signOut()`, which removes the token from Firestore and deletes it before signing out (with a 3s offline timeout).

Data payload fields between function and app: `chatId`, `recipientId`, `senderId`, `senderName`, `text` — keep both sides in sync.

### UI conventions

Styling mimics Telegram (avatar palette, bubbles, date pills). Colors are in `res/values/colors.xml` with dark-mode overrides in `res/values-night/`; night mode can also be forced from Settings. User-facing strings belong in `res/values/strings.xml`.
