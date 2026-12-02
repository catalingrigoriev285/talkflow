package com.example.talkflow.constellation;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import androidx.annotation.Nullable;

import com.example.talkflow.media.MediaRepository;
import com.example.talkflow.settings.PrivacySettingsActivity;

import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FieldValue;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.Source;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The data behind the Friend Constellation: who of my friends also chat with each other.
 *
 * <p>A chat is readable only by its two members, so that can't be looked up. Instead a user
 * who turns on "Share my connections" (Privacy settings, off by default) publishes the uids
 * they chat with in constellations/{uid} {friends, updatedAt}, readable by the people they
 * have a chat with. Two of my friends get a line when at least one of them lists the other.
 * There is no server, so the owner's phone keeps the list up to date ({@link #publish}, from
 * the chat list).
 */
public final class Constellation {

    static final String COLLECTION = "constellations";
    /** Stars drawn, and so documents read, at most: the most recent chats. */
    static final int MAX_STARS = 60;
    /** The rules allow no longer list. */
    private static final int MAX_PUBLISHED = 300;
    /** How often the friends' lists are asked from the server; in between the cache answers. */
    private static final long REFRESH_MS = 6 * 60 * 60 * 1000L;

    private static final String PREFS = "talkflow_constellation";
    private static final String KEY_PUBLISHED = "published";
    private static final String KEY_FETCHED_AT = "fetched_at";

    private Constellation() {
    }

    /** One person in the sky. Positions are -1…1 around me, who is at 0, 0. */
    static final class Star {
        final String uid;
        final String name;
        /** When we last wrote to each other (millis), 0 if never. */
        final long lastAt;
        final boolean me;
        float x;
        float y;
        /** Lines to other friends (the one to me isn't counted). */
        int links;

        Star(String uid, String name, long lastAt, boolean me) {
            this.uid = uid;
            this.name = name;
            this.lastAt = lastAt;
            this.me = me;
        }
    }

    /** The stars (me first) and the lines between friends, as pairs of star indexes. */
    static final class Graph {
        final List<Star> stars = new ArrayList<>();
        final List<int[]> edges = new ArrayList<>();

        /** The friends a star has a line to. */
        List<Star> linked(Star star) {
            int index = stars.indexOf(star);
            List<Star> result = new ArrayList<>();
            for (int[] edge : edges) {
                if (edge[0] == index) result.add(stars.get(edge[1]));
                else if (edge[1] == index) result.add(stars.get(edge[0]));
            }
            return result;
        }
    }

    // ---- my own list ----

    /**
     * Publishes the uids I chat with, if I share them and they changed since this phone last
     * wrote them. Call only with a list that came from the server.
     */
    public static void publish(Context context, String me, Collection<String> friendUids) {
        SharedPreferences prefs = prefs(context);
        if (!PrivacySettingsActivity.shareConnections(context)) {
            // Turned off (maybe on another phone): turning it on again must write the list.
            if (prefs.contains(KEY_PUBLISHED)) prefs.edit().remove(KEY_PUBLISHED).apply();
            return;
        }
        List<String> friends = new ArrayList<>(new HashSet<>(friendUids));
        friends.remove(me);
        Collections.sort(friends);
        if (friends.size() > MAX_PUBLISHED) friends = new ArrayList<>(friends.subList(0, MAX_PUBLISHED));
        String key = me + ":" + TextUtils.join(",", friends);
        if (key.equals(prefs.getString(KEY_PUBLISHED, null))) return;
        // Noted before the answer, so the snapshots that arrive meanwhile don't write it again.
        prefs.edit().putString(KEY_PUBLISHED, key).apply();
        Map<String, Object> data = new HashMap<>();
        data.put("friends", friends);
        data.put("updatedAt", FieldValue.serverTimestamp());
        ref(me).set(data).addOnFailureListener(e -> {
            if (key.equals(prefs.getString(KEY_PUBLISHED, null))) prefs.edit().remove(KEY_PUBLISHED).apply();
        });
    }

    /** Takes my list back (sharing was turned off). */
    public static void unpublish(Context context, String me) {
        prefs(context).edit().remove(KEY_PUBLISHED).apply();
        ref(me).delete();
    }

    /** Forgets what this phone knows (sign-out): the next account has its own. */
    public static void clear(Context context) {
        prefs(context).edit().clear().apply();
    }

    // ---- my friends' lists ----

    /**
     * Reads the lists of the given friends: uid to the uids they chat with; a friend who
     * doesn't share is left out. One read per friend from the server at most every
     * {@link #REFRESH_MS}, otherwise from the cache. The callback runs on the main thread.
     */
    static void fetch(Context context, List<String> uids, MediaRepository.Callback<Map<String, Set<String>>> callback) {
        Map<String, Set<String>> lists = new HashMap<>();
        if (uids.isEmpty()) {
            callback.onResult(lists);
            return;
        }
        SharedPreferences prefs = prefs(context);
        long now = System.currentTimeMillis();
        long fetchedAt = prefs.getLong(KEY_FETCHED_AT, 0);
        boolean fresh = fetchedAt <= now && now - fetchedAt < REFRESH_MS;
        int[] left = {uids.size()};
        boolean[] fromServer = {false};
        Runnable one = () -> {
            if (--left[0] > 0) return;
            if (!fresh && fromServer[0]) prefs.edit().putLong(KEY_FETCHED_AT, now).apply();
            callback.onResult(lists);
        };
        for (String uid : uids) {
            DocumentReference ref = ref(uid);
            // A cache miss (a new friend, a cleared database) asks the server; a server that
            // can't be reached leaves what the cache has.
            ref.get(fresh ? Source.CACHE : Source.SERVER).addOnSuccessListener(doc -> {
                if (!fresh) fromServer[0] = true;
                note(lists, uid, doc);
                one.run();
            }).addOnFailureListener(e -> ref.get(fresh ? Source.DEFAULT : Source.CACHE).addOnCompleteListener(t -> {
                if (t.isSuccessful()) note(lists, uid, t.getResult());
                one.run();
            }));
        }
    }

