package com.example.talkflow.auth;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Patterns;
import android.view.View;
import android.widget.ImageView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.chat.ChatListActivity;
import com.example.talkflow.profile.PhoneInput;
import com.example.talkflow.profile.Profiles;
import com.example.talkflow.settings.SettingsActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthWeakPasswordException;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.UserProfileChangeRequest;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.SetOptions;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class RegisterActivity extends BaseActivity {

    private static final int MIN_PASSWORD_LENGTH = 6;

    private View registerButton;
    private PhoneInput phoneInput;
    @Nullable
    private Uri photoUri;

    private final ActivityResultLauncher<PickVisualMediaRequest> pickPhoto =
            registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
                if (uri == null) return;
                photoUri = uri;
                ImageView preview = findViewById(R.id.avatar_preview);
                preview.setImageURI(uri);
                preview.setVisibility(View.VISIBLE);
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_register);
        setupEdgeToEdge(findViewById(R.id.toolbar), findViewById(R.id.bottom_bar), true);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());
        findViewById(R.id.log_in_link).setOnClickListener(v -> finish());
        findViewById(R.id.avatar_picker).setOnClickListener(v -> pickPhoto.launch(
                new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                        .build()));
        phoneInput = new PhoneInput(findViewById(R.id.phone_input_view));
        registerButton = findViewById(R.id.register_button);
        registerButton.setOnClickListener(v -> attemptRegister());
    }

    private void attemptRegister() {
        boolean valid = requireField(R.id.first_name_layout, R.id.first_name_input);

        TextInputLayout emailLayout = findViewById(R.id.email_layout);
        String email = text(R.id.email_input).toLowerCase(Locale.ROOT);
        boolean emailOk = Patterns.EMAIL_ADDRESS.matcher(email).matches();
        emailLayout.setError(emailOk ? null : getString(R.string.error_invalid_email));
        valid &= emailOk;

        TextInputLayout passwordLayout = findViewById(R.id.password_layout);
        TextInputLayout confirmLayout = findViewById(R.id.confirm_password_layout);
        String password = text(R.id.password_input);
        String confirm = text(R.id.confirm_password_input);
        if (password.length() < MIN_PASSWORD_LENGTH) {
            passwordLayout.setError(getString(R.string.error_password_short));
            valid = false;
        } else {
            passwordLayout.setError(null);
        }
        if (!password.equals(confirm)) {
            confirmLayout.setError(getString(R.string.error_password_mismatch));
            valid = false;
        } else {
            confirmLayout.setError(null);
        }
        if (!valid) return;

        TextInputLayout usernameLayout = findViewById(R.id.username_layout);
        String username = text(R.id.username_input);
        if (username.startsWith("@")) username = username.substring(1);
        boolean usernameOk = username.isEmpty() || Profiles.isValidUsername(username);
        usernameLayout.setError(usernameOk ? null : getString(R.string.error_username_format));
        if (!usernameOk) return;

        // Optional, but if given it must be a valid number ("" when left empty).
        String phone = phoneInput.result();
        if (phone == null) return;

        String name = (text(R.id.first_name_input) + " " + text(R.id.last_name_input)).trim();
        String chosenUsername = username;

        registerButton.setEnabled(false);
        FirebaseAuth.getInstance().createUserWithEmailAndPassword(email, password)
                .addOnSuccessListener(result -> saveProfile(result.getUser(), name, phone, chosenUsername))
                .addOnFailureListener(e -> {
                    registerButton.setEnabled(true);
                    TextInputLayout target = e instanceof FirebaseAuthWeakPasswordException
                            ? passwordLayout : emailLayout;
                    target.setError(authErrorMessage(this, e));
                });
    }

    /**
     * Stores the public profile (email hidden by default, see {@link Profiles}), the search
     * lookups and, if one was chosen, the username.
     */
    private void saveProfile(FirebaseUser user, String name, String phone, String username) {
        user.updateProfile(new UserProfileChangeRequest.Builder().setDisplayName(name).build());
        if (photoUri != null) SettingsActivity.uploadAvatar(this, user, photoUri, () -> { });
        Context app = getApplicationContext();
        Profiles.apply(user, new Profiles.Privacy(), phone.isEmpty() ? null : phone, null,
                () -> Toast.makeText(app, R.string.error_phone_taken, Toast.LENGTH_LONG).show());
        if (!username.isEmpty()) {
            Profiles.setUsername(user, null, username).addOnFailureListener(e ->
                    Toast.makeText(app, Profiles.isDenied(e) ? R.string.error_username_taken_later
                            : R.string.error_username_failed, Toast.LENGTH_LONG).show());
        }

        Map<String, Object> profile = new HashMap<>();
        profile.put("name", name);
        profile.put("createdAt", FieldValue.serverTimestamp());
        // Merge: the profile photo upload may already have written photoVersion.
        FirebaseFirestore.getInstance().collection(USERS).document(user.getUid())
                .set(profile, SetOptions.merge())
                .addOnSuccessListener(v -> openClearingTask(ChatListActivity.class))
                .addOnFailureListener(e -> {
                    // The account exists now, so stay signed in; the chat list retries the
                    // profile and shows the error if it still fails.
                    Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show();
                    openClearingTask(ChatListActivity.class);
                });
    }

    private boolean requireField(int layoutId, int inputId) {
        TextInputLayout layout = findViewById(layoutId);
        boolean ok = !TextUtils.isEmpty(text(inputId));
        layout.setError(ok ? null : getString(R.string.error_required));
        return ok;
    }

    private String text(int inputId) {
        TextInputEditText input = findViewById(inputId);
        return input.getText() == null ? "" : input.getText().toString().trim();
    }
}
