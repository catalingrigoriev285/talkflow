package com.example.talkflow.gifts;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The gifts that can be sent. They live in the app, not in Firestore: a message only carries
 * the id, so a gift added later shows as a plain present on phones that don't know it yet.
 * The emoji are old ones on purpose (Android 7 can draw them).
 */
public final class GiftCatalog {

    public static final int FLOWERS = 0;
    public static final int SWEETS = 1;
    public static final int PARTY = 2;
    public static final int PRECIOUS = 3;

    /** Section titles, by category. */
    static final int[] CATEGORY_NAMES = {R.string.gift_category_flowers, R.string.gift_category_sweets,
            R.string.gift_category_party, R.string.gift_category_precious};

    public static final class Gift {
        public final String id;
        public final String emoji;
        /** In coins. */
        public final int price;
        public final int category;
        @StringRes
        public final int nameRes;
        final int colorStart;
        final int colorEnd;

        Gift(String id, String emoji, int price, int category, @StringRes int nameRes, int colorStart, int colorEnd) {
            this.id = id;
            this.emoji = emoji;
            this.price = price;
            this.category = category;
            this.nameRes = nameRes;
            this.colorStart = colorStart;
            this.colorEnd = colorEnd;
        }
    }

    private static final int[] PINK = {0xFFF06292, 0xFFD81B60};
    private static final int[] GREEN = {0xFF66BB6A, 0xFF2E7D32};
    private static final int[] ORANGE = {0xFFFFB74D, 0xFFEF6C00};
    private static final int[] BROWN = {0xFFA1887F, 0xFF5D4037};
    private static final int[] BLUE = {0xFF4FC3F7, 0xFF1976D2};
    private static final int[] PURPLE = {0xFFBA68C8, 0xFF6A1B9A};
    private static final int[] RED = {0xFFEF5350, 0xFFB71C1C};
    private static final int[] GOLD = {0xFFFFCA28, 0xFFF57F17};
    private static final int[] NIGHT = {0xFF5C6BC0, 0xFF1A237E};
    private static final int[] TEAL = {0xFF4DD0E1, 0xFF00838F};

    private static final List<Gift> ALL = Collections.unmodifiableList(Arrays.asList(
            gift("tulip", "🌷", 10, FLOWERS, R.string.gift_tulip, PINK),
            gift("sunflower", "🌻", 10, FLOWERS, R.string.gift_sunflower, GREEN),
            gift("rose", "🌹", 15, FLOWERS, R.string.gift_rose, RED),
            gift("blossom", "🌸", 20, FLOWERS, R.string.gift_blossom, PURPLE),
            gift("bouquet", "💐", 40, FLOWERS, R.string.gift_bouquet, TEAL),

            gift("lollipop", "🍭", 10, SWEETS, R.string.gift_lollipop, PINK),
            gift("chocolate", "🍫", 15, SWEETS, R.string.gift_chocolate, BROWN),
            gift("donut", "🍩", 15, SWEETS, R.string.gift_donut, ORANGE),
            gift("cake", "🎂", 35, SWEETS, R.string.gift_cake, PURPLE),
            gift("champagne", "🍾", 50, SWEETS, R.string.gift_champagne, GREEN),

            gift("balloon", "🎈", 10, PARTY, R.string.gift_balloon, BLUE),
            gift("party", "🎉", 20, PARTY, R.string.gift_party, ORANGE),
            gift("present", "🎁", 25, PARTY, R.string.gift_present, RED),
            gift("teddy", "🐻", 45, PARTY, R.string.gift_teddy, BROWN),
            gift("trophy", "🏆", 60, PARTY, R.string.gift_trophy, BLUE),

            gift("star", "⭐", 75, PRECIOUS, R.string.gift_star, NIGHT),
            gift("rocket", "🚀", 100, PRECIOUS, R.string.gift_rocket, NIGHT),
            gift("ring", "💍", 150, PRECIOUS, R.string.gift_ring, TEAL),
            gift("crown", "👑", 200, PRECIOUS, R.string.gift_crown, PURPLE),
            gift("diamond", "💎", 250, PRECIOUS, R.string.gift_diamond, GOLD)));

    private GiftCatalog() {
    }

    private static Gift gift(String id, String emoji, int price, int category, @StringRes int nameRes, int[] colors) {
        return new Gift(id, emoji, price, category, nameRes, colors[0], colors[1]);
    }

    /** Every gift, grouped by category and cheapest first inside each. */
    static List<Gift> all() {
        return ALL;
    }

    /** The gift with this id; one this version doesn't know is shown as a plain present. */
    public static Gift find(@Nullable String id) {
        for (Gift gift : ALL) {
            if (gift.id.equals(id)) return gift;
        }
        return new Gift(id == null ? "" : id, "🎁", 0, PARTY, R.string.gift_unknown, BLUE[0], BLUE[1]);
    }

    /** The gift's two colours as a rounded card. */
    public static Drawable background(Context context, Gift gift, int radiusDp) {
        GradientDrawable card = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{gift.colorStart, gift.colorEnd});
        card.setCornerRadius(BaseActivity.dp(context, radiusDp));
        return card;
    }
}
