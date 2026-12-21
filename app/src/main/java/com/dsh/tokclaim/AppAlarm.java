package com.dsh.tokclaim;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * App 侧定时唤醒，参考 byd-lsp 的 AppAlarm：
 * 一个滚动的下一场闹钟，01:00 / 07:00 / 16:00 / 22:00 四个定时点。
 * 每次响过 / 打开 App / 开机 / 覆盖安装后都重新排下一场，链条不断。
 */
public final class AppAlarm {
    public static final String ACTION_SLOT = "com.dsh.tokclaim.action.APP_SLOT";
    public static final String EXTRA_SLOT = "slot";
    public static final int[] SLOTS = {1, 7, 16, 22};

    private static final int REQ_CODE = 2001;
    private static final int REQ_CODE_LAUNCH = 2002;
    private static final String SP = "tokclaim_alarm";
    private static final String K_NEXT_AT = "next_at";
    private static final String K_EXACT = "exact_ok";
    private static final String K_LAST_STATE = "last_state";

    private AppAlarm() {
    }

    /** 取消旧版本留下的广播闹钟和支付宝启动 Activity 闹钟，并清掉下次时间。 */
    public static void cancelAll(Context ctx) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 23) {
                    flags |= PendingIntent.FLAG_IMMUTABLE;
                }
                Intent i = new Intent(ctx, ScheduleReceiver.class);
                i.setAction(ACTION_SLOT);
                PendingIntent pi = PendingIntent.getBroadcast(ctx, REQ_CODE, i, flags);
                am.cancel(pi);
                PendingIntent launch = launchPending(ctx);
                if (launch != null) {
                    am.cancel(launch);
                }
            }
            sp(ctx).edit().remove(K_NEXT_AT).putBoolean(K_EXACT, false).apply();
        } catch (Throwable t) {
            LogStore.append(ctx, "[alarm] 取消旧定时失败：" + t);
        }
    }

    public static void reschedule(Context ctx) {
        try {
            long now = System.currentTimeMillis();
            long at = nextSlotAt(now);
            schedule(ctx, at, slotOf(at));
        } catch (Throwable t) {
            LogStore.append(ctx, "[alarm] 安排下一次闹钟失败：" + t);
        }
    }

    private static void schedule(Context ctx, long atMs, int slot) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        PendingIntent pi = pending(ctx, slot);
        boolean exact = canExact(am);
        long prevAt = sp(ctx).getLong(K_NEXT_AT, 0L);
        boolean prevExact = sp(ctx).getBoolean(K_EXACT, false);
        try {
            if (exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi);
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, pi);
            }
            sp(ctx).edit().putLong(K_NEXT_AT, atMs).putBoolean(K_EXACT, exact).apply();
            if (atMs != prevAt || exact != prevExact) {
                LogStore.append(ctx, "[alarm] 已排下一次唤醒 " + fmt(atMs)
                        + "（定时点 " + hhmm(slot) + "，"
                        + (exact ? "精确" : "非精确：未授权精确闹钟，可能晚十几分钟") + "）");
            }
        } catch (Throwable t) {
            LogStore.append(ctx, "[alarm] 排闹钟失败：" + t);
        }
    }

    public static long nextSlotAt(long fromMs) {
        for (int day = 0; day <= 1; day++) {
            for (int slot : SLOTS) {
                Calendar c = Calendar.getInstance();
                c.setTimeInMillis(fromMs);
                c.add(Calendar.DAY_OF_YEAR, day);
                c.set(Calendar.HOUR_OF_DAY, slot);
                c.set(Calendar.MINUTE, 0);
                c.set(Calendar.SECOND, 0);
                c.set(Calendar.MILLISECOND, 0);
                if (c.getTimeInMillis() > fromMs) {
                    return c.getTimeInMillis();
                }
            }
        }
        return fromMs + 6 * 3600_000L;
    }

    private static int slotOf(long atMs) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(atMs);
        return c.get(Calendar.HOUR_OF_DAY);
    }

    public static String describe(Context ctx) {
        long at = sp(ctx).getLong(K_NEXT_AT, 0L);
        if (at <= 0) {
            return "未安排";
        }
        boolean exact = sp(ctx).getBoolean(K_EXACT, false);
        String when = (at > System.currentTimeMillis())
                ? fmt(at) + "（还有 " + delta(at - System.currentTimeMillis()) + "）"
                : fmt(at) + "（已过，打开 App 会重排）";
        return when + " · " + (exact ? "精确闹钟已授权" : "未授权精确闹钟，只能近似触发");
    }

    public static long nextAt(Context ctx) {
        return sp(ctx).getLong(K_NEXT_AT, 0L);
    }

    public static String lastState(Context ctx) {
        return sp(ctx).getString(K_LAST_STATE, "还没有执行过");
    }

    public static void recordState(Context ctx, String text) {
        try {
            sp(ctx).edit().putString(K_LAST_STATE,
                    new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date())
                            + " " + text).apply();
        } catch (Throwable ignored) {
        }
    }

    public static boolean canExact(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        return am != null && canExact(am);
    }

    private static boolean canExact(AlarmManager am) {
        if (Build.VERSION.SDK_INT < 31) {
            return true;
        }
        try {
            return am.canScheduleExactAlarms();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 在闹钟广播已经触发、App 进程已经醒来的这一刻，再排一个 1 秒后的
     * 支付宝启动 Activity PendingIntent。参考 BYD 的 bringWechatToFront：
     * 直接 startActivity 在后台可能被 ROM 拦截，但由 AlarmManager 直接投递
     * 一个指向支付宝启动页的 PendingIntent 是系统行为，更可靠。
     *
     * 不在 schedule() 里提前排这个 Activity 闹钟，是因为广播到点后会立刻
     * reschedule 下一场，会把同一 requestCode 的 Activity 闹钟改到下一场，
     * 导致当前定时点的支付宝启动被取消。
     */
    public static void fireAlipayLaunch(Context ctx) {
        try {
            PendingIntent pi = launchPending(ctx);
            if (pi == null) {
                return;
            }
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                return;
            }
            long at = System.currentTimeMillis() + 1000L;
            boolean exact = canExact(am);
            if (exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            }
            LogStore.append(ctx, "[alarm] 已排支付宝启动闹钟（1 秒后，"
                    + (exact ? "精确" : "非精确") + "）");
        } catch (Throwable t) {
            LogStore.append(ctx, "[alarm] 排支付宝启动闹钟失败：" + t);
        }
    }

    private static PendingIntent launchPending(Context ctx) {
        try {
            Intent launch = ctx.getPackageManager()
                    .getLaunchIntentForPackage(Contract.ALIPAY_PACKAGE);
            if (launch == null) {
                return null;
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            return PendingIntent.getActivity(ctx, REQ_CODE_LAUNCH, launch, flags);
        } catch (Throwable t) {
            LogStore.append(ctx, "[alarm] 准备支付宝启动 Intent 失败：" + t);
            return null;
        }
    }

    private static PendingIntent pending(Context ctx, int slot) {
        Intent i = new Intent(ctx, ScheduleReceiver.class);
        i.setAction(ACTION_SLOT);
        i.putExtra(EXTRA_SLOT, slot);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(ctx, REQ_CODE, i, flags);
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    public static String hhmm(int slot) {
        return String.format(Locale.US, "%02d:00", slot);
    }

    public static String fmt(long atMs) {
        return new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(atMs));
    }

    private static String delta(long ms) {
        long m = Math.max(0, ms / 60_000L);
        if (m < 60) {
            return m + " 分";
        }
        return (m / 60) + " 小时 " + (m % 60) + " 分";
    }

    public static void openExactAlarmSettings(Context ctx) {
        try {
            Intent intent;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                intent = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                intent.setData(Uri.parse("package:" + ctx.getPackageName()));
            } else {
                intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.parse("package:" + ctx.getPackageName()));
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
        } catch (Throwable t) {
            try {
                Intent intent = new Intent(Settings.ACTION_SETTINGS);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(intent);
            } catch (Throwable ignored) {
            }
        }
    }

    public static void openBatterySettings(Context ctx) {
        try {
            Intent intent = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
        } catch (Throwable t) {
            try {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.parse("package:" + ctx.getPackageName()));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(intent);
            } catch (Throwable ignored) {
            }
        }
    }
}
