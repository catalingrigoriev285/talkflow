package com.example.talkflow;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatDelegate;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.UserProfileChangeRequest;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldPath;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.SetOptions;
import com.google.firebase.firestore.WriteBatch;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class SettingsActivity extends BaseActivity {

    private static final String PREFS = "talkflow_settings";
    private static final String KEY_NIGHT_MODE = "night_mode";

    /** Rows that only show a placeholder for now. */
    private static final int[] PLACEHOLDER_ROWS = {
            R.id.row_privacy, R.id.row_data, R.id.row_chat_settings,
            R.id.row_devices, R.id.row_language,
            R.id.row_ask_question, R.id.row_faq, R.id.row_privacy_policy
    };
    private static final int MAX_NAME = 64;
    private static final int MAX_BIO = 140;

    private final FirebaseFirestore db = FirebaseFirestore.getInstance();
    private FirebaseUser user;
    private ListenerRegistration profileListener;
    private String name;
    private String phone;
    private String bio;

    private final ActivityResultLauncher<PickVisualMediaRequest> pickPhoto =
            registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
                if (uri != null) uploadPhoto(uri);
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        user = requireUser();
        if (user == null) return;
        setContentView(R.layout.activity_settings);
        setupEdgeToEdge(findViewById(R.id.app_bar), findViewById(R.id.scroll), true);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());
        showProfile(null);

        for (int id : PLACEHOLDER_ROWS) {
            findViewById(id).setOnClickListener(v -> showComingSoon());
        }
        findViewById(R.id.profile_header).setOnClickListener(v -> editField(R.string.edit_name, name,
                MAX_NAME, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS
                        | InputType.TYPE_TEXT_VARIATION_PERSON_NAME, false, this::saveName));
        findViewById(R.id.row_phone).setOnClickListener(v -> editField(R.string.edit_phone, phone,
                32, InputType.TYPE_CLASS_PHONE, true, value -> saveField("phone", value)));
        findViewById(R.id.row_bio).setOnClickListener(v -> editField(R.string.edit_bio, bio,
                MAX_BIO, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, true,
                value -> saveField("bio", value)));
        findViewById(R.id.row_email).setOnClickListener(v ->
                Toast.makeText(this, R.string.email_read_only, Toast.LENGTH_SHORT).show());
        findViewById(R.id.change_photo_fab).setOnClickListener(v -> choosePhoto());

        MaterialSwitch nightSwitch = findViewById(R.id.switch_night_mode);
        nightSwitch.setChecked(isNightMode());
        nightSwitch.setOnCheckedChangeListener((button, checked) -> setNightMode(this, checked));
        findViewById(R.id.row_night_mode).setOnClickListener(v -> nightSwitch.toggle());

        findViewById(R.id.row_notifications).setOnClickListener(v ->
                startActivity(new Intent(this, NotificationSettingsActivity.class)));
        findViewById(R.id.row_logout).setOnClickListener(v -> confirmLogout());
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (user == null) return;
        profileListener = db.collection(USERS).document(user.getUid())
                .addSnapshotListener((doc, e) -> {
                    if (doc != null && doc.exists()) showProfile(doc);
                });
    }

    @Override
    protected void onStop() {
        if (profileListener != null) profileListener.remove();
        super.onStop();
    }

    private void showProfile(@Nullable DocumentSnapshot doc) {
        if (doc != null) {
            name = doc.getString("name");
            phone = doc.getString("phone");
            bio = doc.getString("bio");
            AvatarLoader.noteVersion(user.getUid(), doc.getLong("photoVersion"));
        } else {
            name = user.getDisplayName();
        }
        String email = user.getEmail();
        String displayName = TextUtils.isEmpty(name) ? (email == null ? "?" : email) : name;
        AvatarLoader.bind(findViewById(R.id.avatar), user.getUid(), displayName);
        ((TextView) findViewById(R.id.profile_name)).setText(displayName);
        ((TextView) findViewById(R.id.email_value)).setText(email);
        ((TextView) findViewById(R.id.phone_value)).setText(TextUtils.isEmpty(phone) ? "—" : phone);
        ((TextView) findViewById(R.id.bio_value)).setText(
                TextUtils.isEmpty(bio) ? getString(R.string.bio_placeholder) : bio);
    }

    /** A dialog with one text field, prefilled with {@code current}. */
    private void editField(int titleRes, @Nullable String current, int maxLength, int inputType,
                           boolean allowEmpty, MediaRepository.Callback<String> onSave) {
        TextInputLayout layout = new TextInputLayout(this);
        layout.setCounterEnabled(true);
        layout.setCounterMaxLength(maxLength);
        TextInputEditText input = new TextInputEditText(layout.getContext());
        input.setInputType(inputType);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLength)});
        input.setText(current);
        if (current != null) input.setSelection(current.length());
        layout.addView(input);
        FrameLayout container = new FrameLayout(this);
        int pad = dp(this, 24);
        container.setPadding(pad, pad / 3, pad, 0);
        container.addView(layout);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(titleRes)
                .setView(container)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = input.getText() == null ? "" : input.getText().toString().trim();
            if (value.isEmpty() && !allowEmpty) {
                layout.setError(getString(R.string.error_required));
                return;
            }
            onSave.onResult(value);
            dialog.dismiss();
        }));
        dialog.show();
    }

    private Map<String, Object> profileUpdate() {
        Map<String, Object> data = new HashMap<>();
        // Rules require every profile write to carry the sign-in email.
        data.put("email", String.valueOf(user.getEmail()).toLowerCase(Locale.ROOT));
        return data;
    }

    private void saveField(String field, String value) {
        Map<String, Object> data = profileUpdate();
        data.put(field, value);
        db.collection(USERS).document(user.getUid()).set(data, SetOptions.merge())
                .addOnFailureListener(this::showError);
    }

    /** Saves the name in the profile, in Firebase Auth and in every chat's names map. */
    private void saveName(String newName) {
        Map<String, Object> data = profileUpdate();
        data.put("name", newName);
        db.collection(USERS).document(user.getUid()).set(data, SetOptions.merge())
                .addOnFailureListener(this::showError);
        user.updateProfile(new UserProfileChangeRequest.Builder().setDisplayName(newName).build());
        db.collection(CHATS).whereArrayContains("members", user.getUid()).get()
                .addOnSuccessListener(chats -> {
                    WriteBatch batch = db.batch();
                    for (DocumentSnapshot chat : chats.getDocuments()) {
                        batch.update(chat.getReference(), FieldPath.of("names", user.getUid()), newName);
                    }
                    batch.commit().addOnFailureListener(this::showError);
                });
    }

    private void choosePhoto() {
        if (!AvatarLoader.hasPhoto(user.getUid())) {
            launchPhotoPicker();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.profile_photo)
                .setItems(new CharSequence[]{getString(R.string.choose_photo), getString(R.string.remove_photo)},
                        (d, which) -> {
                            if (which == 0) {
                                launchPhotoPicker();
                            } else {
                                AvatarLoader.remove(this, user.getUid(), String.valueOf(user.getEmail()));
                                showProfile(null);
                            }
                        })
                .show();
    }

    private void launchPhotoPicker() {
        pickPhoto.launch(new PickVisualMediaRequest.Builder()
                .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                .build());
    }

    private void uploadPhoto(Uri uri) {
        Toast.makeText(this, R.string.uploading_photo, Toast.LENGTH_SHORT).show();
        uploadAvatar(this, user, uri, () -> AvatarLoader.bind(findViewById(R.id.avatar), user.getUid(),
                TextUtils.isEmpty(name) ? String.valueOf(user.getEmail()) : name));
    }

    /** Compresses {@code uri} into a profile photo and saves it; used by Settings and Register. */
    static void uploadAvatar(Context context, FirebaseUser user, Uri uri, Runnable onDone) {
        Context app = context.getApplicationContext();
        MediaRepository.IO.execute(() -> {
            try {
                byte[] bytes = MediaRepository.avatarBytes(app, uri);
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                        AvatarLoader.upload(app, user.getUid(), String.valueOf(user.getEmail()), bytes, onDone,
                                e -> Toast.makeText(app, authErrorMessage(app, e), Toast.LENGTH_LONG).show()));
            } catch (Exception e) {
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                        Toast.makeText(app, R.string.error_image, Toast.LENGTH_LONG).show());
            }
        });
    }

    private void showError(Exception e) {
        Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show();
    }

    private void confirmLogout() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.log_out)
                .setMessage(R.string.log_out_confirm)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.log_out, (dialog, which) -> {
                    TalkflowMessagingService.signOut(this, () -> openClearingTask(LoginActivity.class));
                })
                .show();
    }

    /** Restores the night mode chosen in Settings; call before the first activity is created. */
    static void applySavedNightMode(Context context) {
        int mode = prefs(context).getInt(KEY_NIGHT_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        AppCompatDelegate.setDefaultNightMode(mode);
    }

    static void setNightMode(Context context, boolean enabled) {
        int mode = enabled ? AppCompatDelegate.MODE_NIGHT_YES : AppCompatDelegate.MODE_NIGHT_NO;
        prefs(context).edit().putInt(KEY_NIGHT_MODE, mode).apply();
        AppCompatDelegate.setDefaultNightMode(mode);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
