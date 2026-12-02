package com.example.talkflow.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.widget.GridLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.content.ContextCompat;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

/** WhatsApp-style Chat Settings: theme, wallpaper, message text size and "Enter key sends". */
public class ChatSettingsActivity extends BaseActivity {

    private static final String PREFS = "talkflow_chat";
    private static final String KEY_WALLPAPER = "wallpaper";
    private static final String KEY_TEXT_SIZE = "text_size";
    private static final String KEY_ENTER_SENDS = "enter_sends";

    private static final int[] THEME_MODES = {
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
            AppCompatDelegate.MODE_NIGHT_NO,
            AppCompatDelegate.MODE_NIGHT_YES};
    private static final int[] THEME_NAMES = {R.string.theme_system, R.string.theme_light, R.string.theme_dark};

    /** Chat backgrounds as {light, dark} pairs; the first one is the default. */
    private static final int[][] WALLPAPERS = {
            {0xFFEFEAE2, 0xFF0B141A},
            {0xFFDCE7F0, 0xFF101A23},
            {0xFFD9F2E6, 0xFF0C1A15},
            {0xFFE6E0F3, 0xFF15121F},
            {0xFFF3E9D2, 0xFF1A160E},
            {0xFFE5E7EA, 0xFF111416}};
    private static final int[] WALLPAPER_NAMES = {R.string.wallpaper_default, R.string.wallpaper_blue,
            R.string.wallpaper_mint, R.string.wallpaper_lavender, R.string.wallpaper_sand, R.string.wallpaper_grey};

    private static final int[] TEXT_SIZES_SP = {14, 16, 19};
    private static final int[] TEXT_SIZE_NAMES = {R.string.text_size_small, R.string.text_size_medium,
            R.string.text_size_large};
    private static final int DEFAULT_TEXT_SIZE = 1;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_chat_settings);
        setupEdgeToEdge(findViewById(R.id.app_bar), findViewById(R.id.scroll), true);
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        findViewById(R.id.row_theme).setOnClickListener(v -> chooseTheme());
        findViewById(R.id.row_wallpaper).setOnClickListener(v -> chooseWallpaper());
        findViewById(R.id.row_text_size).setOnClickListener(v -> chooseTextSize());

        MaterialSwitch enterSends = findViewById(R.id.switch_enter_sends);
        enterSends.setChecked(enterSends(this));
        enterSends.setOnCheckedChangeListener((button, checked) ->
                prefs(this).edit().putBoolean(KEY_ENTER_SENDS, checked).apply());
        findViewById(R.id.row_enter_sends).setOnClickListener(v -> enterSends.toggle());
        bindValues();
    }

    private void bindValues() {
        ((TextView) findViewById(R.id.theme_value)).setText(THEME_NAMES[themeIndex()]);
        ((TextView) findViewById(R.id.wallpaper_value)).setText(WALLPAPER_NAMES[wallpaperIndex(this)]);
        findViewById(R.id.wallpaper_swatch).setBackground(swatch(wallpaperColor(this, isNightMode())));
        ((TextView) findViewById(R.id.text_size_value)).setText(TEXT_SIZE_NAMES[textSizeIndex(this)]);
    }

    private int themeIndex() {
        int mode = SettingsActivity.nightMode(this);
        for (int i = 0; i < THEME_MODES.length; i++) if (THEME_MODES[i] == mode) return i;
        return 0;
    }

    private void chooseTheme() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.chat_theme)
                .setSingleChoiceItems(names(THEME_NAMES), themeIndex(), (dialog, which) -> {
                    dialog.dismiss();
                    SettingsActivity.setNightMode(this, THEME_MODES[which]); // recreates screens
                    bindValues();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void chooseTextSize() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.chat_text_size)
                .setSingleChoiceItems(names(TEXT_SIZE_NAMES), textSizeIndex(this), (dialog, which) -> {
                    dialog.dismiss();
                    prefs(this).edit().putInt(KEY_TEXT_SIZE, which).apply();
                    bindValues();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** A grid of color circles; the current one has an accent ring. */
    private void chooseWallpaper() {
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(3);
        int pad = dp(this, 20);
        grid.setPadding(pad, pad / 2, pad, 0);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.chat_wallpaper)
                .setView(grid)
                .setNegativeButton(R.string.cancel, null)
                .create();
        boolean night = isNightMode();
        int current = wallpaperIndex(this);
        int size = dp(this, 64);
        int margin = dp(this, 10);
        for (int i = 0; i < WALLPAPERS.length; i++) {
            View option = new View(this);
            GradientDrawable circle = swatch(WALLPAPERS[i][night ? 1 : 0]);
            if (i == current) circle.setStroke(dp(this, 3), ContextCompat.getColor(this, R.color.tf_primary));
            option.setBackground(circle);
            option.setContentDescription(getString(WALLPAPER_NAMES[i]));
            GridLayout.LayoutParams params = new GridLayout.LayoutParams();
            params.width = size;
            params.height = size;
            params.setMargins(margin, margin, margin, margin);
            int index = i;
            option.setOnClickListener(v -> {
                prefs(this).edit().putInt(KEY_WALLPAPER, index).apply();
                bindValues();
                dialog.dismiss();
            });
            grid.addView(option, params);
        }
        dialog.show();
    }

    private GradientDrawable swatch(int color) {
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(color);
        circle.setStroke(dp(this, 1), ContextCompat.getColor(this, R.color.tf_divider));
        return circle;
    }

    private String[] names(int[] ids) {
        String[] names = new String[ids.length];
        for (int i = 0; i < ids.length; i++) names[i] = getString(ids[i]);
        return names;
    }

    // ---- Preferences read by the chat screen ----------------------------------------------

    private static int wallpaperIndex(Context context) {
        int index = prefs(context).getInt(KEY_WALLPAPER, 0);
        return index >= 0 && index < WALLPAPERS.length ? index : 0;
    }

    public static int wallpaperColor(Context context, boolean night) {
        return WALLPAPERS[wallpaperIndex(context)][night ? 1 : 0];
    }

    private static int textSizeIndex(Context context) {
        int index = prefs(context).getInt(KEY_TEXT_SIZE, DEFAULT_TEXT_SIZE);
        return index >= 0 && index < TEXT_SIZES_SP.length ? index : DEFAULT_TEXT_SIZE;
    }

    /** Message and input text size in sp. */
    public static int textSizeSp(Context context) {
        return TEXT_SIZES_SP[textSizeIndex(context)];
    }

    public static boolean enterSends(Context context) {
        return prefs(context).getBoolean(KEY_ENTER_SENDS, false);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
