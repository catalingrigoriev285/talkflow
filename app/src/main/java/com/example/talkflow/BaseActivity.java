package com.example.talkflow;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.example.talkflow.auth.LoginActivity;
import com.example.talkflow.chat.ChatActivity;
import com.example.talkflow.profile.Profiles;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.firebase.FirebaseNetworkException;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException;
import com.google.firebase.auth.FirebaseAuthInvalidUserException;
import com.google.firebase.auth.FirebaseAuthUserCollisionException;
import com.google.firebase.auth.FirebaseAuthWeakPasswordException;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;

import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Shared base for every Talkflow screen: edge-to-edge window insets,
 * colored initials avatars and Firebase helpers.
 *
 * Firestore layout:
 * <pre>
 * users/{uid}                    name, username, bio, status {emoji, text, until}, photoVersion, online, lastSeen,
 *                                createdAt, privacy {...}, achievements {id: millis}; email / phone only while shown
 * users/{uid}/gifts/{messageId}  gift, fromId, fromName, note, createdAt, hidden (received gifts)
 * private/{uid}                  phone, pinned {chatId: millis}, muted {chatId: true},
 *                                archived {chatId: true}, coins {balance, day},
 *                                achievements {counts {key: n}, unlocked {id: millis}} (owner only)
 * usernames/{lowercase}          uid
 * lookups/{e:email | p:digits}   uid
 * avatars/{uid}                  data (JPEG bytes), updatedAt
 * chats/{chatId}                 members [uid, uid], names {uid: name}, lastMessage,
 *                                lastMessageAt, lastSenderId, unread {uid: count},
 *                                typing {uid: ts}, typingText {uid: text}, delivered {uid: ts}, clearedAt {uid: ts},
 *                                streak {count, day, by {uid: day}},
 *                                call {id, callerId, video, startedAt} (while a call rings / runs)
 *                                reaction {by, emoji, messageId, text, at} (latest reaction)
 *                                stories {uid: until when that member has a story}
 *                                feed {uid: when that member's newest feed item was made},
 *                                feedRev {uid: when that member last deleted a feed item}
 * chats/{chatId}/messages/{id}   senderId, createdAt, type (text|image|voice|file|call|video_note|gift|sticker),
 *                                text, gift (catalog id), mediaId, mediaParts, width, height, durationMs, fileName, fileSize,
 *                                mimeType, replyTo {id, senderId, text}, deleted, deletedFor [uid],
 *                                callId, video, callStatus, reactions {uid: emoji}, forwarded, edited,
 *                                story {ownerId, id, text} (a reply or reaction to a story)
 * chats/{chatId}/media/{id}      senderId, data (bytes), createdAt
 * chats/{chatId}/calls/{id}      callerId, calleeId, video, status, offer, answer, ringing,
 *                                cameraOff {uid: bool}, createdAt, answeredAt, endedAt
 * chats/{chatId}/calls/{id}/candidates/{id}  senderId, sdp, sdpMid, sdpMLineIndex, createdAt
 * stories/{uid}/items/{id}      type (image|video|text), text, bg, mediaId, mediaParts, width, height,
 *                                durationMs, createdAt, expiresAt
 * stories/{uid}/media/{id}      senderId, data (bytes), createdAt, parts
 * stories/{uid}/views/{id}      {viewerUid: time} (who saw the story)
 * feed/{uid}/items/{id}         type (photo|status|story|post), createdAt, text, emoji, until, bg, mediaId,
 *                                width, height, expiresAt (activity feed, see feed.Feed)
 * feed/{uid}/media/{id}         senderId, data (bytes), createdAt (a post's photo)
 * </pre>
 */
public abstract class BaseActivity extends AppCompatActivity {

    public static final String USERS = "users";
    public static final String CHATS = "chats";
    public static final String MESSAGES = "messages";

    /** Telegram's classic avatar palette. */
    private static final int[] AVATAR_COLORS = {
            0xFFE17076, 0xFFFAA774, 0xFFA695E7, 0xFF7BC862,
            0xFF6EC9CB, 0xFF65AADD, 0xFFEE7AAE
    };

    /**
     * Draws the app behind the system bars and pads the given views so content stays visible.
     *
     * @param topView        receives the status bar height as extra top padding (usually the app bar)
     * @param bottomView     receives the navigation bar / keyboard height as extra bottom padding
     * @param lightStatusBar true when the screen behind the status bar is light (dark icons)
     */
    protected void setupEdgeToEdge(@Nullable View topView, @Nullable View bottomView, boolean lightStatusBar) {
        WindowCompat.enableEdgeToEdge(getWindow());
        boolean night = isNightMode();
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        controller.setAppearanceLightStatusBars(lightStatusBar && !night);
        controller.setAppearanceLightNavigationBars(!night);

        final int topPadding = topView != null ? topView.getPaddingTop() : 0;
        final int bottomPadding = bottomView != null ? bottomView.getPaddingBottom() : 0;
        View root = findViewById(android.R.id.content);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            v.setPadding(bars.left, 0, bars.right, 0);
            onKeyboardInsets(Math.max(0, ime.bottom - bars.bottom));
            if (topView != null) {
                topView.setPadding(topView.getPaddingLeft(), topPadding + bars.top,
                        topView.getPaddingRight(), topView.getPaddingBottom());
            }
            if (bottomView != null) {
                bottomView.setPadding(bottomView.getPaddingLeft(), bottomView.getPaddingTop(),
                        bottomView.getPaddingRight(), bottomPadding + Math.max(bars.bottom, ime.bottom));
            }
            return insets;
        });
    }

    /** Keyboard height in pixels (0 when hidden), reported on every insets change. */
    protected void onKeyboardInsets(int keyboardHeight) {
    }

    protected boolean isNightMode() {
        int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    /**
     * Returns the signed-in user, or sends the user to the login screen and returns null.
     * Screens that need an account call this first in onCreate.
     */
    @Nullable
    protected FirebaseUser requireUser() {
        FirebaseUser user = FirebaseAuth.getInstance().getCurrentUser();
        if (user == null) {
            openClearingTask(LoginActivity.class);
        }
        return user;
    }

    /**
     * Makes sure users/{uid} exists with a name, repairing accounts whose profile was never
     * saved, then moves accounts from before privacy settings to the new layout
     * ({@link Profiles#migrate}: email hidden, lookups for search). Never overwrites the phone.
     */
    protected void ensureProfile(FirebaseUser user) {
        String email = user.getEmail() == null ? "" : user.getEmail().toLowerCase(Locale.ROOT);
        if (email.isEmpty()) return;
        DocumentReference ref = FirebaseFirestore.getInstance().collection(USERS).document(user.getUid());
        ref.get().addOnSuccessListener(doc -> {
            Profiles.migrate(this, user);
            Map<String, Object> fixes = new HashMap<>();
            String name = doc.getString("name");
            if (name == null || name.trim().isEmpty()) {
                String displayName = user.getDisplayName();
                fixes.put("name", displayName == null || displayName.trim().isEmpty()
                        ? email.substring(0, email.indexOf('@') > 0 ? email.indexOf('@') : email.length())
                        : displayName);
            }
            if (!doc.exists()) fixes.put("createdAt", FieldValue.serverTimestamp());
            if (fixes.isEmpty()) return;
            ref.set(fixes, SetOptions.merge()).addOnFailureListener(e ->
                    Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
        }).addOnFailureListener(e ->
                Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
    }

    /** Opens a screen as the only one in the back stack (after login, register or logout). */
    public void openClearingTask(Class<?> activity) {
        Intent intent = new Intent(this, activity);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
    }

    /** One chat per pair of users: the id is both uids sorted and joined with "_". */
    public static String chatIdFor(String uidA, String uidB) {
        List<String> members = membersFor(uidA, uidB);
        return members.get(0) + "_" + members.get(1);
    }

    /** Chat members, always sorted so security rules can match them against the chat id. */
    public static List<String> membersFor(String uidA, String uidB) {
        return uidA.compareTo(uidB) < 0 ? Arrays.asList(uidA, uidB) : Arrays.asList(uidB, uidA);
    }

    /** Turns Firebase errors into short messages for the user. */
    public static String authErrorMessage(Context context, Exception e) {
        if (e instanceof FirebaseNetworkException) {
            return context.getString(R.string.error_network);
        } else if (e instanceof FirebaseAuthUserCollisionException) {
            // Google sign-in for an email that already has a password account (non-Gmail
            // addresses; for Gmail, Firebase signs in to the existing account instead).
            if ("ERROR_ACCOUNT_EXISTS_WITH_DIFFERENT_CREDENTIAL".equals(
                    ((FirebaseAuthUserCollisionException) e).getErrorCode())) {
                return context.getString(R.string.error_use_password_sign_in);
            }
            return context.getString(R.string.error_email_in_use);
        } else if (e instanceof FirebaseAuthWeakPasswordException) {
            return context.getString(R.string.error_weak_password);
        } else if (e instanceof FirebaseAuthInvalidUserException
                || e instanceof FirebaseAuthInvalidCredentialsException) {
            return context.getString(R.string.error_wrong_credentials);
        }
        return context.getString(R.string.error_generic, e.getLocalizedMessage());
    }

    /** Chat list style: "14:05" today, "Yesterday", "Mon" this week, "12.11.26" otherwise. */
    public static String formatChatTime(Context context, @Nullable Date date) {
        if (date == null) return "";
        long millis = date.getTime();
        long age = System.currentTimeMillis() - millis;
        String pattern;
        if (DateUtils.isToday(millis)) {
            pattern = "HH:mm";
        } else if (isYesterday(millis)) {
            return context.getString(R.string.date_yesterday);
        } else if (age < 6 * DateUtils.DAY_IN_MILLIS) {
            pattern = "EEE";
        } else {
            pattern = "dd.MM.yy";
        }
        return new SimpleDateFormat(pattern, appLocale(context)).format(date);
    }

    public static boolean isYesterday(long millis) {
        return DateUtils.isToday(millis + DateUtils.DAY_IN_MILLIS);
    }

    /** Asks for a friend's email, finds their account and opens (or creates) the chat. */
    protected void showNewChatDialog() {
        FirebaseUser me = FirebaseAuth.getInstance().getCurrentUser();
        if (me == null) return;
        TextInputLayout layout = new TextInputLayout(this);
        layout.setHint(getString(R.string.new_chat_hint));
        TextInputEditText input = new TextInputEditText(layout.getContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setSingleLine(true);
        layout.addView(input);
        FrameLayout container = new FrameLayout(this);
        int pad = Math.round(24 * getResources().getDisplayMetrics().density);
        container.setPadding(pad, pad / 3, pad, 0);
        container.addView(layout);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.new_chat)
                .setView(container)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.start_chat, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String query = input.getText() == null ? "" : input.getText().toString().trim();
            if (query.isEmpty()) {
                layout.setError(getString(R.string.error_required));
            } else if (query.equalsIgnoreCase(me.getEmail())) {
                layout.setError(getString(R.string.cant_chat_with_self));
            } else {
                layout.setError(null);
                startChatWith(me, query, dialog, layout);
            }
        }));
        dialog.show();
    }

    /** Finds the person by username, email or phone (see {@link Profiles#find}) and opens the chat. */
    private void startChatWith(FirebaseUser me, String query, AlertDialog dialog, TextInputLayout layout) {
        Profiles.find(query, (found, errorRes, error) -> {
            if (errorRes != 0) {
                layout.setError(getString(errorRes));
                return;
            }
            if (error != null) {
                layout.setError(authErrorMessage(this, error));
                return;
            }
            if (found == null) {
                layout.setError(getString(R.string.user_not_found));
                return;
            }
            if (found.uid.equals(me.getUid())) {
                layout.setError(getString(R.string.cant_chat_with_self));
                return;
            }
            FirebaseFirestore db = FirebaseFirestore.getInstance();
            String chatId = chatIdFor(me.getUid(), found.uid);
            Map<String, Object> names = new HashMap<>();
            names.put(me.getUid(), myName(me));
            names.put(found.uid, found.name);
            Map<String, Object> chat = new HashMap<>();
            chat.put("members", membersFor(me.getUid(), found.uid));
            chat.put("names", names);
            // Merge so an existing chat keeps its messages and counters.
            db.collection(CHATS).document(chatId).set(chat, SetOptions.merge())
                    .addOnFailureListener(e ->
                            Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
            dialog.dismiss();
            openChat(chatId, found.name);
        });
    }

    /**
     * Opens the chat with a person whose uid and name are already known (the Nearby radar).
     * A chat that doesn't exist yet gets its members and names, so it has a name in both chat
     * lists; an existing one keeps the names it has.
     */
    protected void openChatWith(FirebaseUser me, String uid, String name) {
        String chatId = chatIdFor(me.getUid(), uid);
        DocumentReference ref = FirebaseFirestore.getInstance().collection(CHATS).document(chatId);
        ref.get().addOnSuccessListener(doc -> {
            if (doc.exists()) return;
            Map<String, Object> names = new HashMap<>();
            names.put(me.getUid(), myName(me));
            names.put(uid, name);
            Map<String, Object> chat = new HashMap<>();
            chat.put("members", membersFor(me.getUid(), uid));
            chat.put("names", names);
            ref.set(chat, SetOptions.merge());
        });
        openChat(chatId, name);
    }

    /** The name other people see for me: the profile name kept in Firebase Auth, or the email. */
    public static String myName(FirebaseUser me) {
        String name = me.getDisplayName();
        return TextUtils.isEmpty(name) ? String.valueOf(me.getEmail()) : name;
    }

    protected void openChat(String chatId, String name) {
        Intent intent = new Intent(this, ChatActivity.class);
        intent.putExtra(ChatActivity.EXTRA_CHAT_ID, chatId);
        intent.putExtra(ChatActivity.EXTRA_NAME, name);
        startActivity(intent);
    }

    /** Opens the share sheet with an invitation to Talkflow. */
    protected void inviteFriends() {
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, getString(R.string.invite_text));
        startActivity(Intent.createChooser(send, getString(R.string.nav_invite)));
    }

    /** Saved Messages is a chat with yourself: chat id "uid_uid". */
    public static boolean isSavedChat(String chatId, String myUid) {
        return otherMember(chatId, myUid).equals(myUid);
    }

    /** Opens (creating it the first time) my Saved Messages chat. */
    protected void openSavedMessages() {
        FirebaseUser me = FirebaseAuth.getInstance().getCurrentUser();
        if (me == null) return;
        String chatId = chatIdFor(me.getUid(), me.getUid());
        Map<String, Object> names = new HashMap<>();
        names.put(me.getUid(), myName(me));
        Map<String, Object> chat = new HashMap<>();
        chat.put("members", membersFor(me.getUid(), me.getUid()));
        chat.put("names", names);
        FirebaseFirestore.getInstance().collection(CHATS).document(chatId).set(chat, SetOptions.merge());
        openChat(chatId, getString(R.string.saved_messages));
    }

    /** The language the screens are shown in (follows the app language setting). */
    public static Locale appLocale(Context context) {
        return context.getResources().getConfiguration().getLocales().get(0);
    }

    /** The other member of a two-person chat id ("uidA_uidB"). */
    public static String otherMember(String chatId, String myUid) {
        String[] uids = chatId.split("_");
        if (uids.length != 2) return myUid;
        return uids[0].equals(myUid) ? uids[1] : uids[0];
    }

    public static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /** Shows the user's initials on a circle colored consistently from their name. */
    public static void bindAvatar(TextView view, String name) {
        view.setText(initials(name));
        view.setBackgroundTintList(ColorStateList.valueOf(avatarColor(name)));
    }

    public static String initials(String name) {
        String[] parts = name.trim().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) return "?";
        StringBuilder sb = new StringBuilder();
        sb.appendCodePoint(parts[0].codePointAt(0));
        if (parts.length > 1) sb.appendCodePoint(parts[parts.length - 1].codePointAt(0));
        return sb.toString().toUpperCase(Locale.getDefault());
    }

    public static int avatarColor(String name) {
        return AVATAR_COLORS[Math.abs(name.hashCode() % AVATAR_COLORS.length)];
    }
}
