package com.dsh.tokclaim;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.text.TextUtils;

import java.util.UUID;

public final class WakeSender {
    // 多个旧版/新版共有的导出广播接收器；任一存在即可拉起支付宝主进程。
    // 同一个 nonce 保证支付宝里的 Hook 只触发一次。
    private static final String[] WAKE_RECEIVERS = {
            "com.alipay.mobile.base.notification.widget.ButtonBroadcastReceiver",
            "com.alipay.mobile.systemshare.SystemShareBroadcastReceiver",
            "com.alipay.android.phone.wallet.shortcuts.bridge.ShortcutsBroadcastReceiver",
            "com.alipay.mobile.security.widget.receiver.WidgetJSAddReceiver"
    };

    private WakeSender() {
    }

    public static boolean sendWake(Context context, String token, String source) {
        try {
            if (TextUtils.isEmpty(token)) {
                token = Contract.DEFAULT_TOKEN;
            }
            Intent base = new Intent(Contract.ACTION_WAKE);
            base.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            base.putExtra(Contract.EXTRA_TOKEN, token);
            base.putExtra(Contract.EXTRA_SOURCE, source == null ? "manual" : source);
            base.putExtra(Contract.EXTRA_HANDSHAKE, Contract.HANDSHAKE);
            base.putExtra(Contract.EXTRA_NONCE, nonce());
            return sendToReceivers(context, base);
        } catch (Throwable t) {
            LogStore.append(context, "[wake] 发送唤醒失败：" + t);
            return false;
        }
    }

    public static boolean sendRun(Context context, String token, String source) {
        try {
            if (TextUtils.isEmpty(token)) {
                token = Contract.DEFAULT_TOKEN;
            }
            Intent base = new Intent(Contract.ACTION_RUN);
            base.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            base.putExtra(Contract.EXTRA_TOKEN, token);
            base.putExtra(Contract.EXTRA_SOURCE, source == null ? "manual" : source);
            base.putExtra(Contract.EXTRA_HANDSHAKE, Contract.HANDSHAKE);
            base.putExtra(Contract.EXTRA_NONCE, nonce());
            return sendToReceivers(context, base);
        } catch (Throwable t) {
            LogStore.append(context, "[wake] 发送手动执行失败：" + t);
            return false;
        }
    }

    public static boolean sendSpeed(Context context, boolean enabled) {
        try {
            Intent base = new Intent(Contract.ACTION_SPEED);
            base.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            base.putExtra(Contract.EXTRA_ENABLED, enabled);
            base.putExtra(Contract.EXTRA_HANDSHAKE, Contract.HANDSHAKE);
            base.putExtra(Contract.EXTRA_NONCE, nonce());
            return sendToReceivers(context, base);
        } catch (Throwable t) {
            LogStore.append(context, "[speed] 发送极速模式设置失败：" + t);
            return false;
        }
    }

    public static void sendPing(Context context) {
        try {
            Intent base = new Intent(Contract.ACTION_PING);
            base.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            base.putExtra(Contract.EXTRA_HANDSHAKE, Contract.HANDSHAKE);
            base.putExtra(Contract.EXTRA_NONCE, nonce());
            sendToReceivers(context, base);
        } catch (Throwable t) {
            LogStore.append(context, "[wake] 发送测试失败：" + t);
        }
    }

    private static boolean sendToReceivers(Context context, Intent base) {
        boolean sent = false;
        for (String name : WAKE_RECEIVERS) {
            if (!isAvailable(context, name)) {
                continue;
            }
            Intent intent = new Intent(base);
            intent.setComponent(new ComponentName(Contract.ALIPAY_PACKAGE, name));
            context.sendBroadcast(intent);
            sent = true;
        }
        if (!sent) {
            // 查询不到组件信息时仍然尝试最主要的接收器
            Intent intent = new Intent(base);
            intent.setComponent(new ComponentName(Contract.ALIPAY_PACKAGE,
                    Contract.WAKE_RECEIVER));
            context.sendBroadcast(intent);
            sent = true;
        }
        return sent;
    }

    private static boolean isAvailable(Context context, String name) {
        try {
            PackageManager pm = context.getPackageManager();
            ActivityInfo info = pm.getReceiverInfo(
                    new ComponentName(Contract.ALIPAY_PACKAGE, name), 0);
            return info != null && info.enabled && info.exported;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String nonce() {
        return System.currentTimeMillis() + "-" + UUID.randomUUID().toString();
    }
}
