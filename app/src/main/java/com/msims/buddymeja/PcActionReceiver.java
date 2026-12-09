package com.msims.buddymeja;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Butang Lulus/Tolak pada notifikasi kelulusan PC. */
public class PcActionReceiver extends BroadcastReceiver {
    public static final String APPROVE = "com.msims.buddymeja.PC_APPROVE";
    public static final String DENY = "com.msims.buddymeja.PC_DENY";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        boolean allow = APPROVE.equals(intent.getAction());
        if (!allow && !DENY.equals(intent.getAction())) return;
        PcLink link = PcLink.get(context);
        link.decide(intent.getStringExtra("qid"), allow);
    }
}
