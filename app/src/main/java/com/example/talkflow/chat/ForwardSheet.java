package com.example.talkflow.chat;

import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.R;
import com.example.talkflow.media.AvatarLoader;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;

import java.util.ArrayList;
import java.util.List;

/** "Forward to…": a bottom sheet with my chats, Saved Messages first, then the most recent. */
final class ForwardSheet {

    interface OnPick {
        void onPick(ChatListActivity.Chat chat);
    }

    private ForwardSheet() {
    }

    static void show(BaseActivity activity, String myUid, OnPick onPick) {
        BottomSheetDialog sheet = new BottomSheetDialog(activity);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(activity);
        title.setText(R.string.forward_to);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTextColor(ContextCompat.getColor(activity, R.color.tf_text_primary));
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        int pad = BaseActivity.dp(activity, 20);
        title.setPadding(pad, pad, pad, pad / 2);
        content.addView(title);

        List<ChatListActivity.Chat> chats = new ArrayList<>();
        RecyclerView list = new RecyclerView(activity);
        list.setLayoutManager(new LinearLayoutManager(activity));
        Adapter adapter = new Adapter(chats, chat -> {
            sheet.dismiss();
            onPick.onPick(chat);
        });
        list.setAdapter(adapter);
        content.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.setContentView(content);
        sheet.show();

        FirebaseFirestore.getInstance().collection(BaseActivity.CHATS)
                .whereArrayContains("members", myUid).get()
                .addOnSuccessListener(snapshot -> {
                    String savedId = BaseActivity.chatIdFor(myUid, myUid);
                    ChatListActivity.Chat saved = null;
                    for (DocumentSnapshot doc : snapshot.getDocuments()) {
                        ChatListActivity.Chat chat = ChatListActivity.Chat.from(doc, myUid);
                        if (chat.saved) {
                            saved = chat;
                        } else {
                            if (chat.name.isEmpty()) chat.name = activity.getString(R.string.unknown_user);
                            chats.add(chat);
                        }
                    }
                    chats.sort((a, b) -> Long.compare(b.sortKey(), a.sortKey()));
                    if (saved == null) { // never used yet: sending creates it
                        saved = new ChatListActivity.Chat();
                        saved.id = savedId;
                        saved.otherUid = myUid;
                        saved.saved = true;
                    }
                    saved.name = activity.getString(R.string.saved_messages);
                    chats.add(0, saved);
                    adapter.notifyDataSetChanged();
                })
                .addOnFailureListener(e -> {
                    sheet.dismiss();
                    Toast.makeText(activity, BaseActivity.authErrorMessage(activity, e), Toast.LENGTH_LONG).show();
                });
    }

    private static final class Adapter extends RecyclerView.Adapter<Adapter.Holder> {
        private final List<ChatListActivity.Chat> chats;
        private final OnPick onPick;

        Adapter(List<ChatListActivity.Chat> chats, OnPick onPick) {
            this.chats = chats;
            this.onPick = onPick;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_contact, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            ChatListActivity.Chat chat = chats.get(position);
            if (chat.saved) {
                AvatarLoader.bindSaved(h.avatar);
            } else {
                AvatarLoader.bind(h.avatar, chat.otherUid, chat.name);
            }
            h.name.setText(chat.name);
            h.itemView.setOnClickListener(v -> onPick.onPick(chat));
        }

        @Override
        public int getItemCount() {
            return chats.size();
        }

        static final class Holder extends RecyclerView.ViewHolder {
            final TextView avatar;
            final TextView name;

            Holder(View v) {
                super(v);
                avatar = v.findViewById(R.id.avatar);
                name = v.findViewById(R.id.name);
                v.findViewById(R.id.subtitle).setVisibility(View.GONE);
            }
        }
    }
}
