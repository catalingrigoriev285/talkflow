package com.example.talkflow.settings;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.os.Bundle;
import android.widget.TextView;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.media.MediaRepository;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

/**
 * Data and Storage, like Telegram's: how much space Talkflow uses (opening Storage usage),
 * the local message database, and which media downloads automatically on mobile data / Wi-Fi.
 */
public class DataStorageActivity extends BaseActivity {

    private static final String PREFS = "data_storage";
    private static final String KEY_PHOTOS_MOBILE = "auto_photos_mobile";
    private static final String KEY_PHOTOS_WIFI = "auto_photos_wifi";
    private static final String KEY_VIDEO_MOBILE = "auto_video_mobile";
    private static final String KEY_VIDEO_WIFI = "auto_video_wifi";

    private long databaseBytes;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_data_storage);
        setupEdgeToEdge(findViewById(R.id.app_bar), findViewById(R.id.scroll), true);
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        findViewById(R.id.row_storage_usage).setOnClickListener(v ->
                startActivity(new Intent(this, StorageUsageActivity.class)));
        findViewById(R.id.row_database).setOnClickListener(v -> confirmClearDatabase());

        bindSwitch(R.id.row_auto_photos_mobile, R.id.switch_auto_photos_mobile, KEY_PHOTOS_MOBILE);
        bindSwitch(R.id.row_auto_video_mobile, R.id.switch_auto_video_mobile, KEY_VIDEO_MOBILE);
        bindSwitch(R.id.row_auto_photos_wifi, R.id.switch_auto_photos_wifi, KEY_PHOTOS_WIFI);
        bindSwitch(R.id.row_auto_video_wifi, R.id.switch_auto_video_wifi, KEY_VIDEO_WIFI);
    }

    @Override
    protected void onStart() {
        super.onStart();
        // Sizes may have changed in Storage usage.
        Context app = getApplicationContext();
        MediaRepository.IO.execute(() -> {
            long total = 0;
            for (long size : StorageCache.scan(app)) total += size;
            long database = StorageCache.databaseSize(app);
            long cache = total;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                databaseBytes = database;
                ((TextView) findViewById(R.id.storage_usage_value)).setText(MediaRepository.formatSize(cache));
                ((TextView) findViewById(R.id.storage_database_value)).setText(MediaRepository.formatSize(database));
            });
        });
    }

    private void bindSwitch(int rowId, int switchId, String key) {
        MaterialSwitch toggle = findViewById(switchId);
        toggle.setChecked(prefs(this).getBoolean(key, true));
        toggle.setOnCheckedChangeListener((button, checked) -> prefs(this).edit().putBoolean(key, checked).apply());
        findViewById(rowId).setOnClickListener(v -> toggle.toggle());
    }

    private void confirmClearDatabase() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.storage_db_clear_title)
                .setMessage(getString(R.string.storage_db_clear_message, MediaRepository.formatSize(databaseBytes)))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.storage_db_clear, (d, w) -> StorageCache.clearDatabase(this))
                .show();
    }

    /**
     * Whether media of {@code kind} (MediaRepository.KIND_PHOTO or KIND_VIDEO_NOTE) downloads
     * by itself on the current network. Metered networks count as mobile data.
     */
    public static boolean autoDownload(Context context, String kind) {
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        boolean mobile = cm == null || cm.isActiveNetworkMetered();
        boolean photo = MediaRepository.KIND_PHOTO.equals(kind);
        String key = photo ? (mobile ? KEY_PHOTOS_MOBILE : KEY_PHOTOS_WIFI)
                : (mobile ? KEY_VIDEO_MOBILE : KEY_VIDEO_WIFI);
        return prefs(context).getBoolean(key, true);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
