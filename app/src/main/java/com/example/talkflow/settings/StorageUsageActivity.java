package com.example.talkflow.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.StatFs;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.media.MediaRepository;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.Locale;

/**
 * Telegram-style Storage usage: the cache size split by category, clearing the checked
 * categories, and the automatic limits that {@link StorageCache#trim} applies.
 */
public class StorageUsageActivity extends BaseActivity {

    private static final String PREFS = "data_storage";
    private static final String KEY_KEEP_DAYS = "keep_media_days";
    private static final String KEY_MAX_MB = "max_cache_mb";
    /** "Keep media" choices in days; 0 = forever (the default). */
    private static final int[] KEEP_DAYS = {3, 7, 30, 0};
    private static final int[] KEEP_LABELS = {R.string.storage_keep_3_days, R.string.storage_keep_week,
            R.string.storage_keep_month, R.string.storage_keep_forever};
    /** "Maximum cache size" choices in MB; 0 = no limit. */
    private static final int[] MAX_MB = {500, 1000, 5000, 0};
    private static final int DEFAULT_MAX_MB = 1000;

    private static final int[] CATEGORY_NAMES = {R.string.storage_cat_photos, R.string.storage_cat_video_notes,
            R.string.storage_cat_voice, R.string.storage_cat_files, R.string.storage_cat_avatars,
            R.string.storage_cat_other};
    private static final int[] CATEGORY_COLORS = {R.color.tf_storage_photos, R.color.tf_storage_video_notes,
            R.color.tf_storage_voice, R.color.tf_storage_files, R.color.tf_storage_avatars,
            R.color.tf_storage_other};

