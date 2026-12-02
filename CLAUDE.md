# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

Talkflow is a WhatsApp-style one-to-one chat app (blue accent instead of green): a native Android client (Java, XML layouts, no Kotlin/Compose) on Firebase Auth + Firestore. Firebase project: `talkflow-158c6` (`.firebaserc`).

The project is on the free **Spark** plan: no Cloud Functions and no Cloud Storage. So the app delivers its own notifications (see "Notifications") and stores media as bytes in Firestore. `functions/index.js` still exists but is not deployed; it would only work on Blaze.

## Commands

Android (from repo root):

```sh
./gradlew assembleDebug                 # build debug APK
./gradlew lint                          # Android lint
./gradlew test                          # JVM unit tests (app/src/test)
./gradlew test --tests com.example.talkflow.ExampleUnitTest           # single test class
./gradlew connectedAndroidTest          # instrumented tests (needs a device/emulator)
```

Firebase (needs the Firebase CLI; rules deploy on Spark, functions require the Blaze plan):

```sh
firebase deploy --only firestore:rules
firebase deploy --only functions        # or: cd functions && npm run deploy
cd functions && npm run logs            # function logs
```

Tests are only the generated examples; there is no real test suite and no JS linter configured for `functions/`.

Build setup: AGP 9.x with version catalog (`gradle/libs.versions.toml`), `compileSdk`/`targetSdk` 37, `minSdk` 24, Java 11. Release builds use AGP's `optimization {}` block; R8 keep rules live in `app/src/main/keepRules/`, not `proguard-rules.pro`. `app/google-services.json` is gitignored; download it from the Firebase console (project `talkflow-158c6`) into `app/` before building. For Google sign-in it must include the web OAuth client (Google enabled in Firebase Auth, app SHA-1 added): `app/build.gradle.kts` reads it into `BuildConfig.GOOGLE_WEB_CLIENT_ID`; without it the build still works and the Google buttons are hidden.

## Architecture

### Android client (`app/src/main/java/com/example/talkflow/`)

Plain Activities, no ViewModel/DI/Fragments. Each screen talks to Firebase directly via `FirebaseFirestore.getInstance()` and real-time `addSnapshotListener`s.

Classes are grouped into packages by feature. A member used from another package must be `public`; keep everything else package-private.

| Package | Contents |
| --- | --- |
| (root) | `TalkflowApp`, `MainActivity` (splash), `BaseActivity` |
| `auth` | `LoginActivity`, `RegisterActivity`, `GoogleSignIn` |
| `chat` | `ChatListActivity`, `ChatActivity`, `MessageAdapter`, `MessageActions`, `MessageSender`, `ForwardSheet`, `StickerPanel`, `Drafts`, `ChatFlags`, `ChatStats`, `ImageViewerActivity` |
| `media` | `MediaRepository`, `AvatarLoader`, `VoiceRecorder`, `VoicePlayer`, `VideoNoteRecorder`, `VideoNotePlayer` |
| `call` | `CallActivity`, `CallsActivity`, `CallManager`, `CallSession`, `CallService`, `CallSignaling`, `FirestoreSignaling`, `CallActionReceiver` |
| `gifts` | `GiftCatalog`, `Gifts`, `GiftSheet`, `GiftEffects`, `GiftsActivity` |
| `achievements` | `AchievementCatalog`, `Achievements`, `AchievementsActivity` |
| `nearby` | `NearbyActivity`, `NearbyLink`, `NearbySignaling`, `RadarView`, `ShakeDetector` |
| `stories` | `Stories`, `StoryViewerActivity`, `StoryComposeActivity` |
| `feed` | `Feed`, `FeedActivity` |
| `constellation` | `Constellation`, `ConstellationActivity`, `ConstellationView` |
| `notifications` | `MessageNotifier`, `MessageCheckWorker`, `MessageSyncService`, `TalkflowMessagingService`, `BootReceiver` |
| `profile` | `Profiles`, `Status`, `Presence`, `Phones`, `PhoneInput`, `ContactsActivity`, `ContactInfoActivity` |
| `settings` | `SettingsActivity`, the notification / privacy / chat / data settings screens, `StorageUsageActivity`, `StorageCache`, `StorageBarView` |

Resources are not grouped: everything stays in the single `app/src/main/res` (per-feature resource directories were tried and reverted). Classes in a sub-package import `com.example.talkflow.R`.

