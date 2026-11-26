package com.example.talkflow;

import android.os.Bundle;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;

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

    private FirebaseUser user;
    private Profiles.Privacy privacy = new Profiles.Privacy();
    @Nullable
    private ListenerRegistration listener;
    private MaterialSwitch findEmail;
    private MaterialSwitch findPhone;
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
        binding = false;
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
