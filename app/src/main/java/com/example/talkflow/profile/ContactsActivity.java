package com.example.talkflow.profile;

import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.SearchView;
import androidx.recyclerview.widget.RecyclerView;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.media.AvatarLoader;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * WhatsApp's "Select contact": start a chat by email, invite friends, or pick someone you
 * have already talked to. Talkflow has no phone-book sync, so contacts are your chat partners.
 */
public class ContactsActivity extends BaseActivity {

    private final FirebaseFirestore db = FirebaseFirestore.getInstance();
    private final List<Contact> allContacts = new ArrayList<>();
    private final List<Object> rows = new ArrayList<>();
    private FirebaseUser user;
    private MaterialToolbar toolbar;
    private String query = "";
    private Adapter adapter;

    /** Action rows at the top of the list. */
    private enum Action { NEW_CHAT, INVITE }

    static final class Contact {
        final String uid;
        final String name;
        final String chatId;
        @Nullable
        String about;

        Contact(String uid, String name, String chatId) {
            this.uid = uid;
            this.name = name;
            this.chatId = chatId;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        user = requireUser();
        if (user == null) return;
        setContentView(R.layout.activity_contacts);
        setupEdgeToEdge(findViewById(R.id.app_bar), findViewById(R.id.contacts), true);

        toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());
        setupSearch(toolbar.getMenu().findItem(R.id.action_search));

        adapter = new Adapter();
        RecyclerView list = findViewById(R.id.contacts);
        list.setAdapter(adapter);
        rebuildRows();
        loadContacts();
    }

    private void setupSearch(MenuItem item) {
        SearchView searchView = (SearchView) item.getActionView();
        if (searchView == null) return;
        searchView.setQueryHint(getString(R.string.search_hint));
        searchView.setMaxWidth(Integer.MAX_VALUE);
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String text) {
                searchView.clearFocus();
                return true;
            }

            @Override
            public boolean onQueryTextChange(String text) {
                query = text == null ? "" : text.trim().toLowerCase(Locale.getDefault());
                rebuildRows();
                return true;
            }
        });
    }

    @SuppressWarnings("unchecked")
    private void loadContacts() {
        String me = user.getUid();
        db.collection(CHATS).whereArrayContains("members", me).get()
                .addOnSuccessListener(snapshot -> {
                    allContacts.clear();
                    for (DocumentSnapshot chat : snapshot.getDocuments()) {
                        String other = otherMember(chat.getId(), me);
                        if (other.equals(me)) continue;
                        Map<String, Object> names = (Map<String, Object>) chat.get("names");
                        Object name = names == null ? null : names.get(other);
                        allContacts.add(new Contact(other, name == null ? getString(R.string.unknown_user) : name.toString(),
                                chat.getId()));
                    }
                    allContacts.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
                    toolbar.setSubtitle(getResources().getQuantityString(
                            R.plurals.contacts_count, allContacts.size(), allContacts.size()));
                    rebuildRows();
                    for (Contact contact : allContacts) loadAbout(contact);
                })
                .addOnFailureListener(e ->
                        Toast.makeText(this, authErrorMessage(this, e), Toast.LENGTH_LONG).show());
    }

    private void loadAbout(Contact contact) {
        db.collection(USERS).document(contact.uid).get().addOnSuccessListener(doc -> {
            String bio = doc.getString("bio");
            contact.about = TextUtils.isEmpty(bio) ? Profiles.handle(doc) : bio;
            AvatarLoader.noteVersion(contact.uid, doc.getLong("photoVersion"));
            int index = rows.indexOf(contact);
            if (index >= 0) adapter.notifyItemChanged(index);
        });
    }

    private void rebuildRows() {
        rows.clear();
        if (query.isEmpty()) {
            rows.add(Action.NEW_CHAT);
            rows.add(Action.INVITE);
        }
        for (Contact c : allContacts) {
            if (query.isEmpty() || c.name.toLowerCase(Locale.getDefault()).contains(query)) rows.add(c);
        }
        adapter.notifyDataSetChanged();
    }

    private final class Adapter extends RecyclerView.Adapter<Adapter.Holder> {

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_contact, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            Object row = rows.get(position);
            if (row instanceof Action) {
                Action action = (Action) row;
                h.avatar.setVisibility(View.INVISIBLE);
                h.actionIcon.setVisibility(View.VISIBLE);
                h.subtitle.setVisibility(View.GONE);
                if (action == Action.NEW_CHAT) {
                    h.actionIcon.setImageResource(R.drawable.ic_person_add);
                    h.name.setText(R.string.new_chat_by_email);
                    h.itemView.setOnClickListener(v -> showNewChatDialog());
                } else {
                    h.actionIcon.setImageResource(R.drawable.ic_share);
                    h.name.setText(R.string.nav_invite);
                    h.itemView.setOnClickListener(v -> inviteFriends());
                }
                return;
            }
            Contact contact = (Contact) row;
            h.avatar.setVisibility(View.VISIBLE);
            h.actionIcon.setVisibility(View.GONE);
            AvatarLoader.bind(h.avatar, contact.uid, contact.name);
            h.name.setText(contact.name);
            h.subtitle.setVisibility(TextUtils.isEmpty(contact.about) ? View.GONE : View.VISIBLE);
            h.subtitle.setText(contact.about);
            h.itemView.setOnClickListener(v -> {
                openChat(contact.chatId, contact.name);
                finish();
            });
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        final class Holder extends RecyclerView.ViewHolder {
            final TextView avatar, name, subtitle;
            final ImageView actionIcon;

            Holder(View v) {
                super(v);
                avatar = v.findViewById(R.id.avatar);
                actionIcon = v.findViewById(R.id.action_icon);
                name = v.findViewById(R.id.name);
                subtitle = v.findViewById(R.id.subtitle);
            }
        }
    }
}
