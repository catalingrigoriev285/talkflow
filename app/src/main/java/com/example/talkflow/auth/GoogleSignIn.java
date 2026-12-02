package com.example.talkflow.auth;

import android.content.Context;
import android.os.CancellationSignal;
import android.util.Log;
import android.view.View;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.credentials.ClearCredentialStateRequest;
import androidx.credentials.Credential;
import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.CustomCredential;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.exceptions.ClearCredentialException;
import androidx.credentials.exceptions.GetCredentialCancellationException;
import androidx.credentials.exceptions.GetCredentialException;
import androidx.credentials.exceptions.NoCredentialException;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.BuildConfig;
import com.example.talkflow.R;
import com.example.talkflow.chat.ChatListActivity;

import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.GoogleAuthProvider;

/**
 * "Continue with Google": Credential Manager shows the Google account picker and returns an ID
 * token, which signs in to Firebase Auth. A first sign-in creates the account; its profile
 * (name, privacy defaults, email lookup) is then filled in by {@link BaseActivity#ensureProfile}
 * when the chat list opens, as for any account without one.
 *
 * <p>The web OAuth client id ({@code BuildConfig.GOOGLE_WEB_CLIENT_ID}) is read from
 * {@code google-services.json} at build time (see app/build.gradle.kts). It is empty until Google
 * sign-in is enabled in the Firebase console and the file is downloaded again; until then the
 * Google buttons are hidden.
 */
public final class GoogleSignIn {

    private static final String TAG = "GoogleSignIn";

    private GoogleSignIn() {
    }

    /**
     * Wires the Google button, or hides it and its "or" divider when this build has no web
     * client id.
     */
    static void bind(BaseActivity activity, View button, View divider) {
        if (BuildConfig.GOOGLE_WEB_CLIENT_ID.isEmpty()) {
            button.setVisibility(View.GONE);
            divider.setVisibility(View.GONE);
            return;
        }
        button.setOnClickListener(v -> start(activity, v));
    }

    /** Runs the whole flow from a button tap; the button stays disabled while it is in progress. */
    private static void start(BaseActivity activity, View button) {
        button.setEnabled(false);
        GetCredentialRequest request = new GetCredentialRequest.Builder()
                .addCredentialOption(new GetSignInWithGoogleOption.Builder(
                        BuildConfig.GOOGLE_WEB_CLIENT_ID).build())
                .build();
        CredentialManager.create(activity).getCredentialAsync(activity, request,
                new CancellationSignal(), ContextCompat.getMainExecutor(activity),
                new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                    @Override
                    public void onResult(GetCredentialResponse response) {
                        String idToken = idTokenOf(response.getCredential());
                        if (idToken == null) {
                            fail(activity, button, activity.getString(R.string.error_generic, ""));
                        } else {
                            signInToFirebase(activity, button, idToken);
                        }
                    }

                    @Override
                    public void onError(GetCredentialException e) {
                        Log.w(TAG, "Credential Manager: " + e.getClass().getSimpleName() + ": " + e.getMessage(), e);
                        // A wrong or missing SHA-1 in Firebase also arrives as a "cancellation"
                        // ("[16] Account reauth failed"), so only a plain cancel stays silent.
                        String message = String.valueOf(e.getMessage());
                        if (e instanceof GetCredentialCancellationException && !message.contains("[16]")) {
                            button.setEnabled(true);
                        } else if (e instanceof NoCredentialException) {
                            fail(activity, button, activity.getString(R.string.error_no_google_account));
                        } else {
                            fail(activity, button, activity.getString(R.string.error_generic,
                                    e.getLocalizedMessage()));
                        }
                    }
                });
    }

    private static String idTokenOf(Credential credential) {
        if (!(credential instanceof CustomCredential)
                || !GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL.equals(credential.getType())) {
            return null;
        }
        try {
            return GoogleIdTokenCredential.createFrom(credential.getData()).getIdToken();
        } catch (Exception e) { // GoogleIdTokenParsingException
            return null;
        }
    }

    private static void signInToFirebase(BaseActivity activity, View button, String idToken) {
        FirebaseAuth.getInstance()
                .signInWithCredential(GoogleAuthProvider.getCredential(idToken, null))
                .addOnSuccessListener(result -> {
                    if (!activity.isDestroyed()) activity.openClearingTask(ChatListActivity.class);
                })
                .addOnFailureListener(e -> {
                    Log.w(TAG, "Firebase sign-in with Google failed", e);
                    fail(activity, button, BaseActivity.authErrorMessage(activity, e));
                });
    }

    private static void fail(BaseActivity activity, View button, String message) {
        if (activity.isDestroyed()) return;
        button.setEnabled(true);
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
    }

    /** Forgets the last Google account choice; called on logout. */
    public static void clearState(Context context) {
        CredentialManager.create(context).clearCredentialStateAsync(new ClearCredentialStateRequest(),
                new CancellationSignal(), ContextCompat.getMainExecutor(context),
                new CredentialManagerCallback<Void, ClearCredentialException>() {
                    @Override
                    public void onResult(Void result) {
                    }

                    @Override
                    public void onError(ClearCredentialException e) {
                        // Nothing to undo: the Firebase sign-out has happened either way.
                    }
                });
    }
}
