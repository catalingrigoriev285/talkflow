package com.example.talkflow.chat;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.widget.ImageView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.media.MediaRepository;

import com.google.firebase.firestore.CollectionReference;
import com.google.firebase.firestore.FirebaseFirestore;

/** Full-screen photo from a chat (or any other media collection). Tap anywhere to close. */
public class ImageViewerActivity extends AppCompatActivity {

    static final String EXTRA_CHAT_ID = "chat_id";
    static final String EXTRA_MEDIA_ID = "media_id";
    /** Path of the media collection, for photos that aren't in a chat. */
    private static final String EXTRA_MEDIA_PATH = "media_path";

    /** Opens a photo stored in {@code media} (a feed post's, for example). */
    public static void open(Context context, CollectionReference media, String mediaId) {
        context.startActivity(new Intent(context, ImageViewerActivity.class)
                .putExtra(EXTRA_MEDIA_PATH, media.getPath())
                .putExtra(EXTRA_MEDIA_ID, mediaId));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String chatId = getIntent().getStringExtra(EXTRA_CHAT_ID);
        String mediaId = getIntent().getStringExtra(EXTRA_MEDIA_ID);
        String path = getIntent().getStringExtra(EXTRA_MEDIA_PATH);
        if (path == null && chatId != null) {
            path = BaseActivity.CHATS + "/" + chatId + "/" + MediaRepository.MEDIA;
        }
        if (path == null || mediaId == null) {
            finish();
            return;
        }
        WindowCompat.enableEdgeToEdge(getWindow());
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        controller.setAppearanceLightStatusBars(false);
        controller.setAppearanceLightNavigationBars(false);

        ImageView image = new ImageView(this);
        image.setBackgroundColor(Color.BLACK);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription(getString(R.string.photo));
        image.setOnClickListener(v -> finish());
        setContentView(image);

        CollectionReference media = FirebaseFirestore.getInstance().collection(path);
        MediaRepository.loadBitmap(this, media, mediaId, 2048, bitmap -> {
            if (bitmap == null) {
                Toast.makeText(this, R.string.error_image, Toast.LENGTH_LONG).show();
                finish();
            } else {
                image.setImageBitmap(bitmap);
            }
        });
    }
}
