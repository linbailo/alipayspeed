package com.dsh.tokclaim;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class LogReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (intent == null || !Contract.ACTION_LOG.equals(intent.getAction())) {
                return;
            }
            if (!Contract.HANDSHAKE.equals(intent.getStringExtra(Contract.EXTRA_HANDSHAKE))) {
                return;
            }
            String line = intent.getStringExtra(Contract.EXTRA_LINE);
            if (line == null) {
                return;
            }
            LogStore.append(context, line);
            LogStore.setLastHook(context, System.currentTimeMillis());
            // 即使模块 App 没被手动打开，只要 Hook 在支付宝主进程里打过一次日志，
            // 就顺手把 01:00 / 07:00 的闹钟排上。
            AppAlarm.reschedule(context);
        } catch (Throwable ignored) {
        }
    }
}