    private static void note(Map<String, Set<String>> lists, String uid, @Nullable DocumentSnapshot doc) {
        Object raw = doc == null ? null : doc.get("friends");
        if (!(raw instanceof List)) return;
        Set<String> friends = new HashSet<>();
        for (Object item : (List<?>) raw) {
            if (item instanceof String) friends.add((String) item);
        }
        lists.put(uid, friends);
    }

    // ---- the graph ----

    /**
     * Builds the sky: me in the middle, my friends around, and a line between two friends
     * when either one's list holds the other. Uids in a list that aren't my friends are ignored.
     */
    static Graph build(Star me, List<Star> friends, Map<String, Set<String>> lists) {
        Graph graph = new Graph();
        graph.stars.add(me);
        graph.stars.addAll(friends);
        int n = graph.stars.size();
        for (int a = 1; a < n; a++) {
            for (int b = a + 1; b < n; b++) {
                Star first = graph.stars.get(a);
                Star second = graph.stars.get(b);
                Set<String> ofFirst = lists.get(first.uid);
                Set<String> ofSecond = lists.get(second.uid);
                if ((ofFirst != null && ofFirst.contains(second.uid))
                        || (ofSecond != null && ofSecond.contains(first.uid))) {
                    graph.edges.add(new int[]{a, b});
                    first.links++;
                    second.links++;
                }
            }
        }
        layout(graph);
        return graph;
    }

    /**
     * Force-directed layout (Fruchterman–Reingold): all stars push each other away, lines
     * pull their ends together, and I hold every friend on a weaker line. The start positions
     * come from the uids, so the same friends give the same sky on every visit.
     */
    private static void layout(Graph graph) {
        int n = graph.stars.size();
        if (n < 2) return;
        float[] x = new float[n];
        float[] y = new float[n];
        for (int i = 1; i < n; i++) {
            int hash = graph.stars.get(i).uid.hashCode();
            double angle = ((hash & 0xFFFF) / 65536.0) * 2 * Math.PI;
            double radius = 0.5 + (((hash >>> 16) & 0xFF) / 255.0) * 0.4;
            x[i] = (float) (Math.cos(angle) * radius);
            y[i] = (float) (Math.sin(angle) * radius);
        }
        float k = (float) Math.sqrt(4.0 / n) * 0.8f;
        float[] dx = new float[n];
        float[] dy = new float[n];
        int rounds = 250;
        for (int round = 0; round < rounds; round++) {
            java.util.Arrays.fill(dx, 0f);
            java.util.Arrays.fill(dy, 0f);
            for (int a = 0; a < n; a++) {
                for (int b = a + 1; b < n; b++) {
                    float ex = x[a] - x[b];
                    float ey = y[a] - y[b];
                    float d = Math.max(0.01f, (float) Math.hypot(ex, ey));
                    float push = k * k / d;
                    dx[a] += ex / d * push;
                    dy[a] += ey / d * push;
                    dx[b] -= ex / d * push;
                    dy[b] -= ey / d * push;
                }
            }
            for (int[] edge : graph.edges) pull(x, y, dx, dy, edge[0], edge[1], k, 1f);
            for (int i = 1; i < n; i++) pull(x, y, dx, dy, 0, i, k, 0.35f);
            float heat = 0.2f * (1f - (float) round / rounds);
            for (int i = 1; i < n; i++) { // I stay in the middle
                float d = Math.max(0.0001f, (float) Math.hypot(dx[i], dy[i]));
                float step = Math.min(d, heat);
                x[i] += dx[i] / d * step;
                y[i] += dy[i] / d * step;
            }
        }
        float far = 0.0001f;
        for (int i = 1; i < n; i++) far = Math.max(far, (float) Math.hypot(x[i], y[i]));
        for (int i = 1; i < n; i++) {
            Star star = graph.stars.get(i);
            star.x = x[i] / far;
            star.y = y[i] / far;
        }
    }

    private static void pull(float[] x, float[] y, float[] dx, float[] dy, int a, int b, float k, float weight) {
        float ex = x[a] - x[b];
        float ey = y[a] - y[b];
        float d = Math.max(0.01f, (float) Math.hypot(ex, ey));
        float force = d * d / k * weight;
        dx[a] -= ex / d * force;
        dy[a] -= ey / d * force;
        dx[b] += ex / d * force;
        dy[b] += ey / d * force;
    }

    private static DocumentReference ref(String uid) {
        return FirebaseFirestore.getInstance().collection(COLLECTION).document(uid);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
