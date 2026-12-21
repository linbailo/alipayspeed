package com.dsh.tokclaim;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * App 侧闹钟落点，同时也负责开机 / 覆盖安装后的重排。
 * 参考 byd-lsp 的 AppSignReceiver：闹钟只负责把支付宝主进程拉起来；
 * 具体领取由支付宝进程内的模块心跳决定。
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
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            AppAlarm.reschedule(app);
            LogStore.append(app, "[alarm] 开机/更新后重排 App 侧闹钟");
            return;
        }
        if (!AppAlarm.ACTION_SLOT.equals(action)) {
            return;
        }
        final int slot = intent.getIntExtra(AppAlarm.EXTRA_SLOT, -1);
        final PendingResult pending = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    LogStore.append(app, "[alarm] 定时点 " + AppAlarm.hhmm(slot)
                            + " 触发，发送后台唤醒");
                    String token = LogStore.getToken(app);
                    WakeSender.sendWake(app, token, "schedule-" + slot);
                    AppAlarm.recordState(app, "定时点 " + AppAlarm.hhmm(slot) + " → 已发送后台唤醒");
                } catch (Throwable t) {
                    LogStore.append(app, "[alarm] 定时点处理失败：" + t);
                    AppAlarm.recordState(app, "定时点失败：" + t);
                } finally {
                    // 闹钟链条不能断：不论这次发送成败都排下一场
                    AppAlarm.reschedule(app);
                    try {
                        pending.finish();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "tokclaim-appalarm").start();
    }
}
