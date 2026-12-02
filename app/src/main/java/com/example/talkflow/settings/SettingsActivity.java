package com.example.talkflow.settings;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.achievements.AchievementCatalog;
import com.example.talkflow.achievements.Achievements;
import com.example.talkflow.achievements.AchievementsActivity;
import com.example.talkflow.gifts.GiftsActivity;
import com.example.talkflow.R;
import com.example.talkflow.auth.LoginActivity;
import com.example.talkflow.media.AvatarLoader;
import com.example.talkflow.media.MediaRepository;
import com.example.talkflow.notifications.TalkflowMessagingService;
import com.example.talkflow.profile.PhoneInput;
import com.example.talkflow.profile.Phones;
import com.example.talkflow.profile.Profiles;
import com.example.talkflow.profile.Status;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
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
    private static final String KEY_LANGUAGE = "language";

    private static final int MAX_NAME = 64;
    private static final int MAX_BIO = 140;

    private final FirebaseFirestore db = FirebaseFirestore.getInstance();
    private FirebaseUser user;
    private ListenerRegistration profileListener;
    private String name;
    private String phone;
    @Nullable
    private String username;
    @Nullable
    private ListenerRegistration privateListener;
    private String bio;
    @Nullable
    private Status status;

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

        findViewById(R.id.profile_header).setOnClickListener(v -> editField(R.string.edit_name, name,
                MAX_NAME, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS
                        | InputType.TYPE_TEXT_VARIATION_PERSON_NAME, false, this::saveName));
        findViewById(R.id.row_phone).setOnClickListener(v -> editPhone());
        findViewById(R.id.row_username).setOnClickListener(v -> editUsername());
        findViewById(R.id.row_privacy).setOnClickListener(v ->
                startActivity(new Intent(this, PrivacySettingsActivity.class)));
        findViewById(R.id.row_bio).setOnClickListener(v -> editField(R.string.edit_bio, bio,
                MAX_BIO, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, true,
                value -> saveField("bio", value)));
        findViewById(R.id.row_status).setOnClickListener(v -> editStatus());
        findViewById(R.id.row_email).setOnClickListener(v ->
                Toast.makeText(this, R.string.email_read_only, Toast.LENGTH_SHORT).show());
        findViewById(R.id.change_photo_fab).setOnClickListener(v -> choosePhoto());

        findViewById(R.id.row_achievements).setOnClickListener(v ->
                startActivity(AchievementsActivity.intent(this, user.getUid(), null)));
        findViewById(R.id.row_gifts).setOnClickListener(v ->
                startActivity(GiftsActivity.intent(this, user.getUid(), null)));
        findViewById(R.id.row_data).setOnClickListener(v ->
                startActivity(new Intent(this, DataStorageActivity.class)));
        findViewById(R.id.row_chat_settings).setOnClickListener(v ->
                startActivity(new Intent(this, ChatSettingsActivity.class)));
        ((TextView) findViewById(R.id.language_value)).setText(languageName(language(this)));
        findViewById(R.id.row_language).setOnClickListener(v -> chooseLanguage());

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
        // My number lives privately (it may be hidden from others).
        privateListener = Profiles.privateRef(user.getUid()).addSnapshotListener((doc, e) -> {
            String own = doc == null ? null : doc.getString("phone");
            if (!TextUtils.isEmpty(own)) {
                phone = own;
                ((TextView) findViewById(R.id.phone_value)).setText(Phones.display(phone));
            }
        });
    }

    @Override
    protected void onStop() {
        if (profileListener != null) profileListener.remove();
        if (privateListener != null) privateListener.remove();
        super.onStop();
    }

    private void showProfile(@Nullable DocumentSnapshot doc) {
        if (doc != null) {
            name = doc.getString("name");
            if (TextUtils.isEmpty(phone)) phone = doc.getString("phone");
            username = doc.getString("username");
            bio = doc.getString("bio");
            status = Status.from(doc);
            AvatarLoader.noteVersion(user.getUid(), doc.getLong("photoVersion"));
            // Achievements for what the profile already had before they existed.
            Long photo = doc.getLong("photoVersion");
            if (photo != null && photo > 0) Achievements.noteMax(AchievementCatalog.PHOTO, 1);
            if (!TextUtils.isEmpty(username)) Achievements.noteMax(AchievementCatalog.USERNAME, 1);
            if (status != null) Achievements.noteMax(AchievementCatalog.STATUS, 1);
        } else {
            name = user.getDisplayName();
        }
        String email = user.getEmail();
        String displayName = TextUtils.isEmpty(name) ? (email == null ? "?" : email) : name;
        AvatarLoader.bind(findViewById(R.id.avatar), user.getUid(), displayName);
        ((TextView) findViewById(R.id.profile_name)).setText(displayName);
        ((TextView) findViewById(R.id.email_value)).setText(email);
        ((TextView) findViewById(R.id.phone_value)).setText(TextUtils.isEmpty(phone) ? "—" : Phones.display(phone));
        ((TextView) findViewById(R.id.username_value)).setText(TextUtils.isEmpty(username)
                ? getString(R.string.username_none) : "@" + username);
        ((TextView) findViewById(R.id.bio_value)).setText(
                TextUtils.isEmpty(bio) ? getString(R.string.bio_placeholder) : bio);
        ((TextView) findViewById(R.id.status_value)).setText(
                status == null ? getString(R.string.status_placeholder) : status.label());
    }

    /** My mood: an emoji, a few words and how long they stay up. */
    private void editStatus() {
        int pad = dp(this, 24);
        android.widget.LinearLayout content = new android.widget.LinearLayout(this);
        content.setOrientation(android.widget.LinearLayout.VERTICAL);
        content.setPadding(pad, pad / 3, pad, 0);

        android.widget.LinearLayout row = new android.widget.LinearLayout(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        String[] emoji = {status == null ? "" : status.emoji};
        TextView emojiButton = new TextView(this);
        emojiButton.setGravity(android.view.Gravity.CENTER);
        emojiButton.setTextSize(26);
        emojiButton.setBackgroundResource(R.drawable.bg_reaction_option);
        emojiButton.setContentDescription(getString(R.string.status_emoji));
        emojiButton.setText(emoji[0].isEmpty() ? "🙂" : emoji[0]);
        emojiButton.setAlpha(emoji[0].isEmpty() ? 0.4f : 1f); // faded: a suggestion, not chosen yet
        emojiButton.setOnClickListener(v -> {
            com.google.android.material.bottomsheet.BottomSheetDialog sheet =
                    new com.google.android.material.bottomsheet.BottomSheetDialog(this);
            androidx.emoji2.emojipicker.EmojiPickerView picker = new androidx.emoji2.emojipicker.EmojiPickerView(this);
            picker.setLayoutParams(new android.view.ViewGroup.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(this, 380)));
            picker.setOnEmojiPickedListener(item -> {
                sheet.dismiss();
                emoji[0] = item.getEmoji();
                emojiButton.setText(emoji[0]);
                emojiButton.setAlpha(1f);
            });
            sheet.setContentView(picker);
            sheet.show();
        });
        row.addView(emojiButton, new android.widget.LinearLayout.LayoutParams(dp(this, 48), dp(this, 48)));

        TextInputLayout layout = new TextInputLayout(this);
        layout.setHint(getString(R.string.status_hint));
        layout.setCounterEnabled(true);
        layout.setCounterMaxLength(Status.MAX_TEXT);
        TextInputEditText input = new TextInputEditText(layout.getContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(Status.MAX_TEXT)});
        input.setText(status == null ? "" : status.text);
        layout.addView(input);
        android.widget.LinearLayout.LayoutParams inputParams =
                new android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        inputParams.setMarginStart(dp(this, 12));
        row.addView(layout, inputParams);
        content.addView(row);

        // How long it stays: the last choice keeps it until I clear it.
        int[] labels = {R.string.status_for_1h, R.string.status_for_4h, R.string.status_today, R.string.status_keep};
        android.widget.RadioGroup duration = new android.widget.RadioGroup(this);
        int[] ids = new int[labels.length];
        for (int i = 0; i < labels.length; i++) {
            android.widget.RadioButton option = new android.widget.RadioButton(this);
            ids[i] = View.generateViewId();
            option.setId(ids[i]);
            option.setText(labels[i]);
            duration.addView(option);
        }
        duration.check(ids[ids.length - 1]);
        content.addView(duration);

        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.edit_status)
                .setView(content)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, (d, which) -> {
                    String text = input.getText() == null ? "" : input.getText().toString().trim();
                    java.util.Calendar until = java.util.Calendar.getInstance();
                    int choice = duration.getCheckedRadioButtonId();
                    if (choice == ids[0]) {
                        until.add(java.util.Calendar.HOUR_OF_DAY, 1);
                    } else if (choice == ids[1]) {
                        until.add(java.util.Calendar.HOUR_OF_DAY, 4);
                    } else if (choice == ids[2]) {
                        until.set(java.util.Calendar.HOUR_OF_DAY, 23);
                        until.set(java.util.Calendar.MINUTE, 59);
                        until.set(java.util.Calendar.SECOND, 59);
                    } else {
                        until = null;
                    }
                    Status.save(this, user.getUid(), new Status(emoji[0], text, until == null ? null : until.getTime()))
                            .addOnFailureListener(this::showError);
                });
        if (status != null) {
            dialog.setNeutralButton(R.string.status_clear, (d, which) ->
                    Status.save(this, user.getUid(), null).addOnFailureListener(this::showError));
        }
        dialog.show();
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

    private void saveField(String field, String value) {
        Map<String, Object> data = new HashMap<>();
        data.put(field, value);
        db.collection(USERS).document(user.getUid()).set(data, SetOptions.merge())
                .addOnFailureListener(this::showError);
    }

    /** Country, code and number (see {@link PhoneInput}); saved only when valid, empty removes it. */
    private void editPhone() {
        FrameLayout container = new FrameLayout(this);
        int pad = dp(this, 24);
        container.setPadding(pad, pad / 3, pad, 0);
        View view = getLayoutInflater().inflate(R.layout.view_phone_input, container, false);
        container.addView(view);
        PhoneInput input = new PhoneInput(view);
        input.setNumber(phone);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.edit_phone)
                .setView(container)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, null)
                .create();
        Runnable save = () -> {
            String value = input.result();
            if (value == null) return;
            savePhone(value);
            dialog.dismiss();
        };
        input.setOnDone(save);
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> save.run()));
        dialog.show();
    }

    /** The number is stored privately and shown or hidden per Privacy settings. */
    private void savePhone(String value) {
        String oldPhone = phone;
        phone = value;
        ((TextView) findViewById(R.id.phone_value)).setText(TextUtils.isEmpty(value) ? "—" : Phones.display(value));
        Profiles.update(user, (privacy, current) -> value.isEmpty() ? null : value,
                () -> Toast.makeText(this, R.string.error_phone_taken, Toast.LENGTH_LONG).show(),
                error -> {
                    if (error == null) return;
                    phone = oldPhone;
                    showError(error);
                });
    }

    /** Unique, 5–32 of a–z, 0–9 and _; empty removes it. */
    private void editUsername() {
        editField(R.string.edit_username, username, Profiles.USERNAME_MAX + 1,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, true, value -> {
                    String name = value.startsWith("@") ? value.substring(1) : value;
                    if (!name.isEmpty() && !Profiles.isValidUsername(name)) {
                        Toast.makeText(this, R.string.error_username_format, Toast.LENGTH_LONG).show();
                        return;
                    }
                    Profiles.setUsername(user, username, name).addOnFailureListener(e ->
                            Toast.makeText(this, Profiles.isDenied(e) ? R.string.error_username_taken
                                    : R.string.error_username_failed, Toast.LENGTH_LONG).show());
                });
    }

    /** Saves the name in the profile, in Firebase Auth and in every chat's names map. */
    private void saveName(String newName) {
        Map<String, Object> data = new HashMap<>();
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
                                AvatarLoader.remove(this, user.getUid());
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
    public static void uploadAvatar(Context context, FirebaseUser user, Uri uri, Runnable onDone) {
        Context app = context.getApplicationContext();
        MediaRepository.IO.execute(() -> {
            try {
                byte[] bytes = MediaRepository.avatarBytes(app, uri);
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() ->
                        AvatarLoader.upload(app, user.getUid(), bytes, onDone,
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

    /** Restores the theme chosen in Chat Settings; call before the first activity is created. */
    public static void applySavedNightMode(Context context) {
        AppCompatDelegate.setDefaultNightMode(nightMode(context));
    }

    /** One of AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM (default), MODE_NIGHT_NO, MODE_NIGHT_YES. */
    static int nightMode(Context context) {
        return prefs(context).getInt(KEY_NIGHT_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
    }

    static void setNightMode(Context context, int mode) {
        prefs(context).edit().putInt(KEY_NIGHT_MODE, mode).apply();
        AppCompatDelegate.setDefaultNightMode(mode);
    }

    /** The drawer's moon button: switch between light and dark. */
    public static void setNightMode(Context context, boolean enabled) {
        setNightMode(context, enabled ? AppCompatDelegate.MODE_NIGHT_YES : AppCompatDelegate.MODE_NIGHT_NO);
    }

    // ---- Language -------------------------------------------------------------------------

    /** Languages Talkflow is translated into; English is the default. */
    static final String[] LANGUAGES = {"en", "ro"};

    static String language(Context context) {
        return prefs(context).getString(KEY_LANGUAGE, LANGUAGES[0]);
    }

    /**
     * Applies the saved app language at startup. Android 13+ stores the per-app language
     * itself (it can also be changed in Android's settings), so it wins there; older versions
     * get it from our preference. Talkflow stays English until the user picks another language.
     */
    public static void applySavedLanguage(Context context) {
        LocaleListCompat current = AppCompatDelegate.getApplicationLocales();
        if (Build.VERSION.SDK_INT >= 33 && !current.isEmpty()) {
            String tag = supported(current.get(0) == null ? null : current.get(0).getLanguage());
            prefs(context).edit().putString(KEY_LANGUAGE, tag).apply();
            return;
        }
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(language(context)));
    }

    static void setLanguage(Context context, String tag) {
        prefs(context).edit().putString(KEY_LANGUAGE, tag).apply();
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag)); // recreates screens
    }

    private static String supported(@Nullable String tag) {
        for (String language : LANGUAGES) if (language.equals(tag)) return language;
        return LANGUAGES[0];
    }

    /** "English", "Română": each language in its own name. */
    static String languageName(String tag) {
        Locale locale = Locale.forLanguageTag(tag);
        String name = locale.getDisplayLanguage(locale);
        return name.isEmpty() ? tag : name.substring(0, 1).toUpperCase(locale) + name.substring(1);
    }

    /**
     * A context in the app language, for text built outside activities (notifications).
     * On Android 12 and older AppCompat only localizes activities, not the application context.
     */
    public static Context localized(Context context) {
        Configuration config = new Configuration(context.getResources().getConfiguration());
        config.setLocale(Locale.forLanguageTag(language(context)));
        return context.createConfigurationContext(config);
    }

    private void chooseLanguage() {
        String current = language(this);
        String[] names = new String[LANGUAGES.length];
        int checked = 0;
        for (int i = 0; i < LANGUAGES.length; i++) {
            names[i] = languageName(LANGUAGES[i]);
            if (LANGUAGES[i].equals(current)) checked = i;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_language)
                .setSingleChoiceItems(names, checked, (dialog, which) -> {
                    dialog.dismiss();
                    if (!LANGUAGES[which].equals(current)) setLanguage(this, LANGUAGES[which]);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
