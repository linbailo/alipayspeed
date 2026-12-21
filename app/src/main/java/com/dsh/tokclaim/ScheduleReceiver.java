package com.dsh.tokclaim;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 旧定时任务的残留入口。现在不再排定时闹钟，只负责取消旧闹钟；
 * 领取改成在支付宝打开 / 切换账号时触发。
 */
public class ScheduleReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(final Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        final Context app = context.getApplicationContext();
        final String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || AppAlarm.ACTION_SLOT.equals(action)) {
            AppAlarm.cancelAll(app);
            LogStore.append(app, "[alarm] 收到旧定时入口 " + action + "，已取消，不再执行");
        }
    }
}
