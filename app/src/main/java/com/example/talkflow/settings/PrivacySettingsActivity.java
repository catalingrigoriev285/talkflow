package com.example.talkflow.settings;

import android.content.SharedPreferences;
import android.content.Context;
import android.os.Bundle;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.constellation.Constellation;
import com.example.talkflow.feed.Feed;
import com.example.talkflow.media.MediaRepository;
import com.example.talkflow.profile.Profiles;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;

/**
 * Who sees my email and phone, and whether people who know them can find me. The choices
 * are applied by {@link Profiles}: hidden fields are removed from users/{uid}, and the
 * search lookups are created or deleted. Finding someone by username always works.
 */
public class PrivacySettingsActivity extends BaseActivity {

    private static final String PREFS = "talkflow_privacy";
    private static final String KEY_SHARE_TYPING = "share_typing";
    private static final String KEY_SHARE_ACTIVITY = "share_activity";
    private static final String KEY_SHARE_CONNECTIONS = "share_connections";

    private FirebaseUser user;
    private Profiles.Privacy privacy = new Profiles.Privacy();
    @Nullable
    private ListenerRegistration listener;
    private MaterialSwitch findEmail;
    private MaterialSwitch findPhone;
    private MaterialSwitch shareTyping;
    private MaterialSwitch shareActivity;
    private MaterialSwitch shareConnections;
    /** Ignore switch callbacks while showing the stored values. */
    private boolean binding;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        user = requireUser();
        if (user == null) return;
        setContentView(R.layout.activity_privacy_settings);
        setupEdgeToEdge(findViewById(R.id.app_bar), findViewById(R.id.scroll), true);
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        findEmail = findViewById(R.id.switch_find_email);
        findPhone = findViewById(R.id.switch_find_phone);
        findViewById(R.id.row_email_visibility).setOnClickListener(v ->
                chooseVisibility(R.string.privacy_who_sees_email, privacy.email, value -> change(p -> p.email = value)));
        findViewById(R.id.row_phone_visibility).setOnClickListener(v ->
                chooseVisibility(R.string.privacy_who_sees_phone, privacy.phone, value -> change(p -> p.phone = value)));
        findEmail.setOnCheckedChangeListener((b, checked) -> {
            if (!binding) change(p -> p.findByEmail = checked);
        });
        findPhone.setOnCheckedChangeListener((b, checked) -> {
            if (!binding) change(p -> p.findByPhone = checked);
        });
        findViewById(R.id.row_find_email).setOnClickListener(v -> findEmail.toggle());
        findViewById(R.id.row_find_phone).setOnClickListener(v -> findPhone.toggle());
        shareTyping = findViewById(R.id.switch_share_typing);
        shareTyping.setOnCheckedChangeListener((b, checked) -> {
            if (!binding) change(p -> p.shareTyping = checked);
        });
        findViewById(R.id.row_share_typing).setOnClickListener(v -> shareTyping.toggle());
        shareActivity = findViewById(R.id.switch_share_activity);
        shareActivity.setOnCheckedChangeListener((b, checked) -> {
            if (binding) return;
            change(p -> p.shareActivity = checked);
            // What was shared so far goes with it; posts are made on purpose and stay.
            if (!checked) Feed.deleteEvents(user.getUid());
        });
        findViewById(R.id.row_share_activity).setOnClickListener(v -> shareActivity.toggle());
        shareConnections = findViewById(R.id.switch_share_connections);
        shareConnections.setOnCheckedChangeListener((b, checked) -> {
            if (binding) return;
            change(p -> p.shareConnections = checked);
            // Off takes the published list back at once; on, the chat list publishes it.
            if (!checked) Constellation.unpublish(this, user.getUid());
        });
        findViewById(R.id.row_share_connections).setOnClickListener(v -> shareConnections.toggle());
        bind();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (user == null) return;
        listener = FirebaseFirestore.getInstance().collection(USERS).document(user.getUid())
                .addSnapshotListener((doc, e) -> {
                    if (doc == null) return;
                    privacy = Profiles.Privacy.from(doc);
                    bind();
                });
    }

    @Override
    protected void onStop() {
        if (listener != null) listener.remove();
        super.onStop();
    }

    private void bind() {
        ((TextView) findViewById(R.id.email_visibility)).setText(label(privacy.email));
        ((TextView) findViewById(R.id.phone_visibility)).setText(label(privacy.phone));
        binding = true;
        findEmail.setChecked(privacy.findByEmail);
        findPhone.setChecked(privacy.findByPhone);
        shareTyping.setChecked(privacy.shareTyping);
        shareActivity.setChecked(privacy.shareActivity);
        shareConnections.setChecked(privacy.shareConnections);
        binding = false;
        cacheShareTyping(this, privacy.shareTyping);
        cacheShareActivity(this, privacy.shareActivity);
        cacheShareConnections(this, privacy.shareConnections);
    }

    /** Whether I share my typing, as last seen in my profile: the chat screen reads it on every key. */
    public static boolean shareTyping(Context context) {
        return prefs(context).getBoolean(KEY_SHARE_TYPING, false);
    }

    public static void cacheShareTyping(Context context, boolean share) {
        if (share != shareTyping(context)) prefs(context).edit().putBoolean(KEY_SHARE_TYPING, share).apply();
    }

    /**
     * Whether my new photo, status and stories go to the activity feed, as last seen in my
     * profile. On unless turned off; read by {@link Feed} wherever such a change is saved.
     */
    public static boolean shareActivity(Context context) {
        return prefs(context).getBoolean(KEY_SHARE_ACTIVITY, true);
    }

    public static void cacheShareActivity(Context context, boolean share) {
        if (share != shareActivity(context)) prefs(context).edit().putBoolean(KEY_SHARE_ACTIVITY, share).apply();
    }

    /**
     * Whether the people I chat with may read who else I chat with (Friend Constellation), as
     * last seen in my profile. Off unless turned on; read by {@link Constellation#publish}.
     */
    public static boolean shareConnections(Context context) {
        return prefs(context).getBoolean(KEY_SHARE_CONNECTIONS, false);
    }

    public static void cacheShareConnections(Context context, boolean share) {
        if (share != shareConnections(context)) prefs(context).edit().putBoolean(KEY_SHARE_CONNECTIONS, share).apply();
    }

    /** Forgets the cached choices (sign-out): the next account has its own. */
    public static void clearCache(Context context) {
        prefs(context).edit().clear().apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static int label(String visibility) {
        return Profiles.EVERYBODY.equals(visibility) ? R.string.privacy_everybody : R.string.privacy_nobody;
    }

    private void chooseVisibility(int titleRes, String current, MediaRepository.Callback<String> onChosen) {
        String[] values = {Profiles.EVERYBODY, Profiles.NOBODY};
        String[] labels = {getString(R.string.privacy_everybody), getString(R.string.privacy_nobody)};
        int checked = Profiles.EVERYBODY.equals(current) ? 0 : 1;
        new MaterialAlertDialogBuilder(this)
                .setTitle(titleRes)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    if (which != checked) onChosen.onResult(values[which]);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private interface Change {
        void apply(Profiles.Privacy privacy);
    }

    /** Shows the change right away, then applies it to Firestore (reverting on failure). */
    private void change(Change change) {
        change.apply(privacy);
        bind();
        Profiles.update(user, (stored, phone) -> {
            change.apply(stored);
            return phone;
        }, () -> Toast.makeText(this, R.string.error_phone_taken, Toast.LENGTH_LONG).show(), error -> {
            if (error != null) {
                Toast.makeText(this, authErrorMessage(this, error), Toast.LENGTH_LONG).show();
            }
        });
    }
}