- `BaseActivity` is the shared base for all screens except the splash `MainActivity`. It holds collection-name constants, the Firestore schema (documented in its class Javadoc), `requireUser()` (redirects to login if signed out), `ensureProfile()` (repairs/creates `users/{uid}`), edge-to-edge inset handling (`setupEdgeToEdge`), error-message mapping (`authErrorMessage`), and initials-avatar helpers reused by notifications.
- `BaseActivity` also holds the shared new-chat-by-email dialog (`showNewChatDialog`), `openChat`, `inviteFriends`, `otherMember`, and an `onKeyboardInsets` hook (used for the emoji panel height).
- Flow: `MainActivity` (splash) → `LoginActivity`/`RegisterActivity` → `ChatListActivity` → `ChatActivity` → `ContactInfoActivity`; `ChatListActivity` → `StoryViewerActivity` / `StoryComposeActivity` (see "Stories"); `ChatActivity`/`ContactInfoActivity` → `CallActivity` (voice/video calls, see "Calls"); `ChatListActivity` → `ContactsActivity` (FAB and drawer), `CallsActivity` (drawer → Calls), `NearbyActivity` (drawer → Nearby, see "Nearby") and `FeedActivity` (drawer → Activity, see "Activity feed"); `SettingsActivity` (profile editing) → `NotificationSettingsActivity`, `DataStorageActivity` → `StorageUsageActivity`; `ImageViewerActivity` for full-screen photos. Post-auth transitions use `openClearingTask()` to reset the back stack.
- `TalkflowApp` (Application) applies night mode and starts `Presence`, `MessageNotifier`'s watcher, `MessageCheckWorker` and (if enabled) `MessageSyncService`.
- `ChatActivity` renders through `MessageAdapter` (view types DATE/IN/OUT; one bubble layout with optional reply quote, image, voice, file, call-entry and text parts from `message_content.xml`). Long-press menu: reply/edit/forward/copy/save/delete; swipe right to reply.
- Sign-in is email/password or Google: `GoogleSignIn` (Credential Manager `GetSignInWithGoogleOption` → ID token → `signInWithCredential`), on `LoginActivity` only (a first Google sign-in also creates the account). A first Google sign-in has no profile yet; `ensureProfile` in `ChatListActivity` creates it from the Google display name. Logout clears the credential state (`GoogleSignIn.clearState`). R8 keep rule for `androidx.credentials.playservices` is in `keepRules/`.
- Helpers: `Presence` (online/last seen heartbeat), `AvatarLoader` (profile photos, memory + disk cache), `MediaRepository` (compress, cache, load media bytes), `VoiceRecorder`/`VoicePlayer`.
- **Saved Messages** is a chat with yourself: chat id `uid_uid`, members `[uid, uid]` (`BaseActivity.isSavedChat`, `openSavedMessages`). It needs no special rules; `MessageSender` skips the unread counter and typing for it, and the UI shows a bookmark avatar (`AvatarLoader.bindSaved`) with no ticks. Any message can be copied there with long-press → "Save to Saved Messages".
- `CallsActivity` is the call history: one `chats where members contains me` listener plus a `messages where type == "call"` listener per chat (equality only, so no composite index; sorted on the client). It honours `deleted`/`deletedFor`/`clearedAt`, groups runs of same-person/direction/outcome calls per day, and "delete from call log" adds me to `deletedFor`. `CallManager.missedByMe` is shared with `MessageAdapter.bindCall`.
- **Data and Storage** (`DataStorageActivity`, `StorageUsageActivity`, `StorageCache`): the media cache (`cache/media/{mediaId}`) is indexed by kind in the `media_kinds` SharedPreferences (written by `MediaRepository.load`/`putInCache`, which take a `KIND_*` = message type), and cache hits bump the file's last-modified time. `StorageCache.scan/clear` work per category (photos, video messages, voice, files incl. `cache/shared`, profile photos, other temp files); `trim` applies "Keep media" and "Maximum cache size" (default 1 GB, LRU) from `TalkflowApp.onCreate` and after the settings change. Clearing must also call `MediaRepository.clearMemory` / `AvatarLoader.clearMemory`. "Local database" clears Firestore's persistence (`waitForPendingWrites` → `terminate` → `clearPersistence`) and restarts the process. Automatic download (photos / video circles, mobile vs Wi-Fi by `isActiveNetworkMetered`, all on by default) is `DataStorageActivity.autoDownload`; `ChatActivity.onStart` passes it to `MessageAdapter.setAutoDownload`, which then shows a download button instead of loading uncached media until tapped.
- `MessageSender.send` is the single write path for new messages (message + optional media doc + chat preview in one batch).
- `ChatSettingsActivity` holds the chat preferences (wallpaper, text size, Enter sends) as static helpers; the theme (system/light/dark) is stored via `SettingsActivity.nightMode/setNightMode`.
- Local preferences are `SharedPreferences` accessed through static helpers on the owning activity (`SettingsActivity.applySavedNightMode`, `NotificationSettingsActivity.isEnabled/showPreview/sound/vibrate`), called from other classes.

### Firestore data model and invariants

