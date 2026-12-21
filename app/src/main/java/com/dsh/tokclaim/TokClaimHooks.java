package com.dsh.tokclaim;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class TokClaimHooks {
    private static final String TAG = "TokClaimLSP";
    private static Context sContext;
    private static ClassLoader sHostLoader;
    private static String sProcessName = "";
    private static String sHostVersion = "";
    private static volatile Object sProxy;
    private static final Object sClaimLock = new Object();
    private static boolean sPending;
    private static String sPendingToken = "";
    private static String sPendingSource = "";
    private static String sLastWakeNonce = "";
    private static String sLastPingNonce = "";
    private static String sLastSpeedNonce = "";
    private static String sLastSimplifyNonce = "";
    private static final AtomicBoolean sRunning = new AtomicBoolean(false);

    /*
     * 定时心跳，参考 byd-lsp 的 SignScheduler：
     * - 进程启动后 8 秒先检查一次（启动补签）；
     * - 之后每 60 秒检查一次；
     * - 定时点 01:00 / 07:00 / 16:00 / 22:00，只取今天已经过的最晚一个；
     * - 失败按 1/3/10/30/60 分钟退避，重试窗口 1 小时；
     * - 进程被杀后 App 侧 AppAlarm 到点会再来唤醒。
     */
    private static final int[] SCHEDULE_SLOTS = {1, 7, 16, 22};
    private static final long SCHED_TICK_MS = 60_000L;
    private static final long SCHED_FIRST_TICK_MS = 8_000L;
    private static final long[] RETRY_MINUTES = {1, 3, 10, 30, 60};
    private static final long RETRY_WINDOW_MS = 60 * 60_000L;
    private static final int MAX_TRIES = 12;
    private static final String SCHED_PREFS = "tokclaim_hook_sched";
    private static final String TOKEN_PREFS = "tokclaim_hook_token";
    private static final String DAILY_PREFS = "tokclaim_daily";
    private static volatile Handler sSchedHandler;
    private static boolean sSchedStarted = false;
    private static volatile boolean sSchedWaiting = false;
    private static volatile String sObservedUid = "";
    private static volatile boolean sRetryAfterRun = false;
    private static String sRetrySource = "account";

    private static boolean sPendingScheduled = false;
    private static int sPendingSlot = -1;
    private static String sPendingDate = "";
    private static int sPendingTries = 0;

    private static boolean sClaimSuccess = false;
    private static boolean sClaimRetryable = true;
    private static String sClaimReason = "";

    private TokClaimHooks() {
    }

    static void init(Context context, String processName, XC_LoadPackage.LoadPackageParam lpparam) {
        if (context == null) {
            return;
        }
        sContext = context;
        sHostLoader = context.getClassLoader();
        sProcessName = processName == null ? "" : processName;
        if (!Contract.ALIPAY_PACKAGE.equals(sProcessName)) {
            return;
        }
        sHostVersion = getHostVersion(context);
        try {
            SpeedMode.reportStatus(context, lpparam);
        } catch (Throwable t) {
            XposedBridge.log(TAG + " speed mode: " + t);
            log("[speed] 极速模式加载异常：" + t);
        }
        try {
            SimplifyMode.attach(context);
        } catch (Throwable t) {
            XposedBridge.log(TAG + " simplify attach: " + t);
            log("[simplify] 简洁模式挂载异常：" + t);
        }
        try {
            installRpcHook();
        } catch (Throwable t) {
            XposedBridge.log(TAG + " rpc hook: " + t);
            log("[hook] 安装 RPC Hook 失败：" + t);
        }
        try {
            installReceiverHooks();
        } catch (Throwable t) {
            XposedBridge.log(TAG + " receiver hooks: " + t);
            log("[hook] 安装唤醒 Hook 失败：" + t);
        }
        log("[hook] 已加载（支付宝主进程，版本 " + sHostVersion + "），打开支付宝/切换账号时自动执行");
        hookAccountSwitch();
        // 等支付宝启动完成、登录态/RPC 就绪后再试，避免在 Application.attach 太早。
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                requestDailyClaim("open");
            }
        }, 3000L);
    }

    /**
     * 打开支付宝 / 切换账号自动领取一次；今日该账号已经成功则跳过。
     * 成功码：00104063、00104058，另保留原有 success=true / 00100000。
     */
    /** 首页回到前台时也触发一次（覆盖支付宝进程未被杀、只是切回前台的情况）。 */
    public static void onAlipayOpen() {
        if (sContext == null) {
            return;
        }
        requestDailyClaim("open");
    }

    private static void requestDailyClaim(String source) {
        synchronized (sClaimLock) {
            if (sRunning.get()) {
                sRetryAfterRun = true;
                sRetrySource = source;
                log("[claim] 领取进行中，稍后再补 " + source);
                return;
            }
            if (sPending) {
                log("[claim] 已有待执行领取，忽略 " + source);
                return;
            }
            sPendingToken = getScheduledToken();
            sPendingSource = source;
            sPendingScheduled = false;
            sPendingSlot = -1;
            sPendingDate = "";
            sPendingTries = 0;
            sPending = true;
        }
        log("[claim] 触发自动领取 source=" + source);
        maybeStartClaim();
    }

    /**
     * 被动观察支付宝自己调用 getUserId，账号变化时触发一次领取。
     * 不主动调用 getUserId，避免 v1.12 换号检测白屏那种在 Tab 构建期间触发问题。
     */
    private static void hookAccountSwitch() {
        String[] classes = {
                "com.alipay.mobile.quinox.splash.loginguide.utils.CommonUtils",
                "com.alipay.mobile.tablauncher.util.TLCommonUtils"
        };
        for (String name : classes) {
            try {
                Class<?> cls = XposedHelpers.findClassIfExists(name, sHostLoader);
                if (cls == null) {
                    continue;
                }
                XposedBridge.hookAllMethods(cls, "getUserId", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object v = param.getResult();
                            if (v == null) {
                                return;
                            }
                            String uid = String.valueOf(v);
                            if (TextUtils.isEmpty(uid)) {
                                return;
                            }
                            boolean changed = false;
                            synchronized (sClaimLock) {
                                if (sObservedUid.isEmpty()) {
                                    sObservedUid = uid;
                                    return;
                                }
                                if (!uid.equals(sObservedUid)) {
                                    sObservedUid = uid;
                                    changed = true;
                                }
                            }
                            if (changed) {
                                log("[hook] 检测到支付宝切换账号 uid=" + uid);
                                new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        requestDailyClaim("account");
                                    }
                                }, 1500L);
                            }
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + " account switch: " + t);
                        }
                    }
                });
            } catch (Throwable t) {
                XposedBridge.log(TAG + " hook getUserId " + name + ": " + t);
            }
        }
    }

    private static boolean isSuccessToday(String uid) {
        if (TextUtils.isEmpty(uid) || sContext == null) {
            return false;
        }
        try {
            SharedPreferences p = sContext.getSharedPreferences(DAILY_PREFS,
                    Context.MODE_PRIVATE);
            String day = dayKey(Calendar.getInstance());
            if (!day.equals(p.getString("day", ""))) {
                return false;
            }
            String uids = p.getString("uids", "");
            return ("," + uids + ",").contains("," + uid + ",");
        } catch (Throwable t) {
            return false;
        }
    }

    private static void markSuccessToday(String uid) {
        if (TextUtils.isEmpty(uid) || sContext == null) {
            return;
        }
        try {
            SharedPreferences p = sContext.getSharedPreferences(DAILY_PREFS,
                    Context.MODE_PRIVATE);
            String day = dayKey(Calendar.getInstance());
            String uids = p.getString("uids", "");
            if (!day.equals(p.getString("day", ""))) {
                uids = "";
            }
            if (!("," + uids + ",").contains("," + uid + ",")) {
                uids = uids.isEmpty() ? uid : (uids + "," + uid);
            }
            p.edit().putString("day", day).putString("uids", uids).apply();
        } catch (Throwable ignored) {
        }
    }

    private static void installRpcHook() {
        XposedHelpers.findAndHookMethod(
                "com.alipay.mobile.common.rpc.RpcInvocationHandler", sHostLoader, "invoke",
                Object.class, Method.class, Object[].class, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object methodObj = param.args[1];
                            if (!(methodObj instanceof Method)) {
                                return;
                            }
                            Method method = (Method) methodObj;
                            if (!"executeRPC".equals(method.getName())) {
                                return;
                            }
                            Object proxy = param.args[0];
                            if (proxy == null) {
                                return;
                            }
                            boolean first = sProxy == null;
                            sProxy = proxy;
                            if (first) {
                                log("[hook] 已捕获 SimpleRpcService 代理");
                            }
                            maybeStartClaim();
                        } catch (Throwable t) {
                            XposedBridge.log(TAG + " rpc callback: " + t);
                        }
                    }
                });
    }

    private static void installReceiverHooks() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread", false, sHostLoader);
            for (Method method : at.getDeclaredMethods()) {
                if (!"handleReceiver".equals(method.getName())
                        || method.getParameterTypes().length != 1) {
                    continue;
                }
                try {
                    XposedBridge.hookMethod(method, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                handleReceiverData(param.args[0]);
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + " handleReceiver: " + t);
                            }
                        }
                    });
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            XposedBridge.log(TAG + " ActivityThread.handleReceiver: " + t);
        }
        try {
            XposedHelpers.findAndHookMethod(
                    "com.alipay.mobile.base.notification.widget.ButtonBroadcastReceiver",
                    sHostLoader, "onReceive", Context.class, Intent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (param.args[1] instanceof Intent) {
                                    receiveIntent((Intent) param.args[1]);
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + " wake receiver: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + " ButtonBroadcastReceiver: " + t);
        }
    }

    private static void handleReceiverData(Object data) {
        if (data == null) {
            return;
        }
        try {
            Object intentObj = XposedHelpers.getObjectField(data, "intent");
            if (intentObj instanceof Intent) {
                receiveIntent((Intent) intentObj);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void receiveIntent(Intent intent) {
        if (intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Contract.ACTION_WAKE.equals(action)
                && !Contract.ACTION_RUN.equals(action)
                && !Contract.ACTION_SPEED.equals(action)
                && !Contract.ACTION_SIMPLIFY.equals(action)
                && !Contract.ACTION_PING.equals(action)) {
            return;
        }
        if (!Contract.HANDSHAKE.equals(intent.getStringExtra(Contract.EXTRA_HANDSHAKE))) {
            return;
        }
        String nonce = intent.getStringExtra(Contract.EXTRA_NONCE);
        if (Contract.ACTION_SPEED.equals(action)) {
            if (nonce != null) {
                synchronized (sClaimLock) {
                    if (nonce.equals(sLastSpeedNonce)) {
                        return;
                    }
                    sLastSpeedNonce = nonce;
                }
            }
            boolean enabled = intent.getBooleanExtra(Contract.EXTRA_ENABLED, true);
            boolean old = SpeedMode.isEnabled(sContext);
            SpeedMode.setEnabled(sContext, enabled);
            if (old != enabled) {
                log("[speed] 极速模式设置已同步：" + (enabled ? "开" : "关")
                        + "（重启支付宝后生效）");
            }
            return;
        }
        if (Contract.ACTION_SIMPLIFY.equals(action)) {
            if (nonce != null) {
                synchronized (sClaimLock) {
                    if (nonce.equals(sLastSimplifyNonce)) {
                        return;
                    }
                    sLastSimplifyNonce = nonce;
                }
            }
            boolean enabled = intent.getBooleanExtra(Contract.EXTRA_ENABLED, false);
            boolean old = SimplifyMode.isEnabled(sContext);
            SimplifyMode.setEnabled(sContext, enabled);
            if (old != enabled) {
                log("[simplify] 简洁模式设置已同步：" + (enabled ? "开" : "关"));
            }
            return;
        }
        if (Contract.ACTION_PING.equals(action)) {
            if (nonce != null) {
                synchronized (sClaimLock) {
                    if (nonce.equals(sLastPingNonce)) {
                        return;
                    }
                    sLastPingNonce = nonce;
                }
            }
            log("[hook] pong：模块已加载");
            return;
        }
        if (nonce != null) {
            synchronized (sClaimLock) {
                if (nonce.equals(sLastWakeNonce)) {
                    return;
                }
                sLastWakeNonce = nonce;
            }
        }
        String token = intent.getStringExtra(Contract.EXTRA_TOKEN);
        if (!TextUtils.isEmpty(token)) {
            storeScheduledToken(token);
        }
        String source = intent.getStringExtra(Contract.EXTRA_SOURCE);
        if (TextUtils.isEmpty(source)) {
            source = "manual";
        }
        if (Contract.ACTION_RUN.equals(action)) {
            log("[hook] 收到手动执行 source=" + source);
            if (isClaimBusy()) {
                log("[hook] 当前已有领取在执行，忽略这次手动请求");
                return;
            }
            synchronized (sClaimLock) {
                sPendingToken = token;
                sPendingSource = source;
                sPendingScheduled = false;
                sPendingSlot = -1;
                sPendingDate = "";
                sPendingTries = 0;
                sPending = true;
            }
            maybeStartClaim();
            return;
        }
        // 旧定时链路的 ACTION_WAKE 已废弃；只在打开支付宝或切换账号时触发。
        log("[hook] 收到旧后台唤醒 source=" + source + "（定时任务已删除，忽略）");
    }

    private static void startScheduler() {
        if (sSchedStarted) {
            return;
        }
        sSchedStarted = true;
        try {
            HandlerThread thread = new HandlerThread("tokclaim-hook-sched");
            thread.start();
            final Handler handler = new Handler(thread.getLooper());
            sSchedHandler = handler;
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        schedulerTick();
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + " scheduler tick: " + t);
                        log("[scheduler] 心跳异常：" + t);
                    } finally {
                        handler.postDelayed(this, SCHED_TICK_MS);
                    }
                }
            }, SCHED_FIRST_TICK_MS);
            log("[scheduler] 定时心跳已启动：每天 01:00 / 07:00 / 16:00 / 22:00（各定时点独立；到点继续执行，启动补签 + 失败退避）");
        } catch (Throwable t) {
            XposedBridge.log(TAG + " start scheduler: " + t);
            log("[scheduler] 启动失败：" + t);
        }
    }

    private static void schedulerWake() {
        final Handler handler = sSchedHandler;
        if (handler != null) {
            handler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        schedulerTick();
                    } catch (Throwable t) {
                        XposedBridge.log(TAG + " scheduler wake: " + t);
                    }
                }
            });
        }
    }

    private static void schedulerTick() {
        try {
            if (sSchedWaiting || sRunning.get()) {
                return;
            }
            synchronized (sClaimLock) {
                if (sPending) {
                    return;
                }
            }
            if (sProxy == null) {
                return;
            }
            Calendar now = Calendar.getInstance();
            int nowMinute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE);
            int due = -1;
            for (int slot : SCHEDULE_SLOTS) {
                if (nowMinute >= slot * 60) {
                    due = slot;
                }
            }
            if (due < 0) {
                return;
            }
            String date = dayKey(now);
            String state = slotState(date, due);
            if ("done".equals(state) || "skip".equals(state)) {
                return;
            }
            long nowMs = now.getTimeInMillis();
            if ("retry".equals(state)) {
                long nextAt = slotNextRetryAt(date, due);
                if (nextAt > 0 && nowMs < nextAt) {
                    return;
                }
            }
            long firstAt = slotFirstAt(date, due);
            if (firstAt > 0 && nowMs - firstAt > RETRY_WINDOW_MS) {
                finishSlot(date, due, "done", slotNote(date, due));
                log("[scheduler] 定时点 " + hhmm(due)
                        + " 补签窗口（1 小时）已过，今天不再重试 —— 下一个定时点会重新尝试");
                return;
            }
            int prevTries = slotTries(date, due);
            int tries = beginSlotAttempt(date, due, nowMs + retryDelayAfter(prevTries));
            sSchedWaiting = true;
            if (tries == 1) {
                log("[scheduler] 定时点 " + hhmm(due) + " 已到，开始自动领取");
            } else {
                log("[scheduler] 补签 " + hhmm(due) + " 定时点（第 " + tries + " 次尝试）");
            }
            requestScheduledClaim(due, date, tries);
        } catch (Throwable t) {
            XposedBridge.log(TAG + " scheduler tick: " + t);
            log("[scheduler] 心跳异常：" + t);
        }
    }

    private static void requestScheduledClaim(int slot, String date, int tries) {
        synchronized (sClaimLock) {
            sPendingToken = getScheduledToken();
            sPendingSource = "auto-" + slot;
            sPendingScheduled = true;
            sPendingSlot = slot;
            sPendingDate = date;
            sPendingTries = tries;
            sPending = true;
        }
        sSchedWaiting = true;
        maybeStartClaim();
    }

    private static boolean isClaimBusy() {
        synchronized (sClaimLock) {
            if (sPending) {
                return true;
            }
        }
        return sRunning.get() || sSchedWaiting;
    }

    private static void maybeStartClaim() {
        final Object proxy;
        final String token;
        final String source;
        final boolean scheduled;
        final int slot;
        final String date;
        final int tries;
        synchronized (sClaimLock) {
            if (!sPending) {
                return;
            }
            Object p = sProxy;
            if (p == null) {
                return;
            }
            if (sRunning.get()) {
                return;
            }
            if (!sRunning.compareAndSet(false, true)) {
                return;
            }
            proxy = p;
            token = sPendingToken;
            source = sPendingSource;
            scheduled = sPendingScheduled;
            slot = sPendingSlot;
            date = sPendingDate;
            tries = sPendingTries;
            sPending = false;
        }
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    doClaim(proxy, token, source);
                } catch (Throwable t) {
                    sClaimSuccess = false;
                    sClaimRetryable = true;
                    sClaimReason = String.valueOf(t);
                    log("[claim] ERR " + t);
                } finally {
                    handleClaimResult(sClaimSuccess, sClaimRetryable, sClaimReason,
                            scheduled, slot, date, tries);
                    sRunning.set(false);
                    boolean retry;
                    String retrySource;
                    synchronized (sClaimLock) {
                        retry = sRetryAfterRun;
                        sRetryAfterRun = false;
                        retrySource = sRetrySource;
                    }
                    if (retry) {
                        requestDailyClaim(retrySource);
                    }
                    maybeStartClaim();
                }
            }
        }, "tokclaim-claim");
        thread.start();
    }

    private static void handleClaimResult(boolean success, boolean retryable, String reason,
                                          boolean scheduled, int slot, String date, int tries) {
        if (!scheduled) {
            log("[claim] 本次执行结果：" + (success ? "成功" : "失败")
                    + (TextUtils.isEmpty(reason) ? "" : "（" + reason + "）"));
            return;
        }
        sSchedWaiting = false;
        if (success) {
            finishSlot(date, slot, "done", "成功");
            log("[scheduler] 定时点 " + hhmm(slot) + " 领取成功");
            return;
        }
        if (!retryable) {
            finishSlot(date, slot, "done", reason);
            log("[scheduler] 定时点 " + hhmm(slot) + " 失败且重试无意义（" + reason
                    + "），今天不再尝试");
            return;
        }
        if (tries >= MAX_TRIES) {
            finishSlot(date, slot, "done", reason);
            log("[scheduler] 定时点 " + hhmm(slot) + " 已尝试 " + tries
                    + " 次仍未成功（" + reason + "），今天不再重试");
            return;
        }
        long delay = retryDelayAfter(tries);
        scheduleSlotRetry(date, slot, System.currentTimeMillis() + delay, reason);
        log("[scheduler] 定时点 " + hhmm(slot) + " 未成功（" + reason + "），"
                + (delay / 60_000L) + " 分钟后补签（第 " + tries + " 次尝试）");
    }

    private static long retryDelayAfter(int tries) {
        int i = Math.min(Math.max(tries, 1), RETRY_MINUTES.length) - 1;
        return RETRY_MINUTES[i] * 60_000L;
    }

    private static String dayKey(Calendar now) {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(now.getTimeInMillis()));
    }

    private static String hhmm(int slot) {
        return String.format(Locale.US, "%02d:00", slot);
    }

    private static String roundKey(String date, int slot) {
        return date + "_" + slot;
    }

    private static SharedPreferences schedPrefs() {
        return sContext.getSharedPreferences(SCHED_PREFS, Context.MODE_PRIVATE);
    }

    private static String slotState(String date, int slot) {
        return schedPrefs().getString("state_" + roundKey(date, slot), "");
    }

    private static int slotTries(String date, int slot) {
        return schedPrefs().getInt("tries_" + roundKey(date, slot), 0);
    }

    private static long slotFirstAt(String date, int slot) {
        return schedPrefs().getLong("first_" + roundKey(date, slot), 0L);
    }

    private static long slotNextRetryAt(String date, int slot) {
        return schedPrefs().getLong("next_" + roundKey(date, slot), 0L);
    }

    private static String slotNote(String date, int slot) {
        return schedPrefs().getString("note_" + roundKey(date, slot), "");
    }

    private static int beginSlotAttempt(String date, int slot, long nextRetryAt) {
        synchronized (sClaimLock) {
            SharedPreferences p = schedPrefs();
            int tries = p.getInt("tries_" + roundKey(date, slot), 0) + 1;
            long first = p.getLong("first_" + roundKey(date, slot), 0L);
            if (first <= 0) {
                first = System.currentTimeMillis();
            }
            p.edit()
                    .putInt("tries_" + roundKey(date, slot), tries)
                    .putLong("first_" + roundKey(date, slot), first)
                    .putString("state_" + roundKey(date, slot), "retry")
                    .putLong("next_" + roundKey(date, slot), nextRetryAt)
                    .putString("note_" + roundKey(date, slot), "")
                    .apply();
            return tries;
        }
    }

    private static void scheduleSlotRetry(String date, int slot, long nextAt, String note) {
        synchronized (sClaimLock) {
            schedPrefs().edit()
                    .putString("state_" + roundKey(date, slot), "retry")
                    .putLong("next_" + roundKey(date, slot), nextAt)
                    .putString("note_" + roundKey(date, slot), note == null ? "" : note)
                    .apply();
        }
    }

    private static void finishSlot(String date, int slot, String state, String note) {
        synchronized (sClaimLock) {
            schedPrefs().edit()
                    .putString("state_" + roundKey(date, slot), state)
                    .putLong("next_" + roundKey(date, slot), 0L)
                    .putString("note_" + roundKey(date, slot), note == null ? "" : note)
                    .apply();
        }
    }

    private static String getScheduledToken() {
        // 设置界面已移除吱口令；定时领取始终使用内置的已测试口令。
        return Contract.DEFAULT_TOKEN;
    }

    private static void storeScheduledToken(String token) {
        // 兼容旧调用：不再保存外部传入的吱口令。
    }

    private static void doClaim(Object proxy, String searchToken, String source) {
        log("[claim] ==== 开始静默领取（" + source + "） ====");
        sClaimSuccess = false;
        sClaimRetryable = true;
        sClaimReason = "未完成";
        try {
            Class<?> laaCls = Class.forName(
                    "com.alipay.mobile.framework.LauncherApplicationAgent", false, sHostLoader);
            Object laa = XposedHelpers.getStaticObjectField(laaCls, "sInstance");
            if (laa == null) {
                log("[claim] LauncherApplicationAgent.sInstance 为空，放弃本次");
                sClaimReason = "sInstance 为空";
                return;
            }
            Object mac = XposedHelpers.getObjectField(laa, "mMicroApplicationContext");
            if (mac == null) {
                log("[claim] mMicroApplicationContext 为空，放弃本次");
                sClaimReason = "mMicroApplicationContext 为空";
                return;
            }
            Object rpc = XposedHelpers.callMethod(mac, "findServiceByInterface",
                    "com.alipay.mobile.framework.service.common.RpcService");

            String uid = "";
            try {
                Object auth = XposedHelpers.callMethod(mac, "findServiceByInterface",
                        "com.alipay.mobile.framework.service.ext.security.AuthService");
                Object userInfo = XposedHelpers.callMethod(auth, "getUserInfo");
                Object userId = XposedHelpers.getObjectField(userInfo, "userId");
                if (userId != null) {
                    uid = String.valueOf(userId);
                }
            } catch (Throwable t) {
                log("[claim] 取 uid err " + t);
            }
            log("[claim] 当前登录 uid = " + uid);
            if (!TextUtils.isEmpty(uid)) {
                synchronized (sClaimLock) {
                    if (sObservedUid.isEmpty()) {
                        sObservedUid = uid;
                    }
                }
                if (isSuccessToday(uid)) {
                    sClaimSuccess = true;
                    sClaimRetryable = false;
                    sClaimReason = "今日已成功";
                    log("[claim] 今日已成功（uid=" + uid + "），跳过自动领取");
                    return;
                }
            }

            Class<?> searchCls = Class.forName(
                    "com.alipay.nxsearch.biz.service.impl.search.NxSearchHybridSearchFacade",
                    false, sHostLoader);
            Object searchProxy = XposedHelpers.callMethod(rpc, "getPBRpcProxy", searchCls);
            Class<?> requestCls = Class.forName(
                    "com.alipay.nxsearch.common.service.facade.hybird.MSearchRequestHybirdPB",
                    false, sHostLoader);
            Object request = XposedHelpers.newInstance(requestCls);
            XposedHelpers.setObjectField(request, "sceneCode", "globalSearchScene");
            XposedHelpers.setObjectField(request, "query", searchToken);
            XposedHelpers.setObjectField(request, "uid", uid);
            XposedHelpers.setObjectField(request, "groupOut", "global_merchant");
            XposedHelpers.setObjectField(request, "page", Integer.valueOf(0));
            XposedHelpers.setObjectField(request, "pageSize", Integer.valueOf(20));
            XposedHelpers.setObjectField(request, "searchId", UUID.randomUUID().toString());
            XposedHelpers.setObjectField(request, "sessionId", UUID.randomUUID().toString());
            XposedHelpers.setObjectField(request, "searchSrc", "common");
            Class<?> mapCls = Class.forName(
                    "com.alipay.nxsearch.common.service.facade.hybird.MapStringString",
                    false, sHostLoader);
            Class<?> fastJsonCls = Class.forName("com.alibaba.fastjson.JSON", false, sHostLoader);
            Object searchMap = fastJsonCls.getMethod("parseObject", String.class, Class.class)
                    .invoke(null, buildSearchMapJson(), mapCls);
            XposedHelpers.setObjectField(request, "paramsMap", searchMap);

            Object searchResult = XposedHelpers.callMethod(searchProxy, "search", request);
            Object feedInfo = XposedHelpers.getObjectField(searchResult, "feedInfo");
            Object feedsObj = XposedHelpers.getObjectField(feedInfo, "feeds");
            if (!(feedsObj instanceof List) || ((List<?>) feedsObj).isEmpty()) {
                log("[claim] 搜索无结果（口令可能失效）");
                sClaimRetryable = false;
                sClaimReason = "搜索无结果（口令可能失效）";
                return;
            }
            Object feed = ((List<?>) feedsObj).get(0);
            Object apObj = XposedHelpers.getObjectField(feed, "actionParam");
            String actionParam = apObj == null ? "" : String.valueOf(apObj);
            log("[claim] name = " + XposedHelpers.getObjectField(feed, "name")
                    + " / desc = " + XposedHelpers.getObjectField(feed, "desc"));
            log("[claim] actionParam = " + actionParam);

            int urlIndex = actionParam.indexOf("url=");
            if (urlIndex < 0) {
                log("[claim] actionParam 中没有 url=");
                sClaimRetryable = false;
                sClaimReason = "actionParam 中没有 url=";
                return;
            }
            String h5raw = actionParam.substring(urlIndex + 4);
            String tail = "";
            int amp = h5raw.indexOf('&');
            if (amp > 0) {
                tail = h5raw.substring(amp + 1);
                h5raw = h5raw.substring(0, amp);
            }
            log("[claim] H5 = " + URLDecoder.decode(h5raw, "utf-8"));

            String bizCode = "";
            int bizIndex = tail.indexOf("bizCode=");
            if (bizIndex >= 0) {
                String t2 = tail.substring(bizIndex + 8);
                int end = t2.indexOf('&');
                if (end > 0) {
                    t2 = t2.substring(0, end);
                }
                bizCode = t2;
            }
            log("[claim] bizCode = " + bizCode);

            Map<String, String> h5params = new HashMap<>();
            for (String seg : h5raw.split("%26")) {
                int eq = seg.indexOf("%3D");
                if (eq > 0) {
                    h5params.put(seg.substring(0, eq), seg.substring(eq + 3));
                }
            }
            String h5Token = safe(h5params.get("token"));
            String shareId = safe(h5params.get("shareId"));
            String campStr = safe(h5params.get("campStr"));
            String ctype = safe(h5params.get("c_stype"));
            String refer = h5raw;
            log("[claim] token=" + h5Token + " shareId=" + shareId
                    + " c_stype=" + ctype);

            String sign = safe(h5params.get("sign"));
            try {
                JSONArray snsReq = new JSONArray();
                JSONObject snsItem = new JSONObject();
                snsItem.put("appletInfo", campStr);
                snsItem.put("shareId", shareId);
                snsReq.put(snsItem);
                Object signResp = XposedHelpers.callMethod(proxy, "executeRPC",
                        Contract.OPS_SIGN, snsReq.toString());
                log("[claim] sns.sign RESP = " + signResp);
                if (signResp != null) {
                    JSONObject jo = new JSONObject(String.valueOf(signResp));
                    if (jo.has("sign") && !jo.isNull("sign")) {
                        sign = URLEncoder.encode(String.valueOf(jo.get("sign")), "utf-8");
                        log("[claim] sign(URL 编码后) = " + sign);
                    }
                }
            } catch (Throwable t) {
                log("[claim] sns.sign ERR " + t);
            }

            JSONObject lbs = new JSONObject();
            lbs.put("accuracy", 30);
            lbs.put("altitude", 0);
            lbs.put("bearing", 0);
            lbs.put("ccode", "0779");
            lbs.put("city", "北海市");
            lbs.put("cityAdcode", "450500");
            lbs.put("country", "中国");
            lbs.put("countryCode", "156");
            lbs.put("district", "铁山港区");
            lbs.put("districtAdcode", "450512");
            lbs.put("fromWifi", 0);
            lbs.put("latitude", 21.598732);
            lbs.put("locationTime", System.currentTimeMillis());
            lbs.put("locationType", "wifi");
            lbs.put("longitude", 109.44588);
            lbs.put("province", "广西壮族自治区");
            lbs.put("provinceAdcode", "450000");
            lbs.put("speed", 0);

            JSONObject ext = new JSONObject();
            ext.put("RT_LBS_INFO", lbs);
            ext.put("bizCode", safe(bizCode));
            ext.put("bizType", "REDPACKET_NORMAL");
            ext.put("isOpenNFC", "Y");
            ext.put("isSupportNFC", "Y");
            ext.put("pid", "");
            ext.put("qrCodeValue", h5Token);
            ext.put("shareId", shareId);
            ext.put("snsLaunchType", ctype);

            JSONObject item = new JSONObject();
            item.put("appletInfo", campStr);
            item.put("extInfo", ext);
            item.put("fifthVersion", "N");
            item.put("limit", 18);
            item.put("refer", refer);
            item.put("shareId", shareId);
            item.put("sign", sign);
            JSONArray payload = new JSONArray();
            payload.put(item);
            String body = payload.toString();
            log("[claim] payload = " + body);

            Object claimResp = XposedHelpers.callMethod(proxy, "executeRPC",
                    Contract.OPS_CLAIM, body);
            log("[claim] 领取 RESP = " + claimResp);
            classifyClaimResponse(claimResp);
            if (sClaimSuccess && !TextUtils.isEmpty(uid)) {
                markSuccessToday(uid);
                log("[claim] 今日成功已记录 uid=" + uid);
            }
            log("[claim] ==== 本次领取流程结束 ====");
        } catch (Throwable t) {
            sClaimSuccess = false;
            sClaimRetryable = true;
            sClaimReason = String.valueOf(t);
            log("[claim] ERR " + t);
        }
    }

    private static void classifyClaimResponse(Object claimResp) {
        if (claimResp == null) {
            sClaimSuccess = false;
            sClaimRetryable = true;
            sClaimReason = "领取返回空";
            return;
        }
        try {
            JSONObject jo = new JSONObject(String.valueOf(claimResp));
            String code = jo.optString("errorCode", "");
            String msg = jo.optString("errorMsg", "");
            boolean ok = jo.optBoolean("success", false)
                    || "00100000".equals(code)
                    || "00104063".equals(code)
                    || "00104058".equals(code);
            sClaimSuccess = ok;
            sClaimRetryable = !ok && !isBusinessError(code);
            sClaimReason = TextUtils.isEmpty(msg) ? code : (msg + (TextUtils.isEmpty(code) ? "" : "(" + code + ")"));
        } catch (Throwable t) {
            sClaimSuccess = false;
            sClaimRetryable = true;
            sClaimReason = String.valueOf(t);
        }
    }

    private static boolean isBusinessError(String code) {
        if (code == null) {
            return false;
        }
        return "00104032".equals(code)
                || "00104058".equals(code)
                || "00104063".equals(code)
                || "10001093".equals(code)
                || "001040982".equals(code);
    }

    private static String buildSearchMapJson() {
        String version = sHostVersion == null ? "" : sHostVersion;
        version = version.replace("\\", "\\\\").replace("\"", "\\\"");
        return "{\"entries\":["
                + "{\"key\":\"actionSrc\",\"value\":\"hometab\"},"
                + "{\"key\":\"actionSrcV2\",\"value\":\"hometab\"},"
                + "{\"key\":\"client_os\",\"value\":\"android\"},"
                + "{\"key\":\"client_version\",\"value\":\"" + version + "\"},"
                + "{\"key\":\"appMode\",\"value\":\"normal\"},"
                + "{\"key\":\"isScheme\",\"value\":\"false\"},"
                + "{\"key\":\"isStartFromExternal\",\"value\":\"false\"}"
                + "]}";
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String getHostVersion(Context context) {
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(Contract.ALIPAY_PACKAGE, 0);
            return info.versionName == null ? "" : info.versionName;
        } catch (Throwable t) {
            return "";
        }
    }

    static void log(String line) {
        if (line == null) {
            return;
        }
        try {
            XposedBridge.log(TAG + " " + line);
        } catch (Throwable ignored) {
        }
        try {
            if (sContext == null) {
                return;
            }
            Intent intent = new Intent(Contract.ACTION_LOG);
            intent.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            intent.setComponent(new ComponentName(Contract.MODULE_PACKAGE, Contract.LOG_RECEIVER));
            intent.putExtra(Contract.EXTRA_HANDSHAKE, Contract.HANDSHAKE);
            intent.putExtra(Contract.EXTRA_LINE, line);
            sContext.sendBroadcast(intent);
        } catch (Throwable ignored) {
        }
    }
}
