package com.example.talkflow.constellation;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.core.view.WindowCompat;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.media.AvatarLoader;
import com.example.talkflow.profile.Profiles;
import com.example.talkflow.settings.PrivacySettingsActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.ListenerRegistration;
import com.google.firebase.firestore.MetadataChanges;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Friend Constellation (drawer → Constellation): the people I chat with as stars around me,
 * with a line between two of them who also chat with each other. The stars come from my own
 * chats; the lines from the lists my friends chose to share (see {@link Constellation}).
 * Always dark, in both themes.
 */
public class ConstellationActivity extends BaseActivity {

    private FirebaseUser user;
    private ConstellationView sky;
    private TextView summary;
    private TextView emptyView;
    private View sharePanel;
    @Nullable
    private ListenerRegistration chatsListener;

    /** My friends from the latest chats snapshot, most recent first, at most MAX_STARS. */
    private List<Constellation.Star> friends = new ArrayList<>();
    /** Everyone I chat with, for my own published list. */
    private final Set<String> allFriendUids = new HashSet<>();
    private boolean chatsSynced;
    /** What my friends share, and for which friends that was read. */
    private Map<String, Set<String>> lists = new HashMap<>();
    private Set<String> listsFor = new HashSet<>();
    /** Counts the reads, so an answer for an older set of friends is dropped. */
    private int fetchRound;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        user = requireUser();
        if (user == null) return;
        setContentView(R.layout.activity_constellation);
        setupEdgeToEdge(findViewById(R.id.app_bar), findViewById(R.id.bottom), false);
        // The sky is dark in the light theme too.
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                .setAppearanceLightNavigationBars(false);
        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        sky = findViewById(R.id.sky);
        summary = findViewById(R.id.summary);
        emptyView = findViewById(R.id.empty);
        sharePanel = findViewById(R.id.share_panel);
        sky.setOnStarClick(this::showStar);
        findViewById(R.id.share_button).setOnClickListener(v -> confirmSharing());
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (user == null) return;
        sharePanel.setVisibility(PrivacySettingsActivity.shareConnections(this) ? View.GONE : View.VISIBLE);
        String me = user.getUid();
        chatsListener = FirebaseFirestore.getInstance().collection(CHATS)
                .whereArrayContains("members", me)
                .addSnapshotListener(MetadataChanges.INCLUDE, (snapshot, e) -> {
                    if (e != null) {
                        Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (snapshot == null) return;
                    chatsSynced = !snapshot.getMetadata().isFromCache();
                    onChats(snapshot.getDocuments());
                });
    }

    @Override
    protected void onStop() {
        if (chatsListener != null) chatsListener.remove();
        chatsSynced = false;
        super.onStop();
    }

    private void onChats(List<DocumentSnapshot> chats) {
        String me = user.getUid();
        List<Constellation.Star> found = new ArrayList<>();
        allFriendUids.clear();
        for (DocumentSnapshot doc : chats) {
            if (isSavedChat(doc.getId(), me)) continue;
            String uid = otherMember(doc.getId(), me);
            Object names = doc.get("names");
            Object name = names instanceof Map ? ((Map<?, ?>) names).get(uid) : null;
            Date lastAt = doc.getDate("lastMessageAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE);
            allFriendUids.add(uid);
            found.add(new Constellation.Star(uid,
                    name instanceof String && !((String) name).trim().isEmpty()
                            ? (String) name : getString(R.string.unknown_user),
                    lastAt == null ? 0 : lastAt.getTime(), false));
        }
        Collections.sort(found, (a, b) -> Long.compare(b.lastAt, a.lastAt));
        friends = found.size() > Constellation.MAX_STARS
                ? new ArrayList<>(found.subList(0, Constellation.MAX_STARS)) : found;
        if (chatsSynced) Constellation.publish(this, me, allFriendUids);

        Set<String> uids = new HashSet<>();
        for (Constellation.Star star : friends) uids.add(star.uid);
        if (!uids.equals(listsFor)) {
            listsFor = uids;
            int round = ++fetchRound;
            Constellation.fetch(this, new ArrayList<>(uids), result -> {
                if (round != fetchRound || result == null || isDestroyed()) return;
                lists = result;
                show();
            });
        }
        show();
    }

    private void show() {
        // Fresh stars each time: the layout writes positions and line counts into them.
        List<Constellation.Star> stars = new ArrayList<>();
        for (Constellation.Star star : friends) {
            stars.add(new Constellation.Star(star.uid, star.name, star.lastAt, false));
        }
        Constellation.Star me = new Constellation.Star(user.getUid(), getString(R.string.constellation_you), 0, true);
        Constellation.Graph graph = Constellation.build(me, stars, lists);
        sky.setGraph(graph);
        emptyView.setVisibility(stars.isEmpty() ? View.VISIBLE : View.GONE);
        summary.setVisibility(stars.isEmpty() ? View.GONE : View.VISIBLE);
        summary.setText(getString(R.string.constellation_summary, stars.size(), graph.edges.size()));
    }

    /** A star was tapped: who it is, who of my friends they are connected to, and the chat. */
    private void showStar(Constellation.Star star) {
        View view = getLayoutInflater().inflate(R.layout.sheet_constellation_star, null);
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        sheet.setContentView(view);
        AvatarLoader.bind(view.findViewById(R.id.avatar), star.uid, star.name);
        ((TextView) view.findViewById(R.id.name)).setText(star.name);
        List<String> names = new ArrayList<>();
        Constellation.Graph graph = sky.graph();
        if (graph != null) {
            for (Constellation.Star other : graph.linked(star)) names.add(other.name);
        }
        ((TextView) view.findViewById(R.id.connections)).setText(names.isEmpty()
                ? getString(R.string.constellation_no_mutual)
                : getString(R.string.constellation_mutual, TextUtils.join(", ", names)));
        view.findViewById(R.id.action_message).setOnClickListener(v -> {
            sheet.dismiss();
            openChat(chatIdFor(user.getUid(), star.uid), star.name);
        });
        sheet.setOnDismissListener(d -> sky.select(null));
        sheet.show();
    }

    /** Sharing is a choice about other people too, so it is spelled out before it is turned on. */
    private void confirmSharing() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.constellation_share_title)
                .setMessage(R.string.privacy_share_connections_hint)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.constellation_share_confirm, (dialog, which) -> startSharing())
                .show();
    }

    private void startSharing() {
        sharePanel.setVisibility(View.GONE);
        Profiles.update(user, (privacy, phone) -> {
            privacy.shareConnections = true;
            return phone;
        }, null, error -> {
            if (isDestroyed()) return;
            if (error != null) {
                sharePanel.setVisibility(View.VISIBLE);
                Toast.makeText(this, authErrorMessage(this, error), Toast.LENGTH_LONG).show();
                return;
            }
            PrivacySettingsActivity.cacheShareConnections(this, true);
            if (chatsSynced) Constellation.publish(this, user.getUid(), allFriendUids);
        });
    }
}
