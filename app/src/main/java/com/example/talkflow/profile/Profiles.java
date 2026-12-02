package com.example.talkflow.profile;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.achievements.AchievementCatalog;
import com.example.talkflow.achievements.Achievements;
import com.example.talkflow.R;
import com.example.talkflow.media.MediaRepository;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.FirebaseFirestoreException;
import com.google.firebase.firestore.SetOptions;
import com.google.firebase.firestore.WriteBatch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Privacy, usernames and people search. Firestore rules can't hide single fields, so:
 * <ul>
 *   <li>{@code users/{uid}} is public, and carries {@code email} / {@code phone} only while
 *   the owner shows them ({@code privacy.email}, {@code privacy.phone});</li>
 *   <li>{@code private/{uid}.phone} is the owner's own copy of the number;</li>
 *   <li>{@code usernames/{lowercase}} → uid claims a unique username;</li>
 *   <li>{@code lookups/e:<email>} and {@code lookups/p:<digits>} → uid let people who already
 *   know an email or number find the account ("Find me by email / phone").</li>
 * </ul>
 * Lookups can only be read by exact key, and {@code users} can't be listed or queried.
 */
public final class Profiles {

    static final String PRIVATE = "private";
    static final String USERNAMES = "usernames";
    static final String LOOKUPS = "lookups";

    public static final String EVERYBODY = "everybody";
    public static final String NOBODY = "nobody";

    static final int USERNAME_MIN = 5;
    public static final int USERNAME_MAX = 32;
    private static final Pattern USERNAME = Pattern.compile("^[A-Za-z0-9_]{5,32}$");
    private static final Pattern PHONE_INPUT = Pattern.compile("^[+0-9\\s\\-().]+$");

    private static final String PREFS = "profiles";

    /** What the user shares; stored publicly in users/{uid}.privacy (the flags aren't secret). */
    public static final class Privacy {
        public String email = NOBODY;
        public String phone = EVERYBODY;
        public boolean findByEmail = true;
        public boolean findByPhone = true;
        /** Live typing preview: the other person sees my text while I write it. Off unless turned on. */
        public boolean shareTyping;
        /** Activity feed: my new photo, status and stories are told to the people I chat with. */
        public boolean shareActivity = true;
        /**
         * Friend Constellation: the people I chat with can read who else I chat with
         * (constellations/{uid}). Off unless turned on.
         */
        public boolean shareConnections;

        @SuppressWarnings("unchecked")
        public static Privacy from(@Nullable DocumentSnapshot userDoc) {
            Privacy p = new Privacy();
            Object raw = userDoc == null ? null : userDoc.get("privacy");
            if (!(raw instanceof Map)) return p;
            Map<String, Object> map = (Map<String, Object>) raw;
            if (map.get("email") instanceof String) p.email = (String) map.get("email");
            if (map.get("phone") instanceof String) p.phone = (String) map.get("phone");
            if (map.get("findByEmail") instanceof Boolean) p.findByEmail = (Boolean) map.get("findByEmail");
            if (map.get("findByPhone") instanceof Boolean) p.findByPhone = (Boolean) map.get("findByPhone");
            if (map.get("shareTyping") instanceof Boolean) p.shareTyping = (Boolean) map.get("shareTyping");
            if (map.get("shareActivity") instanceof Boolean) p.shareActivity = (Boolean) map.get("shareActivity");
            if (map.get("shareConnections") instanceof Boolean) p.shareConnections = (Boolean) map.get("shareConnections");
            return p;
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new HashMap<>();
            map.put("email", email);
            map.put("phone", phone);
            map.put("findByEmail", findByEmail);
            map.put("findByPhone", findByPhone);
            map.put("shareTyping", shareTyping);
            map.put("shareActivity", shareActivity);
            map.put("shareConnections", shareConnections);
            return map;
        }
    }

    /** A user found by {@link #find}. */
    public static final class Found {
        public final String uid;
        public final String name;

        Found(String uid, String name) {
            this.uid = uid;
            this.name = name;
        }
    }

    public interface FindCallback {
        /** {@code found} is null when nobody matches; {@code errorRes} is set for invalid input. */
        void onResult(@Nullable Found found, int errorRes, @Nullable Exception error);
    }

    private Profiles() {
    }

    private static FirebaseFirestore db() {
        return FirebaseFirestore.getInstance();
    }

    private static DocumentReference userRef(String uid) {
        return db().collection(BaseActivity.USERS).document(uid);
    }

    public static DocumentReference privateRef(String uid) {
        return db().collection(PRIVATE).document(uid);
    }

    @Nullable
    static String emailOf(FirebaseUser user) {
        return user.getEmail() == null ? null : user.getEmail().toLowerCase(Locale.ROOT);
    }

    @Nullable
    private static String emailKey(@Nullable String email) {
        if (TextUtils.isEmpty(email) || email.contains("/")) return null; // "/" can't be in a doc id
        return "e:" + email.toLowerCase(Locale.ROOT);
    }

