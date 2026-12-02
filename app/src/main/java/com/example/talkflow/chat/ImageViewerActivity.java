package com.example.talkflow.chat;

import android.graphics.Color;
import android.os.Bundle;
import android.widget.ImageView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.example.talkflow.R;
import com.example.talkflow.media.MediaRepository;

/** Full-screen photo from a chat. Tap anywhere to close. */
public class ImageViewerActivity extends AppCompatActivity {

    static final String EXTRA_CHAT_ID = "chat_id";
    static final String EXTRA_MEDIA_ID = "media_id";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String chatId = getIntent().getStringExtra(EXTRA_CHAT_ID);
        String mediaId = getIntent().getStringExtra(EXTRA_MEDIA_ID);
        if (chatId == null || mediaId == null) {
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

        MediaRepository.loadBitmap(this, chatId, mediaId, 2048, bitmap -> {
            if (bitmap == null) {
                Toast.makeText(this, R.string.error_image, Toast.LENGTH_LONG).show();
                finish();
            } else {
                image.setImageBitmap(bitmap);
            }
        });
    }
}
