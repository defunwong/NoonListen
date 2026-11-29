package com.ponyvoyage.noonlisten;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class WakeAlarmRestoreReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        WakeAlarm.restore(context);
    }
}
