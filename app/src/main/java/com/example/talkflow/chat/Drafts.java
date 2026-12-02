package com.example.talkflow.chat;

import android.content.Context;
import android.content.SharedPreferences;

/** Unsent composer text per chat, kept on this device only and shown in the chat list. */
public final class Drafts {

    private static final String PREFS = "talkflow_drafts";

    private Drafts() {
    }

    /** The draft of a chat, or "" when there is none. */
    static String get(Context context, String chatId) {
        return prefs(context).getString(chatId, "");
    }

    /** Saves the draft; blank text removes it. */
    static void set(Context context, String chatId, String text) {
        String draft = text.trim();
        SharedPreferences.Editor editor = prefs(context).edit();
        if (draft.isEmpty()) {
            editor.remove(chatId);
        } else {
            editor.putString(chatId, draft);
        }
        editor.apply();
    }

    /** Forgets every draft (sign-out). */
    public static void clearAll(Context context) {
        prefs(context).edit().clear().apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