```
users/{uid}                    name, username, bio, status {emoji, text, until}, photoVersion, online, lastSeen, createdAt,
                               achievements {id: millis}   (unlocked achievements, see "Achievements"),
                               privacy {email, phone: everybody|nobody, findByEmail, findByPhone, shareTyping,
                                        shareActivity (absent = true)},
                               email (lowercase) / phone — only while the owner shows them
users/{uid}/gifts/{messageId}  gift (catalog id), fromId, fromName, note (≤ 200), createdAt, hidden
                               (received gifts; the id is the gift message's id, see "Gifts and stickers")
private/{uid}                  phone (owner-only copy), pinned {chatId: millis}, muted {chatId: true},
                               archived {chatId: true}   (my chat list flags, see ChatFlags),
                               coins {balance, day (yyyyMMdd)}   (pays for gifts),
                               achievements {counts {key: n}, unlocked {id: millis}}   (see "Achievements")
usernames/{lowercase}          uid    (unique username claim)
lookups/{e:<email>|p:<digits>} uid    (exact-match search index, "find me by email/phone")
avatars/{uid}                  data (JPEG bytes ≤ 200 KB), updatedAt
chats/{chatId}                 members [uid, uid], names {uid: name}, lastMessage,
                               lastMessageAt, lastSenderId, unread {uid: count},
                               typing {uid: ts}, typingText {uid: text}, delivered {uid: ts}, clearedAt {uid: ts},
                               streak {count, day (yyyyMMdd), by {uid: day}},
                               call {id, callerId, video, startedAt}   (ring marker, only while a call is on),
                               reaction {by, emoji, messageId, text, at}   (latest reaction, for notifications),
                               stories {uid: Timestamp}   (until when that member has a story, see "Stories"),
                               feed {uid: Timestamp}, feedRev {uid: Timestamp}   (activity feed markers, see "Activity feed")
chats/{chatId}/messages/{id}   senderId, createdAt, type (text|image|voice|file|call|video_note|gift|sticker), text,
                               gift (catalog id), mediaId, mediaParts, width, height, durationMs, fileName, fileSize, mimeType,
                               replyTo {id, senderId, text}, deleted, deletedFor [uid],
                               callId, video, callStatus (answered|missed|declined|busy),
                               reactions {uid: emoji}, forwarded, edited,
                               story {ownerId, id, text}   (a reply or reaction to a story)
chats/{chatId}/media/{id}      senderId, data (bytes ≤ 950 000), createdAt, parts (if split; then {id}_1…{id}_n-1 hold the rest)
chats/{chatId}/calls/{id}      callerId, calleeId, video, status (ringing|accepted|declined|busy|
                               cancelled|ended), offer, answer (SDP), ringing, cameraOff {uid: bool},
                               createdAt, answeredAt, endedAt
chats/{chatId}/calls/{id}/candidates/{id}   senderId, sdp, sdpMid, sdpMLineIndex, createdAt
stories/{uid}/items/{id}       type (image|video|text), text (≤ 700), bg (palette index), mediaId, mediaParts,
                               width, height, durationMs, createdAt, expiresAt (client: now + 24 h)
stories/{uid}/media/{id}       same shape as a chat's media
stories/{uid}/views/{id}       {viewerUid: Timestamp}   (one doc per story item)
constellations/{uid}           friends [uid, ...] (≤ 300), updatedAt   (only while the owner shares, see "Friend Constellation")
feed/{uid}/items/{id}          type (photo|status|story|post), createdAt, text (≤ 700), emoji, until (status),
                               bg (text post), mediaId, width, height (photo post), expiresAt (events only);
                               ids: "photo", "status", {storyId} for events, auto id for posts
feed/{uid}/media/{id}          senderId, data (bytes ≤ 300 000), createdAt   (a post's photo, one doc)
fcmTokens/{uid}                tokens [fcm token, ...]   (only used with the Cloud Function)
```

Client code and `firestore.rules` depend on each other; change them together:
- **Chat id = the two uids sorted and joined with `_`** (`BaseActivity.chatIdFor`/`membersFor`). Rules derive membership by splitting the id and require `members` to be in that sorted order.
- **Privacy and search** (`Profiles`): `users` can only be read one doc at a time (`list` is denied), so nobody can dump or query profiles. Email and phone appear in `users/{uid}` only while shown (`Profiles.apply` adds/removes them; email is hidden by default). People are found by exact key only: `usernames/{lowercase}` or `lookups/e:<email>` / `lookups/p:<digits>` (`Profiles.find`). The rules allow an email lookup only for your own auth email; phone numbers aren't verified, so the first account to claim a number owns its lookup. A `username` on the profile must match a claim (`getAfter`, checked only when it changes); `Profiles.setUsername` claims, frees and updates in one batch. `Profiles.migrate` (from `ensureProfile`) moves pre-privacy accounts over once per device. Profile writes no longer carry the email.
- Messages: text 0–4096 chars (must be non-empty for `type == text`; media types need `mediaId`, `call` entries need `callId`, a `gift` needs its catalog id in `gift`, a `sticker` is 1–32 chars of text), `createdAt` must be `serverTimestamp()`. The only allowed updates are "delete for everyone" (sender sets `deleted: true` and blanks the content, reactions included), "edit" (the sender changes `text` of their own, not deleted, `type == text` message and sets `edited: true`), "delete for me" (a member adds their own uid to `deletedFor`) and "react" (a member sets or removes only their own `reactions.{uid}`, one emoji each). A new message may carry `forwarded: true`.
- Media bytes live in `chats/{id}/media/{mediaId}` (Firestore docs are capped at 1 MiB; each doc holds ≤900 KB, images are re-encoded to ≤1280px JPEG, voice is AAC 24 kbps capped at 3 min). `MediaRepository.writeSplit` (used by `MessageSender` and `Stories.post`) splits bigger media (video circles, ≤3 MB) into `{id}`, `{id}_1`… with `parts`/`mediaParts`, and `MediaRepository.load` reassembles it (it takes a chat id or any `media` collection). Every profile write must include the email, including presence heartbeats and avatar `photoVersion` bumps.
- Sending (`ChatActivity.sendMessage`) is one `WriteBatch`: create the message + merge the chat doc (preview fields, `unread.{otherUid}` incremented). The chat doc is created lazily on first message. The open chat resets the reader's own `unread` counter; "read by other" ticks come from the other member's counter being 0.

