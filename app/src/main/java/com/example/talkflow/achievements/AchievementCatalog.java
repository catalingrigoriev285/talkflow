package com.example.talkflow.achievements;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;

import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The achievements that can be unlocked. Like the gifts they live in the app: Firestore only
 * holds the ids, and an id this version doesn't know is ignored. Each one watches a counter
 * ({@link #key}) and unlocks when it reaches {@link Achievement#goal}; counted ones come as
 * bronze, silver and gold, each its own collectible. The emoji are old ones on purpose
 * (Android 7 can draw them).
 */
public final class AchievementCatalog {

    // Counters, as stored in private/{uid}.achievements.counts.
    public static final String MESSAGES = "messages";
    public static final String REACTIONS = "reactions";
    public static final String VOICE = "voice";
    public static final String VIDEO_NOTE = "videoNote";
    public static final String PEOPLE = "people";
    public static final String STREAK = "streak";
    public static final String SHAKE = "shake";
    public static final String GIFTS_SENT = "giftsSent";
    public static final String GIFTS_RECEIVED = "giftsReceived";
    public static final String STORIES = "stories";
    public static final String STORY_REPLY = "storyReply";
    public static final String CALLS = "calls";
    public static final String VIDEO_CALL = "videoCall";
    public static final String PHOTO = "photo";
    public static final String USERNAME = "username";
    public static final String STATUS = "status";

    static final int CHAT = 0;
    static final int PEOPLE_CATEGORY = 1;
    static final int GIFTS = 2;
    static final int CALLS_CATEGORY = 3;
    static final int PROFILE = 4;

    /** Section titles, by category. */
    static final int[] CATEGORY_NAMES = {R.string.achievement_category_chat,
            R.string.achievement_category_people, R.string.achievement_category_gifts,
            R.string.achievement_category_calls, R.string.achievement_category_profile};

    static final int ONCE = 0;
    static final int BRONZE = 1;
    static final int SILVER = 2;
    static final int GOLD = 3;

    private static final int[] REWARDS = {10, 10, 25, 100};
    private static final String[] NUMERALS = {"", " I", " II", " III"};
    private static final int[][] COLORS = {
            {0xFF4FC3F7, 0xFF1976D2},   // one-time: the app's blue
            {0xFFE0A070, 0xFFA85B24},   // bronze
            {0xFFE3E7EA, 0xFF90A0AA},   // silver
            {0xFFFFDD55, 0xFFF59E0B}};  // gold
    private static final int[] LOCKED = {0xFFCFD4D8, 0xFFA3ABB1};

    public static final class Achievement {
        public final String id;
        public final String emoji;
        /** The counter it watches. */
        final String key;
        final int goal;
        final int tier;
        /** Coins paid once when it unlocks. */
        public final int reward;
        final int category;
        @StringRes
        final int nameRes;
        /** A plural with the goal for counted ones, a plain string for the one-time ones. */
        final int descRes;

        Achievement(String id, String emoji, String key, int goal, int tier, int category,
                    @StringRes int nameRes, int descRes) {
            this.id = id;
            this.emoji = emoji;
            this.key = key;
            this.goal = goal;
            this.tier = tier;
            this.reward = REWARDS[tier];
            this.category = category;
            this.nameRes = nameRes;
            this.descRes = descRes;
        }

        /** "Chatterbox II". */
        public String name(Context context) {
            return context.getString(nameRes) + NUMERALS[tier];
        }

        /** "Send 500 messages". */
        String description(Context context) {
            return tier == ONCE ? context.getString(descRes)
                    : context.getResources().getQuantityString(descRes, goal, goal);
        }
    }

    private static final List<Achievement> ALL;

    static {
        List<Achievement> all = new ArrayList<>();
        tiers(all, MESSAGES, "💬", CHAT, R.string.achievement_messages, R.plurals.achievement_messages_desc, 50, 500, 5000);
        tiers(all, REACTIONS, "👍", CHAT, R.string.achievement_reactions, R.plurals.achievement_reactions_desc, 1, 50, 500);
        once(all, VOICE, "🎤", CHAT, R.string.achievement_voice, R.string.achievement_voice_desc);
        once(all, VIDEO_NOTE, "🎬", CHAT, R.string.achievement_video_note, R.string.achievement_video_note_desc);

        tiers(all, PEOPLE, "👥", PEOPLE_CATEGORY, R.string.achievement_people, R.plurals.achievement_people_desc, 3, 10, 25);
        tiers(all, STREAK, "🔥", PEOPLE_CATEGORY, R.string.achievement_streak, R.plurals.achievement_streak_desc, 3, 7, 30);
        once(all, SHAKE, "🤝", PEOPLE_CATEGORY, R.string.achievement_shake, R.string.achievement_shake_desc);

        tiers(all, GIFTS_SENT, "🎁", GIFTS, R.string.achievement_gifts_sent, R.plurals.achievement_gifts_sent_desc, 1, 10, 50);
        tiers(all, GIFTS_RECEIVED, "💝", GIFTS, R.string.achievement_gifts_received, R.plurals.achievement_gifts_received_desc, 1, 10, 50);
        tiers(all, STORIES, "🌅", GIFTS, R.string.achievement_stories, R.plurals.achievement_stories_desc, 1, 10, 50);
        once(all, STORY_REPLY, "💌", GIFTS, R.string.achievement_story_reply, R.string.achievement_story_reply_desc);

        tiers(all, CALLS, "📞", CALLS_CATEGORY, R.string.achievement_calls, R.plurals.achievement_calls_desc, 1, 10, 50);
        once(all, VIDEO_CALL, "🎥", CALLS_CATEGORY, R.string.achievement_video_call, R.string.achievement_video_call_desc);

        once(all, PHOTO, "📷", PROFILE, R.string.achievement_photo, R.string.achievement_photo_desc);
        once(all, USERNAME, "🆔", PROFILE, R.string.achievement_username, R.string.achievement_username_desc);
        once(all, STATUS, "💭", PROFILE, R.string.achievement_status, R.string.achievement_status_desc);
        ALL = Collections.unmodifiableList(all);
    }

    private AchievementCatalog() {
    }

    private static void tiers(List<Achievement> all, String key, String emoji, int category,
                              @StringRes int nameRes, int descRes, int bronze, int silver, int gold) {
        all.add(new Achievement(key + "_1", emoji, key, bronze, BRONZE, category, nameRes, descRes));
        all.add(new Achievement(key + "_2", emoji, key, silver, SILVER, category, nameRes, descRes));
        all.add(new Achievement(key + "_3", emoji, key, gold, GOLD, category, nameRes, descRes));
    }

    private static void once(List<Achievement> all, String key, String emoji, int category,
                             @StringRes int nameRes, @StringRes int descRes) {
        all.add(new Achievement(key, emoji, key, 1, ONCE, category, nameRes, descRes));
    }

    /** Every achievement, grouped by category, bronze before silver before gold. */
    public static List<Achievement> all() {
        return ALL;
    }

    @Nullable
    static Achievement find(@Nullable String id) {
        for (Achievement a : ALL) {
            if (a.id.equals(id)) return a;
        }
        return null;
    }

    /** The highest goal of a counter: counting beyond it changes nothing. */
    static int topGoal(String key) {
        int top = 0;
        for (Achievement a : ALL) {
            if (a.key.equals(key)) top = Math.max(top, a.goal);
        }
        return top;
    }

    /** The badge's card: bronze, silver, gold or blue, and grey while it is locked. */
    public static Drawable background(Context context, Achievement a, int radiusDp, boolean unlocked) {
        GradientDrawable card = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                unlocked ? COLORS[a.tier] : LOCKED);
        card.setCornerRadius(BaseActivity.dp(context, radiusDp));
        return card;
    }
}