    private final long[] sizes = new long[StorageCache.COUNT];
    private final boolean[] checked = new boolean[StorageCache.COUNT];
    private final View[] rows = new View[StorageCache.COUNT];
    private int[] colors;
    private boolean scanning;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_storage_usage);
        setupEdgeToEdge(findViewById(R.id.app_bar), findViewById(R.id.scroll), true);
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        colors = new int[StorageCache.COUNT];
        ViewGroup list = findViewById(R.id.categories);
        LayoutInflater inflater = LayoutInflater.from(this);
        for (int i = 0; i < StorageCache.COUNT; i++) {
            colors[i] = ContextCompat.getColor(this, CATEGORY_COLORS[i]);
            checked[i] = true;
            View row = inflater.inflate(R.layout.item_storage_category, list, false);
            row.findViewById(R.id.dot).setBackgroundTintList(android.content.res.ColorStateList.valueOf(colors[i]));
            ((TextView) row.findViewById(R.id.label)).setText(CATEGORY_NAMES[i]);
            int category = i;
            row.setOnClickListener(v -> {
                checked[category] = !checked[category];
                bindCategories();
            });
            rows[i] = row;
            list.addView(row);
        }
        findViewById(R.id.clear).setOnClickListener(v -> confirmClear());
        findViewById(R.id.row_keep_media).setOnClickListener(v -> chooseKeepMedia());
        findViewById(R.id.row_max_size).setOnClickListener(v -> chooseMaxSize());
        bindLimits();
        rescan(false);
    }

    /** Recomputes the sizes in the background, after trimming to the limits if asked. */
    private void rescan(boolean trimFirst) {
        scanning = true;
        bindCategories();
        Context app = getApplicationContext();
        MediaRepository.IO.execute(() -> {
            if (trimFirst) StorageCache.trim(app);
            long[] result = StorageCache.scan(app);
            StatFs stat = new StatFs(app.getFilesDir().getAbsolutePath());
            long device = stat.getTotalBytes();
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                System.arraycopy(result, 0, sizes, 0, sizes.length);
                scanning = false;
                long total = total(false);
                ((TextView) findViewById(R.id.total)).setText(MediaRepository.formatSize(total));
                String share = device > 0
                        ? String.format(Locale.getDefault(), "%.1f%%", total * 100.0 / device) : "0%";
                ((TextView) findViewById(R.id.total_hint)).setText(getString(R.string.storage_total_hint, share));
                ((StorageBarView) findViewById(R.id.bar)).setSegments(sizes, colors);
                bindCategories();
            });
        });
    }

    private void bindCategories() {
        for (int i = 0; i < StorageCache.COUNT; i++) {
            View row = rows[i];
            boolean empty = !scanning && sizes[i] == 0;
            row.setEnabled(!scanning && !empty);
            row.setAlpha(empty ? 0.5f : 1f);
            ((MaterialCheckBox) row.findViewById(R.id.check)).setChecked(checked[i] && !empty);
            ((TextView) row.findViewById(R.id.size)).setText(scanning ? "…" : MediaRepository.formatSize(sizes[i]));
        }
        long selected = total(true);
        MaterialButton clear = findViewById(R.id.clear);
        clear.setEnabled(!scanning && selected > 0);
        clear.setText(selected > 0 ? getString(R.string.storage_clear_button, MediaRepository.formatSize(selected))
                : getString(R.string.storage_clear_button_empty));
    }

    private long total(boolean onlyChecked) {
        long total = 0;
        for (int i = 0; i < sizes.length; i++) {
            if (!onlyChecked || checked[i]) total += sizes[i];
        }
        return total;
    }

    private void confirmClear() {
        long selected = total(true);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.storage_clear_title)
                .setMessage(getString(R.string.storage_clear_message, MediaRepository.formatSize(selected)))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.storage_clear, (d, w) -> {
                    scanning = true;
                    bindCategories();
                    StorageCache.clear(this, checked.clone(), () -> {
                        Toast.makeText(this, R.string.storage_cleared, Toast.LENGTH_SHORT).show();
                        if (!isDestroyed()) rescan(false);
                    });
                })
                .show();
    }

    // ---- Limits ---------------------------------------------------------------------------

    private void bindLimits() {
        ((TextView) findViewById(R.id.keep_media_value)).setText(KEEP_LABELS[indexOf(KEEP_DAYS, keepDays(this))]);
        ((TextView) findViewById(R.id.max_size_value)).setText(maxSizeLabel(maxMb(this)));
    }

    private void chooseKeepMedia() {
        String[] labels = new String[KEEP_DAYS.length];
        for (int i = 0; i < labels.length; i++) labels[i] = getString(KEEP_LABELS[i]);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.storage_keep_media)
                .setSingleChoiceItems(labels, indexOf(KEEP_DAYS, keepDays(this)), (dialog, which) -> {
                    dialog.dismiss();
                    prefs(this).edit().putInt(KEY_KEEP_DAYS, KEEP_DAYS[which]).apply();
                    bindLimits();
                    rescan(true);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void chooseMaxSize() {
        String[] labels = new String[MAX_MB.length];
        for (int i = 0; i < labels.length; i++) labels[i] = maxSizeLabel(MAX_MB[i]);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.storage_max_size)
                .setSingleChoiceItems(labels, indexOf(MAX_MB, maxMb(this)), (dialog, which) -> {
                    dialog.dismiss();
                    prefs(this).edit().putInt(KEY_MAX_MB, MAX_MB[which]).apply();
                    bindLimits();
                    rescan(true);
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private String maxSizeLabel(int mb) {
        if (mb == 0) return getString(R.string.storage_no_limit);
        return mb >= 1000 ? (mb / 1000) + " GB" : mb + " MB";
    }

    private static int indexOf(int[] values, int value) {
        for (int i = 0; i < values.length; i++) {
            if (values[i] == value) return i;
        }
        return values.length - 1;
    }

    private static int keepDays(Context context) {
        return prefs(context).getInt(KEY_KEEP_DAYS, 0);
    }

    private static int maxMb(Context context) {
        return prefs(context).getInt(KEY_MAX_MB, DEFAULT_MAX_MB);
    }

    /** How long unused media stays on the device; 0 = forever. */
    static long keepMediaMs(Context context) {
        return keepDays(context) * 24L * 60 * 60 * 1000;
    }

    /** The largest the media cache may grow; 0 = no limit. */
    static long maxCacheBytes(Context context) {
        return maxMb(context) * 1_000_000L;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