    /**
     * "p:37360123456" (the international number's digits) for anything that looks like a phone
     * number, also local ones like "060123456" in the phone's country; else null.
     */
    @Nullable
    static String phoneKey(@Nullable String phone) {
        if (TextUtils.isEmpty(phone) || !PHONE_INPUT.matcher(phone).matches()) return null;
        String e164 = Phones.toE164(phone);
        return e164 != null ? digitsKey(e164) : digitsKey(phone);
    }

    /**
     * The lookup keys a number may be stored under: {@link #phoneKey} and, for accounts that
     * saved a number before it was validated, its raw digits.
     */
    static List<String> phoneKeys(@Nullable String phone) {
        List<String> keys = new ArrayList<>();
        String key = phoneKey(phone);
        if (key == null) return keys;
        keys.add(key);
        String raw = digitsKey(phone);
        if (raw != null && !raw.equals(key)) keys.add(raw);
        return keys;
    }

    @Nullable
    private static String digitsKey(String phone) {
        String digits = phone.replaceAll("[^0-9]", "");
        return digits.length() >= 6 && digits.length() <= 15 ? "p:" + digits : null;
    }

    public static boolean isValidUsername(String name) {
        return USERNAME.matcher(name).matches();
    }

    // ---- Privacy and phone ----------------------------------------------------------------

    /**
     * Publishes the profile according to {@code privacy}: shows or removes email and phone in
     * users/{uid}, stores the phone privately and keeps the lookups in step.
     *
     * @param oldPhone the previous number, whose lookup is removed when it changed
     * @param onPhoneTaken called if another account already owns the number's lookup
     */
    public static Task<Void> apply(FirebaseUser user, Privacy privacy, @Nullable String phone,
                            @Nullable String oldPhone, @Nullable Runnable onPhoneTaken) {
        String uid = user.getUid();
        String email = emailOf(user);
        Map<String, Object> profile = new HashMap<>();
        profile.put("privacy", privacy.toMap());
        profile.put("email", EVERYBODY.equals(privacy.email) && email != null ? email : FieldValue.delete());
        profile.put("phone", EVERYBODY.equals(privacy.phone) && !TextUtils.isEmpty(phone)
                ? phone : FieldValue.delete());

        WriteBatch batch = db().batch();
        batch.set(userRef(uid), profile, SetOptions.merge());
        batch.set(privateRef(uid), Collections.singletonMap("phone", phone == null ? "" : phone),
                SetOptions.merge());
        String emailKey = emailKey(email);
        if (emailKey != null) {
            DocumentReference ref = db().collection(LOOKUPS).document(emailKey);
            if (privacy.findByEmail) {
                batch.set(ref, Collections.singletonMap("uid", uid));
            } else {
                batch.delete(ref);
            }
        }
        Task<Void> main = batch.commit();

        // The phone lookup is written on its own: if someone else owns the number, only it fails.
        String newKey = phoneKey(phone);
        for (String oldKey : phoneKeys(oldPhone)) {
            if (!oldKey.equals(newKey)) deleteOwnLookup(oldKey, uid);
        }
        if (newKey != null) {
            DocumentReference ref = db().collection(LOOKUPS).document(newKey);
            if (privacy.findByPhone) {
                ref.set(Collections.singletonMap("uid", uid)).addOnFailureListener(e -> {
                    if (isDenied(e) && onPhoneTaken != null) onPhoneTaken.run();
                });
            } else {
                deleteOwnLookup(newKey, uid);
            }
        }
        return main;
    }

    /** Deletes a lookup only if it is ours (another account may own that number). */
    private static void deleteOwnLookup(String key, String uid) {
        DocumentReference ref = db().collection(LOOKUPS).document(key);
        ref.get().addOnSuccessListener(doc -> {
            if (doc.exists() && uid.equals(doc.getString("uid"))) ref.delete();
        });
    }

    /** Reads my privacy and phone, then {@link #apply}s them with one change made by {@code edit}. */
    public static void update(FirebaseUser user, PrivacyEdit edit, @Nullable Runnable onPhoneTaken,
                       MediaRepository.Callback<Exception> onDone) {
        Task<DocumentSnapshot> profile = userRef(user.getUid()).get();
        Task<DocumentSnapshot> secret = privateRef(user.getUid()).get();
        Tasks.whenAllComplete(profile, secret).addOnCompleteListener(t -> {
            if (!profile.isSuccessful()) {
                // Without the current settings we'd overwrite them with defaults.
                onDone.onResult(profile.getException());
                return;
            }
            DocumentSnapshot userDoc = profile.getResult();
            String phone = phoneOf(secret.isSuccessful() ? secret.getResult() : null, userDoc);
            Privacy privacy = Privacy.from(userDoc);
            String newPhone = edit.apply(privacy, phone);
            apply(user, privacy, newPhone, phone, onPhoneTaken)
                    .addOnSuccessListener(v -> onDone.onResult(null))
                    .addOnFailureListener(onDone::onResult);
        });
    }