### Notifications (no server push on Spark)

1. `MessageNotifier` keeps one app-wide `chats where members contains me` listener for as long as the process lives. For each chat it writes `delivered.{me}` (grey double ticks) and, if `unread[me] > 0` and `lastMessageAt` is newer than the per-chat "last notified" time in SharedPreferences, calls `TalkflowMessagingService.showMessageNotification` with the chat's `lastMessage`. It skips the open chat (`ChatActivity.openChatId`) and stays quiet while the chat list is visible.
2. `MessageCheckWorker` (WorkManager, every 15 min, network required) runs the same logic with a one-shot query when the process is not alive.
3. "Instant notifications" (Notification settings, off by default) runs `MessageSyncService`, a `remoteMessaging` foreground service with a permanent low-priority notification that just keeps the process (and the listener) alive. `BootReceiver` restarts it after boot/update; otherwise it can only start while the app is in the foreground.
4. `TalkflowMessagingService` still handles FCM pushes, so deploying `functions/index.js` on Blaze would add real push. Logout must go through `TalkflowMessagingService.signOut(context, ...)`: it marks the user offline, stops the service, clears notifications and removes the FCM token.
5. Notifications are per-chat (`id = chatId.hashCode()`) and stack via `MessagingStyle`. Because Android 8+ locks sound/vibration per channel, a channel id is derived from the sound/vibrate combination and stale `messages*` channels are deleted.

### Calls (WebRTC, signaling over Firestore)

Voice and video calls are peer-to-peer WebRTC (`io.getstream:stream-webrtc-android`, the plain `org.webrtc` Java API). Firestore only carries the setup, so it works on Spark:

