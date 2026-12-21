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
            // 定时任务已删除：收到日志时顺手清理旧版本可能残留的闹钟。
            AppAlarm.cancelAll(context);
        } catch (Throwable ignored) {
        }
    }
}