    public interface PrivacyEdit {
        /** Changes {@code privacy} in place and returns the phone number to keep. */
        @Nullable
        String apply(Privacy privacy, @Nullable String phone);
    }

    /** My number: the private copy, or the public one for accounts from before privacy settings. */
    @Nullable
    static String phoneOf(@Nullable DocumentSnapshot privateDoc, @Nullable DocumentSnapshot userDoc) {
        String phone = privateDoc == null ? null : privateDoc.getString("phone");
        if (TextUtils.isEmpty(phone) && userDoc != null) phone = userDoc.getString("phone");
        return TextUtils.isEmpty(phone) ? null : phone;
    }

    /**
     * Moves an account from before privacy settings to the new layout once per device and
     * sign-in: hides the email by default, copies the phone privately and creates the lookups.
     */
    public static void migrate(Context context, FirebaseUser user) {
        SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String key = "migrated_" + user.getUid();
        if (prefs.getBoolean(key, false)) return;
        update(user, (privacy, phone) -> phone, null, error -> {
            if (error == null) prefs.edit().putBoolean(key, true).apply();
        });
    }

    // ---- Usernames ------------------------------------------------------------------------

    /**
     * Claims {@code newName} (empty to remove it) and frees {@code oldName}, in one batch, so
     * the rules can check users/{uid}.username against the claim.
     */
    public static Task<Void> setUsername(FirebaseUser user, @Nullable String oldName, String newName) {
        String uid = user.getUid();
        String oldLower = TextUtils.isEmpty(oldName) ? null : oldName.toLowerCase(Locale.ROOT);
        String newLower = newName.isEmpty() ? null : newName.toLowerCase(Locale.ROOT);
        WriteBatch batch = db().batch();
        if (newLower != null && !newLower.equals(oldLower)) {
            Map<String, Object> claim = new HashMap<>();
            claim.put("uid", uid);
            claim.put("createdAt", FieldValue.serverTimestamp());
            batch.set(db().collection(USERNAMES).document(newLower), claim);
        }
        if (oldLower != null && !oldLower.equals(newLower)) {
            batch.delete(db().collection(USERNAMES).document(oldLower));
        }
        batch.set(userRef(uid), Collections.singletonMap("username",
                newLower == null ? FieldValue.delete() : newName), SetOptions.merge());
        if (newLower != null) Achievements.add(batch, uid, AchievementCatalog.USERNAME);
        return batch.commit();
    }

    /** "@name" for display, or null. */
    @Nullable
    static String handle(@Nullable DocumentSnapshot userDoc) {
        String name = userDoc == null ? null : userDoc.getString("username");
        return TextUtils.isEmpty(name) ? null : "@" + name;
    }

    // ---- Search ---------------------------------------------------------------------------

    /** Finds an account by username ("@name" or "name"), email or phone number. */
    public static void find(String rawQuery, FindCallback callback) {
        String query = rawQuery.trim();
        List<String> paths = new ArrayList<>();
        if (query.indexOf('@') > 0 && query.indexOf('.', query.indexOf('@')) > 0) {
            String key = emailKey(query);
            if (key == null) {
                callback.onResult(null, R.string.error_invalid_email, null);
                return;
            }
            paths.add(LOOKUPS + "/" + key);
        } else if (phoneKey(query) != null) {
            for (String key : phoneKeys(query)) paths.add(LOOKUPS + "/" + key);
        } else {
            String name = query.startsWith("@") ? query.substring(1) : query;
            if (!isValidUsername(name)) {
                callback.onResult(null, R.string.error_search_query, null);
                return;
            }
            paths.add(USERNAMES + "/" + name.toLowerCase(Locale.ROOT));
        }
        findAt(paths, 0, query, callback);
    }

    /** Tries the index entries in order and opens the first that names someone. */
    private static void findAt(List<String> paths, int index, String query, FindCallback callback) {
        db().document(paths.get(index)).get().addOnSuccessListener(entry -> {
            String uid = entry.getString("uid");
            if (uid == null) {
                if (index + 1 < paths.size()) {
                    findAt(paths, index + 1, query, callback);
                } else {
                    callback.onResult(null, 0, null);
                }
                return;
            }
            userRef(uid).get().addOnSuccessListener(user -> {
                String name = user.getString("name");
                callback.onResult(new Found(uid, TextUtils.isEmpty(name) ? query : name), 0, null);
            }).addOnFailureListener(e -> callback.onResult(null, 0, e));
        }).addOnFailureListener(e -> callback.onResult(null, 0, e));
    }

    public static boolean isDenied(Exception e) {
        return e instanceof FirebaseFirestoreException && ((FirebaseFirestoreException) e).getCode()
                == FirebaseFirestoreException.Code.PERMISSION_DENIED;
    }
}