- `CallManager` (process-wide static, like `VoicePlayer`) owns the single current call and its state machine (OUTGOING/INCOMING/CONNECTING/ACTIVE/RECONNECTING/ENDED). It never touches the transport itself: every call has a `CallSignaling` (`FirestoreSignaling` for normal calls, `NearbySignaling` for calls from the Nearby radar) that sends the setup messages and feeds what it receives back through `CallManager.applyOffer/applyAnswer/end`; `CallSession` wraps the `PeerConnection`, mic/camera tracks and audio routing (earpiece/speaker/headset, proximity wake lock); `CallActivity` only renders and can be closed and reopened.
- The caller writes `calls/{id}` (status `ringing` + SDP offer) and the chat's `call` ring marker in one batch, then trickles ICE candidates into `candidates`. The callee's `MessageNotifier` listener (`process(..., live = true)`) passes every chat to `CallManager.onChatSnapshot`, which rings for a marker less than 60 s old (looping ringtone + vibration in code; the `calls` channel is silent) and shows a full-screen `CallStyle` notification. Accepting writes the SDP answer and status `accepted`.
- Either side ends a call by setting `status`; the caller gives up after 45 s. The caller always removes the marker and writes the single `type: "call"` log message via `MessageSender` (`countUnread` only for missed/busy, so missed calls notify through the normal message path and answered ones don't).
- `CallService` is a `microphone|camera` foreground service with the ongoing `CallStyle` notification; it must be started from `CallActivity` while visible (Android 14 while-in-use rule). `CallActionReceiver` handles Decline / Hang up from notifications.
- **Spark limitation:** a call only rings while the callee's process is alive (app open or recently used, or "Instant notifications" on). Otherwise they get the missed-call entry/notification later via `MessageCheckWorker`.
- NAT traversal: Google STUN by default. An optional TURN relay is read at build time from `local.properties` (`turn.urls` comma-separated, `turn.username`, `turn.password`) into `BuildConfig.TURN_*`; without it some calls (e.g. both phones on strict mobile NATs) can't connect.

### Nearby (radar, offline calls)

`NearbyActivity` (drawer → Nearby) is a radar (`RadarView`, decorative: Nearby Connections reports no distance) that finds other Talkflow phones with Google **Nearby Connections** (`play-services-nearby`, Bluetooth/BLE/Wi-Fi, no internet). Tapping a person opens the normal chat or starts a voice/video call.

- `NearbyLink` (process-wide static) advertises `uid|name` and discovers (`Strategy.P2P_CLUSTER`) only between `NearbyActivity.onStart` and `onStop`. Found people are shown, not connected to. The uid and name are self-declared by the other phone (unverified); a missing profile name is advertised as the app name, never the email.
- A Nearby connection is opened only for a call and is "held" (`hold`/`release`) while the call lives, also after the screen closed. Incoming connections are accepted only while the radar is open and dropped after 10 s without an invite.
- **Shake to connect**: while the radar is open, `ShakeDetector` (accelerometer, two jolts over 2.3 g) calls `NearbyActivity.onMyShake`. Nearby has no message without a link, so `NearbyLink.shake` connects to every phone on the radar for a few seconds and sends `{t: "shake"}`; a phone that shook within 6 s answers `{t: "shake_ok"}` (`confirmShake`) and both open the chat through `BaseActivity.openChatWith`, which also gives a new chat its `members` and `names` (the radar's Message button uses it too). These two types are handled in `NearbyLink` before the call routing and ignored unless the radar is open; shake links are never `hold`-ed, so a call's link is not touched.
- `NearbySignaling` sends the call's messages as JSON bytes `{t, id, …}` (invite, ringing, offer, answer, candidate, status, camera). `CallManager.startOutgoingNearby` / `onNearbyInvite` / `onNearbyMessage` / `onNearbyLinkLost` are the entry points; the chat id is still `chatIdFor(me, peer)` and the call id a UUID, so `CallActivity`, `CallService` and the notifications are unchanged. If both press call at once, the lower uid's call goes ahead.
- **The media is still WebRTC**, and Nearby gives the app no IP network. With no internet the two phones must share one: the same Wi-Fi, or one phone's hotspot with the other joined. Otherwise the call ends after 20 s (`NEARBY_CONNECT_TIMEOUT_MS`) or on ICE failure with "No shared network", and the Nearby screen explains what to do (`consumeNearbyNetworkHint`).
- A hotspot interface isn't an Android `Network`, and WebRTC's network monitor ignores such interfaces. So when `CallSession.hostsLocalNetwork` sees a private IPv4 address on an unlisted interface, a nearby call uses a second `PeerConnectionFactory` with `disableNetworkMonitor = true`. Other phones keep the normal factory (its sockets are bound to the Wi-Fi network, which matters when mobile data is the default route).
- The radar works with Bluetooth only, Wi-Fi only (same network) or both: Nearby picks the radios itself, `NearbyLink` reports an error only when both advertising and discovery failed, and `NearbyActivity` restarts the search when a radio is switched on or off (`radioReceiver`). `ACCESS_WIFI_STATE` / `CHANGE_WIFI_STATE` must stay in the manifest without `maxSdkVersion`: Play services refuses to start without them on every Android version, whatever Google's sample says.
- Permissions are requested in `NearbyActivity.permissions()` per Android version (Bluetooth scan/advertise/connect on 31+, `NEARBY_WIFI_DEVICES` on 33+, location up to 32, `ACCESS_LOCAL_NETWORK` on 37+ because `targetSdk 37` otherwise blocks UDP to LAN addresses).
- The caller still writes the call log through `MessageSender` (never counted as unread); offline, Firestore queues it until internet returns.

### Forward, edit, drafts

- **Forward** (`ChatActivity.forward` → `ForwardSheet`, a bottom sheet of my chats with Saved Messages first) and "Save to Saved Messages" share `ChatActivity.copyTo`: it rebuilds the message fields and sends them through `MessageSender`, uploading media again because a chat's media is readable only by its members. Forwarded copies carry `forwarded: true` and show a "Forwarded" label.
- **Edit** (own text messages only, no time limit) reuses the composer's reply bar: `startEdit` / `cancelEdit` / `saveEdit`, with `sendText` branching on `editing`. The batch updates `text` + `edited: true` and, for the latest message, the chat's `lastMessage`; `lastMessageAt` and `unread` stay as they are, so nobody is notified again. `MessageAdapter` shows "edited 12:42" and passes the same label to `withMetaSpace`. Reply quotes keep their copied text.
- **Drafts** (`Drafts`, SharedPreferences `talkflow_drafts`, device only): saved in `ChatActivity.onPause` (not `onStop`, the chat list is drawn before that), restored in `onCreate`, shown as "Draft: …" in the chat list, cleared on sign-out. While editing, the previous composer text is parked as the draft and comes back afterwards.

### Pin, mute, archive

`ChatFlags` (process-wide static) keeps my pinned, muted and archived chats. They are stored in the owner-only `private/{uid}` document, not on the chat, so the other member can't see them and they sync between my devices. One listener follows the document (started from `MessageNotifier`'s auth listener, cleared on sign-out) and mirrors it into SharedPreferences `talkflow_chat_flags` for `MessageCheckWorker`. `ChatListActivity` sorts pinned chats first, hides archived ones behind an "Archived" row (the same activity in `showArchived` mode; search covers both) and offers the three actions on long-press. Mute is checked in `TalkflowMessagingService.showMessageNotification` / `showReactionNotification`; delivered receipts and incoming calls are not affected.

### Reactions

Long-press opens `MessageActions` (a dimmed dialog: quick-reaction bar above the bubble, "+" for the full emoji picker, and the Reply/Copy/Save/Delete card below; both flip or stack to stay on screen). Double-tapping a bubble toggles 👍. `ChatActivity.react` toggles my one reaction and, on someone else's message, writes `chats/{id}.reaction`, which `MessageNotifier` turns into "X: Reacted 👍 to: …" (fresh within 30 min, once per reaction; not unread). `MessageAdapter.bindReactions` shows chips at the end of the bubble, with end padding so the overlaid time sits on the same line.

### Stories

24-hour stories (`stories/` package): a photo with a caption, a video recorded in the app (≤30 s, `VideoNoteRecorder`, so ≤3 MB; no gallery videos, there is no transcoder) or a text on a colour from `Stories.PALETTE`. They are visible to **everyone I have a chat document with** (rules: `canSeeStories` → `exists(chats/pairId)`), so anyone who starts a chat with me can see them; each read also bills that `exists()`.

- `Stories` (static) is the data layer: `post` (media + item in one batch), `delete`, `deleteExpired`, `syncMarkers`, `markViewed`, `viewers`. Story media is cached like chat media as `KIND_PHOTO` / `KIND_VIDEO_NOTE`, so Data and Storage counts and trims it.
- **Rings cost no reads**: each chat carries `stories.{uid}` = `expiresAt` of that member's newest story, and `ChatListActivity` (which already listens to my chats) builds the row from it (`STORIES` header in `ChatAdapter`, hidden while searching / in the archive; archived chats are left out).
- **No server, so the owner's phone keeps order** from `ChatListActivity.listenToMyStories`: it deletes my expired items (with media and views) and `syncStoryMarkers` rewrites the markers that differ from my newest `expiresAt`. That one step covers posting, deleting, expiry and chats created later. It only runs once both snapshots came from the server (a stale cache would remove and re-add markers). Expired items stay readable until then; clients hide them.
- "Seen" is device-only: SharedPreferences `talkflow_stories` holds, per owner, the `expiresAt` up to which I have seen (`Stories.seenUntil`); a ring is blue while the marker is later. The first view of an item also writes `views/{id}.{me}`. Cleared on sign-out.
- `StoryViewerActivity` (always dark; `VideoView` for videos): tap right/left, hold to pause, swipe down to close; goes on to the next person in the row. Replies and quick reactions (`MessageActions.QUICK`) are normal text messages sent with `MessageSender` that carry `story {ownerId, id, text}`; `MessageAdapter.bindReply` shows it in the reply quote and tapping it reopens the story (`ChatActivity.onStoryQuoteClick`). They don't call `ChatStats.noteSent` (the viewer has no chat snapshot). My own story shows the viewers (names from the cached chats query) and delete.
- `StoryComposeActivity` (`showNewSheet`: Gallery / Camera / Video / Text) doesn't survive a process restart; it just closes.
- There are no notifications for new stories.

### Friend Constellation

`ConstellationActivity` (drawer → Constellation; always dark) draws me in the middle, a star per person I have a chat with and a line between two of them who also chat with each other.

- **Where the lines come from**: a chat is readable only by its two members, so a user who turns on `privacy.shareConnections` ("Share my connections", **off by default**; Privacy settings or the button on the screen, cached like `shareTyping`) publishes the uids they chat with in `constellations/{uid}`. It is readable by the people they have a chat with (`canSeeStories`, so each read also bills that `exists()`). A line is drawn when either friend lists the other. The list holds all their chat partners, so a modified client can read uids it doesn't know; the app only uses the ones that are also my friends. Nothing checks the list against the real chats.
- **The owner's phone keeps the list**: `ChatListActivity.publishConnections` → `Constellation.publish`, only from a server snapshot and only when the list differs from the one this phone last wrote (SharedPreferences `talkflow_constellation`). Turning sharing off deletes the document (`unpublish`).
- **Reading** (`Constellation.fetch`): one `get()` per friend for the 60 most recent chats, from the server at most every 6 hours per device and from the cache in between (a cache miss falls back to the server).
- `Constellation.build` makes the graph and a force-directed layout seeded from the uids (the same friends give the same sky). `ConstellationView` is one custom `View` (no child views): pan, pinch-zoom, double-tap to reset, tap a star for a sheet with their shared connections and the chat. Star size = number of lines, brightness = how recently we wrote.

### Gifts and stickers

Telegram-style gifts (`gifts/` package), paid with free coins because Spark has no payments and no server.

- `GiftCatalog` is the fixed catalog in the app (id, emoji, price, category, name string, two gradient colours). A message only carries the id; `find` shows an unknown id as a plain 🎁. Art is the emoji on a `GradientDrawable`, and `GiftEffects.play` (dimmed dialog, pop-in, a `Canvas` burst of emoji) is the only animation: no Lottie, no asset files. Only emoji that Android 7 can draw are used, here and in `StickerPanel`.
- **A gift is one batch** (`Gifts.send` → `MessageSender.send(..., Extra)`): the `type: "gift"` message (`gift` = id, `text` = optional note), the chat preview, `users/{receiver}/gifts/{messageId}` for the profile, and the price taken from my coins. The rules tie the profile entry to the message with `getAfter` (same id, my `senderId`, same `gift`, and the message must be new), so nobody can put a gift on a profile without sending it in their chat with that person.
- **Coins** are `private/{uid}.coins {balance, day}`: 100 to start, +50 on each day the picker is opened, capped at 500. `Gifts.balance` already counts today's coins; `grantDaily` writes them as an absolute number (two phones give them once) and only from a server snapshot. Spending is `increment(-price)`. Nothing checks this on the server: `private/{uid}` is unvalidated, so a modified client can give itself coins.
- `GiftSheet` (attach menu → Gift, and the Gift button on contact info; not in Saved Messages) shows the balance (a listener on `private/{me}` while open), the catalog by category in a 3-column grid, then a confirm step with the note.
- In the chat a gift is a bubble-less gradient card and a sticker a 72sp emoji; both use the video circle's path in `MessageAdapter` (`bare`: no bubble, time in the dark pill). Tapping a gift plays the effect; one that arrives while the chat is open plays by itself (`ChatActivity.announceGifts`, only after the first server snapshot). A gift can't be forwarded, saved or deleted for everyone.
- **Collection**: `GiftsActivity` (Settings → My gifts, or the Gifts card on contact info) lists `users/{uid}/gifts` with one `get()` per visit (a read per gift), sorted on the client. Others may only query `hidden == false` (the rules refuse anything else); the owner can hide, show or remove each gift. A visible gift shows the sender's name and note to any signed-in user who knows the uid.
- **Stickers** (`StickerPanel`): the composer's emoji panel (`emoji_container`) has Emoji / Stickers tabs; a tap on a sticker sends `{type: "sticker", text: emoji}` through `ChatActivity.commit`, so replies, unread and the streak work as for text. Old app versions show a sticker as plain text and a gift as its note.

### Activity feed

`FeedActivity` (drawer → Activity) shows what **everyone I have a chat document with** did lately, the same audience and rule as stories (`canSeeStories`). `Feed` (static, `feed` package) is the data layer; all items live in `feed/{uid}/items`.

- **Automatic events** are written in the batch of the change they tell about: `AvatarLoader.upload` (`photo`), `Status.save` (`status`), `Stories.post` (`story`, under the story's id). There is one document per kind, so a newer one replaces the older, and each has an `expiresAt` (7 days; a story event ends with its story). Removing the photo, clearing the status or deleting the story deletes the event (`Feed.removeEvent`). A new event write is rejected by old rules, and then the whole batch fails: deploy the rules before the client.
- **Posts** (`type: post`, made from the feed's FAB) are permanent: a photo with a caption or a text on a `Stories.PALETTE` colour. They reuse `StoryComposeActivity` in post mode (`showNewSheet(activity, true, …)`: no video, photos re-encoded to 1080 px / 200 KB, `Feed.post`). Nothing caps how many a person makes; about 5 000 photos fill the 1 GiB Spark quota.
- **"Share my activity"** (`privacy.shareActivity`, Privacy settings, on by default, cached like `shareTyping` in `talkflow_privacy`) gates only the automatic events: `Feed.add*Event` / `removeEvent` check `PrivacySettingsActivity.shareActivity(context)`. Switching it off also deletes the events already shared (`Feed.deleteEvents`). Posts are always shared.
- **Markers, as for stories**: each chat carries `feed.{uid}` = `createdAt` of that member's newest item and `feedRev.{uid}` = when they last deleted one (`Feed.touch`, because deleting an older item doesn't move the first). `ChatListActivity.listenToMyFeed` (newest item, `limit 1`) + `syncFeedMarkers` keep `feed.{me}` in step; they wait for server data on both sides **and** for no pending writes, since `createdAt` is a server timestamp. The same listener runs `Feed.deleteExpired` (twice a day at most; it skips my newest item so an expiry doesn't move every marker).
- **Reading costs reads only when something changed**: `Feed.fetch` stores `marker:rev:count` per friend in SharedPreferences `talkflow_feed` and asks the server (`orderBy createdAt desc limit 20`) only when the pair differs or the cache holds fewer documents than were fetched (cleared local database → `Feed.clearFetched`); otherwise `Source.CACHE`. `FeedActivity` asks again only when a friend's pair changes, not on every chat snapshot. Readers hide events past `expiresAt` and statuses past `until`.
- The "new activity" dot (drawer item's action view and `ic_menu_dot` on the toolbar) is on while a non-archived chat's `feed.{other}` is later than `Feed.seenAt`; opening the feed sets it. Archived chats are left out of the feed. The prefs are cleared on sign-out.
- A profile photo event shows the current avatar (old photos aren't kept); `Feed.notePhoto` + `AvatarLoader.invalidate` make it load again. There are no notifications for activity and no paging (20 newest items per person).

### Achievements

Collectible badges for social actions (`achievements/` package), paid with coins. No server, so the phone counts and unlocks; like the coins, nothing verifies it and a modified client can unlock anything.

- `AchievementCatalog` is the fixed list in the app (32): each entry watches a counter key and unlocks at a goal. Counted ones come in three tiers with their own ids (`messages_1`…`_3`, shown as "Chatterbox I / II / III" on bronze / silver / gold gradients); one-time ones use the key as id. Rewards are 10 / 25 / 100 coins by tier, 10 for one-time ones. An unknown id is ignored. Locked badges are grey.
- **Progress** is `private/{uid}.achievements {counts {key: n}, unlocked {id: millis}}`; `users/{uid}.achievements {id: millis}` is the public copy (in `profileKeys()`, the rules only bound its size), so contact info shows it from the profile document it already reads.
- **Counting** goes through `Achievements`: `add(batch, uid, keys…)` inside the batch of the thing counted (`MessageSender.send` for messages / voice / video circles / story replies, never call logs or Saved Messages; `Stories.post`; `ChatActivity.react`; `AvatarLoader.upload`; `Profiles.setUsername`; `Status.save`), `increments(keys…)` merged into the gift's own `private/{uid}` write, `note(keys…)` where there is no batch (a call connecting in `CallManager`, a shake match), and `noteMax(key, value)` for levels: people and the best current streak from `MessageNotifier.process` (live), my streak bump in `ChatStats.noteSent`, received gifts (`GiftsActivity`, and one `count()` when my achievements screen opens), and an existing photo / username / status from `SettingsActivity.showProfile`. A counter stops being written once it has passed its gold goal; until then a sent message costs one more document write in its batch.
- **Unlocking**: one listener on `private/{uid}` (`Achievements.watch`, beside `ChatFlags.watch` in `MessageNotifier`'s auth listener). On a snapshot from the server, everything that reached its goal is unlocked in one transaction that re-reads `unlocked`, writes both copies and `increment`s the coins, so two phones pay once. It needs a connection; offline, the unlock happens with the next server snapshot. Rewards may take the balance over the daily cap of 500 (`Gifts.balance` keeps the larger number).
- **Celebration**: the phone whose transaction did the unlock queues it and plays `GiftEffects.play` (the generic overload) on the resumed activity, tracked by `registerActivityLifecycleCallbacks` in `TalkflowApp`; never over `CallActivity` or `StoryViewerActivity`, where it waits for the next screen. The queue is in memory only.
- `AchievementsActivity` (Settings → Achievements, or the Achievements card on contact info) shows the whole catalog by category, reusing `item_gift.xml` / `item_gift_header.xml`: mine live with progress, someone else's from one `get()` of their profile.
- Messages, stories, calls and reactions from before the feature are not counted; removing a reaction and adding it again counts twice.

### Video circles

Telegram-style round video messages (`type: "video_note"`, ≤30 s). With an empty composer a short tap on the record button switches mic ↔ camera (saved per device), holding records; slide left cancels, slide up locks (then the send button sends). `VideoNoteRecorder` uses CameraX (front camera, SD at ~300 kbps, persistent recording so the camera can flip mid-recording); the overlay in `activity_chat.xml` shows a round `PreviewView` with a progress ring. In the chat, `MessageAdapter` shows a round thumbnail (`MediaRepository.loadVideoFrame`) and `VideoNotePlayer` plays one circle at a time into the row's `TextureView`, centre-cropped. Like Telegram, the current circle (playing or paused) animates up to nearly the column width (`MessageAdapter.sizeVideoNote`) and shrinks back when it ends or the chat closes; play/pause therefore uses the `PAYLOAD_VIDEO_NOTE` partial rebind so the row (and its animation) is kept.

### Status, live typing preview, streaks and stats

- **Status** (`Status`): `users/{uid}.status {emoji, text ≤ 60, until}`, set from Settings (`SettingsActivity.editStatus`), validated in the rules (`status` is in `profileKeys()`). Nothing deletes an expired status: `Status.from` returns null for it, so readers just stop showing it. Shown as an emoji after the name in the chat header (`ChatActivity.updateHeaderStatus`) and in full on contact info.
- **Live typing preview**: off by default, `privacy.shareTyping` (Privacy settings; cached in SharedPreferences `talkflow_privacy` by `PrivacySettingsActivity.cacheShareTyping`, which `ChatListActivity` also calls so a new phone learns it). When on, `ChatActivity.writeTyping` writes the last 200 characters to `chats/{id}.typingText.{me}` together with `typing.{me}`, at most every 1.5 s with a trailing write (`typingFlush`), and not while editing. The reader shows `typing_preview` above the composer while the typing mark is fresh. `clearTyping` and `MessageSender` delete it. It costs about 40 chat writes per minute of typing (Spark: 20 000 writes a day).
- **Streak** (`ChatStats`): days in a row on which both people sent something. `ChatActivity.commit` calls `ChatStats.noteSent` after each send; it writes `streak.by.{me}` once a day and, when the other person already wrote today, bumps `count` and `day`. Days are `yyyyMMdd` in the phone's own time zone. `currentStreak` is 0 once `day` is older than yesterday.
- **Stats** (contact info, `ContactInfoActivity.loadStats`): aggregate `count()` queries with a single equality filter (no composite index; a read per 1000 messages), the first message's date, and the most used emoji from the cached last 300 messages (`get(Source.CACHE)`, no reads; `ChatStats.topEmoji`). Counts include messages hidden by "clear chat" or "delete for me".

### Presence and typing

`Presence` writes `users/{uid}.online = true` + `lastSeen` every 60 s while the app is in the foreground and `online = false` when it leaves; readers treat "online" as `online && lastSeen < 90 s ago`. Typing is `chats/{id}.typing.{uid} = serverTimestamp()`, written at most every 3 s and shown for 6 s.

### UI conventions

Styling mimics current WhatsApp with a blue accent (`tf_primary`): light app bars, beige chat wallpaper, light-blue outgoing bubbles with tails on the first message of a run, the time inline at the bubble's bottom-right (`MessageAdapter.withMetaSpace` reserves room for it), and a rounded composer with a round send/mic button. Colors are in `res/values/colors.xml` with dark-mode overrides in `res/values-night/`; night mode can also be forced from Settings. User-facing strings belong in `res/values/strings.xml` **and** `res/values-ro/strings.xml` (Romanian); lint's MissingTranslation check fails the build-quality gate if one is missing.

### Languages

English (default, `values/`) and Romanian (`values-ro/`). The choice is made in Settings → Language and applied with AppCompat per-app locales: `SettingsActivity.applySavedLanguage` runs in `TalkflowApp.onCreate` (Android 13+ trusts the system-stored app locale and sets `en` on first run, so a Romanian phone still starts in English; older versions apply the saved pref). `res/xml/locales_config.xml` exposes both in Android's per-app language settings. Text built outside activities (notifications) must use `SettingsActivity.localized(context)`, and dates use `BaseActivity.appLocale(context)` rather than `Locale.getDefault()`.
