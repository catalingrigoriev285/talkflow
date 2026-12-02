package com.example.talkflow.chat;

import androidx.annotation.Nullable;

import com.example.talkflow.achievements.AchievementCatalog;
import com.example.talkflow.achievements.Achievements;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.SetOptions;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The streak of a chat (days in a row on which both people wrote) and the emoji counting
 * for the contact info screen. The streak is chats/{id}.streak {count, day, by {uid: day}},
 * with days as yyyyMMdd numbers in the phone's own time zone; there is no server on Spark,
 * so the phones keep it up to date as they send.
 */
public final class ChatStats {

    private static final int ZWJ = 0x200D;
    private static final int VARIATION_EMOJI = 0xFE0F;

    private ChatStats() {
    }

    static int dayKey(Calendar day) {
        return day.get(Calendar.YEAR) * 10000 + (day.get(Calendar.MONTH) + 1) * 100 + day.get(Calendar.DAY_OF_MONTH);
    }

    private static int today() {
        return dayKey(Calendar.getInstance());
    }

    private static int yesterday() {
        Calendar day = Calendar.getInstance();
        day.add(Calendar.DAY_OF_MONTH, -1);
        return dayKey(day);
    }

    /** Days in a row so far; 0 once a whole day went by without both writing. */
    public static int currentStreak(@Nullable DocumentSnapshot chat) {
        if (chat == null) return 0;
        long day = number(chat, "streak.day");
        if (day != today() && day != yesterday()) return 0;
        return (int) number(chat, "streak.count");
    }

    /**
     * Call after sending a message: records that I wrote today (one extra write per day),
     * and when the other person already did, counts the day.
     */
    static void noteSent(DocumentReference chatRef, @Nullable DocumentSnapshot chat, String me, String other) {
        int today = today();
        if (chat != null && number(chat, "streak.by." + me) == today) return;
        Map<String, Object> by = new HashMap<>();
        by.put(me, today);
        Map<String, Object> streak = new HashMap<>();
        streak.put("by", by);
        long day = chat == null ? 0 : number(chat, "streak.day");
        if (chat != null && number(chat, "streak.by." + other) == today && day != today) {
            long count = day == yesterday() ? number(chat, "streak.count") + 1 : 1;
            streak.put("count", count);
            Achievements.noteMax(AchievementCatalog.STREAK, count);
            streak.put("day", today);
        }
        Map<String, Object> data = new HashMap<>();
        data.put("streak", streak);
        chatRef.set(data, SetOptions.merge());
    }

    private static long number(DocumentSnapshot doc, String field) {
        Object value = doc.get(field);
        return value instanceof Number ? ((Number) value).longValue() : 0;
    }

    /** The {@code n} most used emoji in the texts and reactions of these messages, most used first. */
    public static List<String> topEmoji(List<DocumentSnapshot> messages, int n) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (DocumentSnapshot message : messages) {
            String text = message.getString("text");
            if (text != null) count(text, counts);
            Object reactions = message.get("reactions");
            if (reactions instanceof Map) {
                for (Object emoji : ((Map<?, ?>) reactions).values()) {
                    if (emoji instanceof String) count((String) emoji, counts);
                }
            }
        }
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
        sorted.sort((a, b) -> b.getValue() - a.getValue());
        List<String> top = new ArrayList<>();
        for (int i = 0; i < sorted.size() && i < n; i++) top.add(sorted.get(i).getKey());
        return top;
    }

    /** Adds every emoji of {@code text}: flags and joined emoji (👨‍👩‍👧) count once, skin tones are ignored. */
    static void count(String text, Map<String, Integer> counts) {
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            StringBuilder emoji = new StringBuilder();
            if (isFlagLetter(cp)) {
                if (i >= text.length() || !isFlagLetter(text.codePointAt(i))) continue;
                int second = text.codePointAt(i);
                i += Character.charCount(second);
                emoji.appendCodePoint(cp).appendCodePoint(second);
            } else if (isEmoji(cp)) {
                appendEmoji(emoji, cp);
                while (i < text.length()) {
                    int next = text.codePointAt(i);
                    if (next == VARIATION_EMOJI || isSkinTone(next)) {
                        i += Character.charCount(next);
                    } else if (next == ZWJ && i + 1 < text.length() && isEmoji(text.codePointAt(i + 1))) {
                        int joined = text.codePointAt(i + 1);
                        i += 1 + Character.charCount(joined);
                        emoji.appendCodePoint(ZWJ);
                        appendEmoji(emoji, joined);
                    } else {
                        break;
                    }
                }
            } else {
                continue;
            }
            String key = emoji.toString();
            Integer seen = counts.get(key);
            counts.put(key, seen == null ? 1 : seen + 1);
        }
    }

    /** Older symbols (❤, ☀) are drawn as text unless the emoji variation selector follows. */
    private static void appendEmoji(StringBuilder out, int cp) {
        out.appendCodePoint(cp);
        if (cp < 0x1F000) out.appendCodePoint(VARIATION_EMOJI);
    }

    private static boolean isEmoji(int cp) {
        if (isSkinTone(cp) || isFlagLetter(cp)) return false;
        return (cp >= 0x1F000 && cp <= 0x1FAFF) || (cp >= 0x2600 && cp <= 0x27BF)
                || cp == 0x2B50 || cp == 0x2B55;
    }

    private static boolean isSkinTone(int cp) {
        return cp >= 0x1F3FB && cp <= 0x1F3FF;
    }

    private static boolean isFlagLetter(int cp) {
        return cp >= 0x1F1E6 && cp <= 0x1F1FF;
    }
}
