package com.example.talkflow.call;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** "Decline" and "Hang up" buttons of the call notifications. */
public class CallActionReceiver extends BroadcastReceiver {

    public static final String ACTION_DECLINE = "com.example.talkflow.action.DECLINE_CALL";
    public static final String ACTION_HANG_UP = "com.example.talkflow.action.HANG_UP";
    public static final String EXTRA_CHAT_ID = "chat_id";
    public static final String EXTRA_CALL_ID = "call_id";

    @Override
    public void onReceive(Context context, Intent intent) {
        String chatId = intent.getStringExtra(EXTRA_CHAT_ID);
        String callId = intent.getStringExtra(EXTRA_CALL_ID);
        if (ACTION_DECLINE.equals(intent.getAction()) && chatId != null && callId != null) {
            CallManager.decline(context, chatId, callId);
        } else if (ACTION_HANG_UP.equals(intent.getAction())) {
            CallManager.hangUp();
            CallService.stop(context);
        }
    }
}
