package com.dsh.tokclaim;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 简洁模式：移植 LSPilot 的 AlipaySimplify 插件。
 *
 * 开启后：
 *  1. 底部 Tab 只保留首页(20000002) + 我的(20000004)
 *  2. AI 入口全部关闭
 *  3. “我的页管理”全部关闭（queryAppConfigInfo 时修改服务端 + 本地）
 *  4. 视频页管理关闭（AlipayLifeTabControlFlag=F）
 *
 * 关闭时做反向操作：恢复 Tab 列表、撤掉 AI/我的页强制、尝试把“我的页管理”的
 * 原开关打开、把视频页开关恢复为原状态。
 *
 * 注意：服务端的“我的页管理”恢复依赖 openAppIds；如果支付宝服务端不认这个字段，
 * 仍需要在“我的 → 设置 → 我的页管理”里手动把开关打开。Tab / AI / 视频是即时的。
 */
public final class SimplifyMode {
    private static final String TAG = "TokClaimLSP";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_MINE_IDS = "mine_ids";
    private static final String KEY_VIDEO_CLOSED = "video_closed";
    private static final String KEY_MINE_MODEL = "mine_original_model";
    private static final String KEY_MIGRATED = "migrated_1_5";
    private static final String KEY_MINE_ALL = "mine_all_switches";
    private static final String KEY_VIDEO_RESTORE = "video_restore_pending";
    private static final String[] KEEP_IDS = {"20000002", "20000004"};

    private static volatile boolean sEnabled;
    private static boolean sEarlyAttempted;
    private static boolean sHooksInstalled;
    private static ClassLoader sLoader;
    private static Context sContext;
    private static Handler sHandler;

    private static Class<?> sDaoClass;
    private static volatile Object sTabList;
    private static volatile Object sFragment;
    private static volatile List<Object> sOriginalTabs;
    private static volatile Object sAiTabView;

    private static final AtomicBoolean sArmed = new AtomicBoolean(false);
    private static final AtomicBoolean sRefreshing = new AtomicBoolean(false);
    private static final AtomicBoolean sRefreshDone = new AtomicBoolean(false);
    private static volatile boolean sForceOptimize;

    private static Object sMineCompanion;
    private static volatile boolean sMineLocalHooked;
    private static volatile boolean sMineRpcHooked;
    private static int sMineHookRetries;
    private static final LinkedHashSet<String> sMineOriginalIds = new LinkedHashSet<>();
    private static final LinkedHashSet<String> sMineAllSwitches = new LinkedHashSet<>();
    private static final LinkedHashSet<String> sMineClosedIds = new LinkedHashSet<>();
    private static Boolean sVideoOriginallyClosed;
    private static volatile String sMineOriginalModel;

    private static final Object LOCK = new Object();

    private SimplifyMode() {
    }

    // ---------------------------------------------------------------------
    // 生命周期
    // ---------------------------------------------------------------------

    /** 在 LSPosed 的 handleLoadPackage 阶段尽早挂 Hook（此时还没有 Context）。 */
    public static void installAtLoad(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || sEarlyAttempted) {
            return;
        }
        if (!isMainProcess(lpparam)) {
            return;
        }
        sEarlyAttempted = true;
        sLoader = lpparam.classLoader;
        sEnabled = isEnabledEarly();
        installHooks();
        XposedBridge.log("TokClaimLSP simplify: loaded at load, enabled=" + sEnabled);
    }

    /** TokClaimHooks 拿到支付宝 Context 后调用。 */
    public static void attach(Context context) {
        if (context == null) {
            return;
        }
        sContext = context;
        sHandler = new Handler(Looper.getMainLooper());
        if (sLoader == null) {
            sLoader = context.getClassLoader();
        }
        if (!sHooksInstalled) {
            installHooks();
        }
        hookMine();
        if (!sMineLocalHooked || !sMineRpcHooked) {
            sHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (sContext == null || sMineHookRetries++ >= 8) {
                        return;
                    }
                    hookMine();
                    if ((!sMineLocalHooked || !sMineRpcHooked) && sHandler != null) {
                        sHandler.postDelayed(this, 3000L);
                    }
                }
            }, 2000L);
        }
        if (!sEarlyAttempted) {
            sEnabled = isEnabled(context);
        }
        try {
            SharedPreferences p = context.getSharedPreferences(
                    Contract.SIMPLIFY_PREFS, Context.MODE_PRIVATE);
            if (!p.contains(KEY_MIGRATED)) {
                p.edit().putBoolean(KEY_MIGRATED, true)
                        .putBoolean(KEY_ENABLED, true).apply();
                sEnabled = true;
            }
        } catch (Throwable ignored) {
        }
        if (sEnabled) {
            loadRestoreState();
            Object tabList = currentTabList();
            if (tabList != null) {
                trimTabsIfEnabled(tabList, "attach");
            }
            if (sFragment != null) {
                armAndRefresh(sFragment, "attach");
            } else {
                scheduleFallback();
            }
            scheduleVideoPush();
        } else {
            try {
                SharedPreferences p = context.getSharedPreferences(
                        Contract.SIMPLIFY_PREFS, Context.MODE_PRIVATE);
                if (p.getBoolean(KEY_VIDEO_RESTORE, false)) {
                    p.edit().remove(KEY_VIDEO_RESTORE).apply();
                    sHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            pushLifeTab(false);
                        }
                    }, 6000L);
                    log("[simplify][video] 下次启动恢复视频页管理开启（已排队）");
                }
            } catch (Throwable ignored) {
            }
        }
        log("[simplify] 已挂载，当前=" + (sEnabled ? "开" : "关"));
    }

    /** 模块 App 发来开关。 */
    public static void setEnabled(Context context, boolean enabled) {
        boolean old = sEnabled;
        sEnabled = enabled;
        if (context != null) {
            setEnabledPref(context, enabled);
        }
        if (old == enabled) {
            return;
        }
        if (enabled) {
            applyEnabled();
        } else {
            applyDisabled();
        }
    }

    public static boolean isEnabled(Context context) {
        try {
            return context.getSharedPreferences(Contract.SIMPLIFY_PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_ENABLED, true);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setEnabledPref(Context context, boolean enabled) {
        try {
            context.getSharedPreferences(Contract.SIMPLIFY_PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_ENABLED, enabled).apply();
        } catch (Throwable ignored) {
        }
    }

    private static boolean isMainProcess(XC_LoadPackage.LoadPackageParam lpparam) {
        String proc = lpparam.processName;
        if (proc == null) {
            try {
                proc = String.valueOf(XposedHelpers.callStaticMethod(
                        Class.forName("android.app.ActivityThread"), "currentProcessName"));
            } catch (Throwable ignored) {
            }
        }
        return Contract.ALIPAY_PACKAGE.equals(proc);
    }

    private static boolean isEnabledEarly() {
        try {
            int userId = Process.myUid() / 100000;
            File file = new File("/data/user/" + userId + "/" + Contract.ALIPAY_PACKAGE
                    + "/shared_prefs/" + Contract.SIMPLIFY_PREFS + ".xml");
            if (!file.isFile()) {
                return true;
            }
            try (FileInputStream in = new FileInputStream(file)) {
                XmlPullParser parser = Xml.newPullParser();
                parser.setInput(in, "utf-8");
                Boolean enabled = null;
                Boolean migrated = null;
                int event = parser.getEventType();
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG && "boolean".equals(parser.getName())) {
                        String name = parser.getAttributeValue(null, "name");
                        String value = parser.getAttributeValue(null, "value");
                        if (KEY_ENABLED.equals(name)) {
                            enabled = !"false".equals(value);
                        } else if (KEY_MIGRATED.equals(name)) {
                            migrated = !"false".equals(value);
                        }
                    }
                    event = parser.next();
                }
                if (migrated == null || !migrated) {
                    return true;
                }
                return enabled == null || enabled;
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify read pref: " + t);
        }
        return true;
    }

    private static void applyEnabled() {
        if (sHandler == null) {
            sHandler = new Handler(Looper.getMainLooper());
        }
        loadRestoreState();
        captureVideoOriginal();
        if (sContext != null) {
            try {
                sContext.getSharedPreferences(Contract.SIMPLIFY_PREFS, Context.MODE_PRIVATE)
                        .edit().remove(KEY_VIDEO_RESTORE).apply();
            } catch (Throwable ignored) {
            }
        }
        // 运行中开启不再立刻重建 TabHost。LSPilot 项目的做法是：
        // 只在 Tab3Helper.init（启动完成）之后走 reloadTabHost(false,true,true)
        // 优化分支；运行中切换没有这个启动完成信号，立即重建会触发首页
        // “最近消息”卡片重建/闪烁。Tab 裁剪和视频 F 改为下次启动生效。
        log("[simplify] 简洁模式：开（Tab/视频将在下次启动支付宝时生效）");
    }

    private static void applyDisabled() {
        if (sHandler == null) {
            sHandler = new Handler(Looper.getMainLooper());
        }
        // 运行中关闭不立刻重建 TabHost；下次启动支付宝时按 sEnabled=false
        // 重新构建完整 Tab。我的页/视频按原有恢复逻辑处理。
        restoreMine();
        restoreVideo();
        clearRestoreState();
        sArmed.set(false);
        sRefreshDone.set(false);
        log("[simplify] 简洁模式：关");
    }

    // ---------------------------------------------------------------------
    // Hook 安装
    // ---------------------------------------------------------------------

    private static void installHooks() {
        if (sHooksInstalled) {
            return;
        }
        sHooksInstalled = true;
        hookTabs();
        hookAi();
        hookMine();
    }

    private static void hookTabs() {
        try {
            sDaoClass = findClass("com.alipay.android.launcher.factory.WidgetGroupDao");
            if (sDaoClass != null) {
                try {
                    sTabList = XposedHelpers.getStaticObjectField(sDaoClass, "tabWidgetList");
                } catch (Throwable t) {
                    XposedBridge.log("TokClaimLSP simplify tabList: " + t);
                }
                XposedBridge.hookAllMethods(sDaoClass, "getTabWidgetList", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Object list = currentTabList();
                        trimTabsIfEnabled(list != null ? list : param.getResult(),
                                "getTabWidgetList");
                    }
                });
                XposedBridge.hookAllMethods(sDaoClass, "prepareWidgetGroupDefinitions",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                trimTabsIfEnabled(currentTabList(), "prepareWidgetGroupDefinitions");
                            }
                        });
                XposedBridge.hookAllMethods(sDaoClass, "resetTabWidgetList", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args != null && param.args.length > 0) {
                            trimTabsIfEnabled(param.args[0], "resetTabWidgetList");
                        }
                    }
                });
                XposedBridge.hookAllMethods(sDaoClass, "replaceTabWidget", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        trimTabsIfEnabled(currentTabList(), "replaceTabWidget");
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify tab hooks: " + t);
        }

        try {
            Class<?> fragCls = findClass("com.alipay.android.launcher.TabLauncherFragment");
            if (fragCls != null) {
                XposedBridge.hookAllMethods(fragCls, "initTab", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        sFragment = param.thisObject;
                    }
                });
                XposedBridge.hookAllMethods(fragCls, "onResume", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        sFragment = param.thisObject;
                        if (sEnabled && sArmed.get()) {
                            tryRefresh("onResume");
                        }
                        // 打开支付宝/从后台切回首页时尝试领取；同账号今日成功会跳过。
                        TokClaimHooks.onAlipayOpen();
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify fragment hooks: " + t);
        }

        try {
            Class<?> tab3 = findClass("com.alipay.android.launcher.Tab3Helper");
            if (tab3 != null) {
                XposedBridge.hookAllMethods(tab3, "init", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (!sEnabled) {
                            return;
                        }
                        Object frag = param.args != null && param.args.length > 0
                                ? param.args[0] : null;
                        armAndRefresh(frag, "Tab3Helper.init");
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify Tab3 hook: " + t);
        }

        try {
            Class<?> biz = findClass("com.alipay.mobile.tablauncher.biz.BizConfig");
            if (biz != null) {
                XposedBridge.hookAllMethods(biz, "isOptimizeTabRefresh", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        // 参考 AlipaySimplify：始终让 reloadTabHost 走优化分支，
                        // 避免关闭简洁模式、视频 tab 重新出现时首页「最近消息」卡片被全量重建。
                        param.setResult(Boolean.TRUE);
                    }
                });
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify BizConfig hook: " + t);
        }
    }

    private static void hookAi() {
        try {
            Class<?> hs = findClass("com.alipay.mobile.framework.state.HomeStatusServiceImpl");
            if (hs != null) {
                hookForceFalse(hs, "isShowAiBar");
                hookForceFalse(hs, "isSupportRightSlip");
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify HomeStatus hook: " + t);
        }
        try {
            Class<?> ai = findClass("com.alipay.android.launcher.tab.AiTabManager");
            if (ai != null) {
                hookForceFalse(ai, "isShowAiBar");
                hookForceFalse(ai, "JinniModeBarStyleWithINT");
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify AiTab hook: " + t);
        }
        try {
            Class<?> vc = findClass("com.alipay.mobile.quinox.splash.VersionCenter");
            if (vc != null) {
                hookForceFalse(vc, "isShowAiBar");
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify VersionCenter hook: " + t);
        }
    }

    private static void hookForceFalse(Class<?> cls, String method) {
        XposedBridge.hookAllMethods(cls, method, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (sEnabled) {
                    param.setResult(Boolean.FALSE);
                }
            }
        });
    }

    private static void hookMine() {
        if (!sMineLocalHooked) {
            try {
                Class<?> store = findClass("com.alipay.multiplatform.phone.product_mytab_v3."
                        + "com.alipay.multiplatform.phone.product_mytab_v3.datasource.localstorage."
                        + "MyStorageModel");
                if (store != null) {
                    sMineCompanion = XposedHelpers.getStaticObjectField(store, "Companion");
                    if (sMineCompanion != null) {
                        XposedBridge.hookAllMethods(sMineCompanion.getClass(), "getMyTabSetting",
                                new XC_MethodHook() {
                                    @Override
                                    protected void afterHookedMethod(MethodHookParam param) {
                                        handleGetMyTabSetting(param);
                                    }
                                });
                        sMineLocalHooked = true;
                        log("[simplify][mine] getMyTabSetting 钩子已挂");
                    }
                }
            } catch (Throwable t) {
                XposedBridge.log("TokClaimLSP simplify mine local hook: " + t);
            }
        }

        if (!sMineRpcHooked) {
            try {
                Class<?> rh = findClass("com.alipay.mobile.common.rpc.RpcInvocationHandler");
                if (rh != null) {
                    XposedBridge.hookAllMethods(rh, "invoke", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            handleQueryRpc(param);
                        }
                    });
                    sMineRpcHooked = true;
                    log("[simplify][mine] RPC 钩子已挂（只处理 queryAppConfigInfo）");
                }
            } catch (Throwable t) {
                XposedBridge.log("TokClaimLSP simplify RPC hook: " + t);
            }
        }
    }

    private static void handleGetMyTabSetting(XC_MethodHook.MethodHookParam param) {
        try {
            if (!sEnabled) {
                return;
            }
            Object result = param.getResult();
            if (!(result instanceof String)) {
                return;
            }
            String model = (String) result;
            boolean captured = false;
            boolean idsChanged = false;
            synchronized (LOCK) {
                if (sMineOriginalModel == null) {
                    sMineOriginalModel = model;
                    captured = true;
                }
                idsChanged = parseModelIds(model);
            }
            if (captured) {
                persistMineModel();
            }
            if (idsChanged) {
                persistAllIds();
            }
            boolean needServerClose = false;
            Set<String> ids;
            synchronized (LOCK) {
                if (sMineClosedIds.isEmpty() && !sMineAllSwitches.isEmpty()) {
                    sMineClosedIds.addAll(sMineAllSwitches);
                    needServerClose = true;
                }
                ids = new LinkedHashSet<>(sMineClosedIds);
            }
            if (!ids.isEmpty()) {
                String forced = buildMineJson(ids, true);
                if (forced != null) {
                    param.setResult(forced);
                }
                if (needServerClose) {
                    log("[simplify][mine] 本地模型触发关闭 " + ids.size() + " 个开关");
                    applyMineClose(ids);
                }
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify getMyTabSetting: " + t);
        }
    }

    private static void handleQueryRpc(XC_MethodHook.MethodHookParam param) {
        try {
            if (!sEnabled) {
                return;
            }
            if (param.args == null || param.args.length < 2) {
                return;
            }
            Object m = param.args[1];
            if (!(m instanceof Method)) {
                return;
            }
            if (!((Method) m).getName().contains("queryAppConfigInfo")) {
                return;
            }
            Object res = param.getResult();
            if (res == null) {
                return;
            }
            String originalModel = null;
            try {
                Object model = XposedHelpers.getObjectField(res, "appInfo");
                if (model instanceof String) {
                    originalModel = (String) model;
                }
            } catch (Throwable ignored) {
            }

            LinkedHashSet<String> on = new LinkedHashSet<>(parseSwitchOnIds(String.valueOf(res)));
            LinkedHashSet<String> showAll = new LinkedHashSet<>();
            LinkedHashSet<String> allApp = new LinkedHashSet<>();
            collectAppList(res, "showAppIds", on, showAll);
            collectAppList(res, "allAppIds", null, allApp);
            if (!allApp.isEmpty()) {
                // showAppIds 可能只包含当前仍开启的项；关闭几项后这些 ID 会离开
                // showAppIds。必须用 allAppIds 作为完整开关集合，否则反复开关会
                // 逐步“丢失”已关闭的开关，表现为越改越不全部关闭/打开。
                showAll.addAll(allApp);
            }
            if (showAll.isEmpty()) {
                showAll.addAll(on);
            }
            mutateAppSwitchesFalse(res, "showAppIds");
            mutateAppSwitchesFalse(res, "allAppIds");

            if (on.isEmpty() && showAll.isEmpty()) {
                return;
            }
            if ((originalModel == null || originalModel.isEmpty())
                    && sMineCompanion != null) {
                try {
                    Object local = XposedHelpers.callMethod(
                            sMineCompanion, "getMyTabSetting");
                    if (local instanceof String) {
                        originalModel = (String) local;
                    }
                } catch (Throwable ignored) {
                }
            }

            boolean first;
            synchronized (LOCK) {
                first = sMineOriginalIds.isEmpty();
                if (first && !on.isEmpty()) {
                    sMineOriginalIds.addAll(on);
                }
                if (sMineOriginalModel == null
                        && originalModel != null && !originalModel.isEmpty()) {
                    sMineOriginalModel = originalModel;
                }
                if (!showAll.isEmpty()) {
                    sMineAllSwitches.addAll(showAll);
                } else {
                    sMineAllSwitches.addAll(on);
                }
                sMineClosedIds.addAll(sMineAllSwitches);
            }
            if (first) {
                persistMineIds();
            }
            if (sMineOriginalModel != null) {
                persistMineModel();
            }
            persistAllIds();
            Set<String> closeIds;
            synchronized (LOCK) {
                closeIds = new LinkedHashSet<>(sMineAllSwitches);
            }
            log("[simplify][mine] query 开启项 " + on.size() + " 个，allAppIds "
                    + allApp.size() + " 个，开关项 " + closeIds.size() + " 个");
            if (!closeIds.isEmpty()) {
                applyMineClose(closeIds);
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify query hook: " + t);
        }
    }

    private static void collectAppList(Object res, String field, Set<String> onOut,
                                       Set<String> allOut) {
        try {
            Object list = XposedHelpers.getObjectField(res, field);
            if (!(list instanceof Iterable)) {
                return;
            }
            for (Object item : (Iterable<?>) list) {
                String id = appConfigId(item);
                if (id == null || id.isEmpty()) {
                    continue;
                }
                if (allOut != null) {
                    allOut.add(id);
                }
                if (onOut != null && appConfigSwitch(item)) {
                    onOut.add(id);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static String appConfigId(Object item) {
        if (item == null) {
            return null;
        }
        if (item instanceof String) {
            return (String) item;
        }
        String[] fields = {"appId", "id", "widgetId"};
        for (String field : fields) {
            try {
                Object v = XposedHelpers.getObjectField(item, field);
                if (v != null) {
                    return String.valueOf(v);
                }
            } catch (Throwable ignored) {
            }
        }
        String[] methods = {"getAppId", "getId", "getWidgetId"};
        for (String method : methods) {
            try {
                Object v = XposedHelpers.callMethod(item, method);
                if (v != null) {
                    return String.valueOf(v);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean appConfigSwitch(Object item) {
        if (item == null) {
            return false;
        }
        String[] fields = {"appSwitch", "switch", "isSwitch"};
        for (String field : fields) {
            try {
                Object v = XposedHelpers.getObjectField(item, field);
                if (v instanceof Boolean) {
                    return (Boolean) v;
                }
                if (v instanceof Number) {
                    return ((Number) v).intValue() != 0;
                }
                if (v != null && "true".equalsIgnoreCase(String.valueOf(v))) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        String[] methods = {"isAppSwitch", "getAppSwitch", "isSwitch", "getSwitch"};
        for (String method : methods) {
            try {
                Object v = XposedHelpers.callMethod(item, method);
                if (v instanceof Boolean) {
                    return (Boolean) v;
                }
                if (v instanceof Number) {
                    return ((Number) v).intValue() != 0;
                }
                if (v != null && "true".equalsIgnoreCase(String.valueOf(v))) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return String.valueOf(item).contains("appSwitch=true");
    }

    private static void mutateAppSwitchesFalse(Object res, String field) {
        try {
            Object list = XposedHelpers.getObjectField(res, field);
            if (!(list instanceof Iterable)) {
                return;
            }
            for (Object item : (Iterable<?>) list) {
                if (item == null || item instanceof String) {
                    continue;
                }
                boolean done = false;
                try {
                    XposedHelpers.setObjectField(item, "appSwitch", Boolean.FALSE);
                    done = true;
                } catch (Throwable ignored) {
                }
                if (!done) {
                    try {
                        XposedHelpers.callMethod(item, "setAppSwitch", false);
                        done = true;
                    } catch (Throwable ignored) {
                    }
                }
                if (!done) {
                    try {
                        XposedHelpers.callMethod(item, "setAppSwitch", Boolean.FALSE);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean parseModelIds(String model) {
        if (model == null || model.isEmpty()) {
            return false;
        }
        boolean changed = false;
        try {
            JSONObject o = new JSONObject(model);
            String[] keys = {"showAppIds", "allAppIds", "openAppIds", "closeAppIds",
                    "hideAppIds", "manualOpenAppIds"};
            synchronized (LOCK) {
                for (String key : keys) {
                    JSONArray arr = o.optJSONArray(key);
                    if (arr == null) {
                        continue;
                    }
                    for (int i = 0; i < arr.length(); i++) {
                        Object v = arr.opt(i);
                        String id = null;
                        if (v instanceof String) {
                            id = (String) v;
                        } else if (v instanceof JSONObject) {
                            JSONObject jo = (JSONObject) v;
                            id = jo.optString("appId", jo.optString("id", ""));
                        }
                        if (id != null && !id.isEmpty() && sMineAllSwitches.add(id)) {
                            changed = true;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify parse model ids: " + t);
        }
        return changed;
    }

    // ---------------------------------------------------------------------
    // 底部 Tab
    // ---------------------------------------------------------------------

    private static String tabId(Object wg) {
        if (wg == null) {
            return null;
        }
        try {
            Object id = XposedHelpers.callMethod(wg, "getId");
            return id == null ? null : String.valueOf(id);
        } catch (Throwable t) {
            try {
                Object id = XposedHelpers.getObjectField(wg, "id");
                return id == null ? null : String.valueOf(id);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static boolean isKeepId(String id) {
        for (String keep : KEEP_IDS) {
            if (keep.equals(id)) {
                return true;
            }
        }
        return false;
    }

    private static boolean listHasExtra(Object target) {
        if (!(target instanceof List)) {
            return false;
        }
        try {
            for (Object wg : (List<?>) target) {
                if (!isKeepId(tabId(wg))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void snapshotOriginalTabs(Object target) {
        if (sOriginalTabs != null || !(target instanceof List) || !listHasExtra(target)) {
            return;
        }
        try {
            List<Object> copy = new ArrayList<>();
            for (Object wg : (List<?>) target) {
                copy.add(wg);
            }
            sOriginalTabs = copy;
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify snapshot tabs: " + t);
        }
    }

    private static void trimTabsIfEnabled(Object target, String from) {
        if (!sEnabled || !(target instanceof List)) {
            return;
        }
        try {
            snapshotOriginalTabs(target);
            List<?> list = (List<?>) target;
            Iterator<?> it = list.iterator();
            List<String> removed = new ArrayList<>();
            while (it.hasNext()) {
                Object wg = it.next();
                String id = tabId(wg);
                if (id == null || !isKeepId(id)) {
                    removed.add(String.valueOf(id));
                    it.remove();
                }
            }
            if (!removed.isEmpty()) {
                log("[simplify][tab] " + from + " 剔除 " + removed);
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify trimTabs: " + t);
        }
    }

    private static void scheduleFallback() {
        if (sHandler == null) {
            return;
        }
        sHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!sEnabled) {
                    return;
                }
                if (sArmed.get()) {
                    return;
                }
                Object frag = sFragment;
                try {
                    Class<?> t3 = findClass("com.alipay.android.launcher.Tab3Helper");
                    if (t3 != null) {
                        Object sr = XposedHelpers.getStaticObjectField(t3, "mTabChangeListener");
                        if (sr != null) {
                            Object v = XposedHelpers.callMethod(sr, "get");
                            if (v != null) {
                                frag = v;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                log("[simplify][tab] fallback8s frag=" + frag);
                armAndRefresh(frag, "fallback8s");
            }
        }, 8000L);
    }

    private static void armAndRefresh(Object frag, String src) {
        if (!sEnabled) {
            return;
        }
        if (frag != null) {
            sFragment = frag;
        }
        sArmed.set(true);
        log("[simplify][tab] armed by " + src);
        tryRefresh(src);
    }

    private static void tryRefresh(String src) {
        if (!sEnabled || !sArmed.get() || sRefreshDone.get()) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runRefresh(src);
        } else if (sHandler != null) {
            sHandler.post(new Runnable() {
                @Override
                public void run() {
                    runRefresh(src);
                }
            });
        }
    }

    private static void runRefresh(String src) {
        try {
            Object frag = sFragment;
            if (frag == null || sRefreshDone.get()) {
                return;
            }
            if (!sRefreshing.compareAndSet(false, true)) {
                return;
            }
            int widgetCount = -1;
            try {
                Object wg = XposedHelpers.getObjectField(frag, "widgetGroups");
                if (wg instanceof java.util.Collection) {
                    widgetCount = ((java.util.Collection<?>) wg).size();
                }
            } catch (Throwable ignored) {
            }
            int uiTabs = -1;
            try {
                Object tabHost = XposedHelpers.getObjectField(frag, "tabHost");
                if (tabHost != null) {
                    Object tw = XposedHelpers.callMethod(tabHost, "getTabWidget");
                    if (tw != null) {
                        Object c = XposedHelpers.callMethod(tw, "getChildCount");
                        if (c instanceof Number) {
                            uiTabs = ((Number) c).intValue();
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            log("[simplify][tab] runRefresh(" + src + ") widgetGroups=" + widgetCount
                    + " UI=" + uiTabs);
            boolean need = uiTabs > 0 ? uiTabs > KEEP_IDS.length : widgetCount > KEEP_IDS.length;
            if (need) {
                trimTabsIfEnabled(currentTabList(), "刷新前");
                reloadTabHost(frag);
                sRefreshDone.set(true);
                hideAiTabView();
            } else {
                sRefreshDone.set(true);
                hideAiTabView();
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify runRefresh: " + t);
        } finally {
            sRefreshing.set(false);
        }
    }

    private static void reloadTabHost(Object frag) {
        try {
            XposedHelpers.callMethod(frag, "reloadTabHost",
                    new Class[]{Boolean.TYPE, Boolean.TYPE, Boolean.TYPE}, false, true, true);
            return;
        } catch (Throwable t) {
            log("[simplify][tab] reload exact failed: " + t);
        }
        try {
            XposedHelpers.callMethod(frag, "reloadTabHost", false, true, true);
            return;
        } catch (Throwable t) {
            log("[simplify][tab] reload normal failed: " + t);
        }
        try {
            XposedHelpers.callMethod(frag, "refreshTabBar");
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify refreshTabBar: " + t);
        }
    }

    private static void setAiTabVisibility(boolean visible) {
        try {
            Object frag = sFragment;
            Object view = sAiTabView;
            if (frag != null) {
                Object tbm = XposedHelpers.getObjectField(frag, "tabBarManager");
                if (tbm != null) {
                    Object atm = XposedHelpers.callMethod(tbm, "getAiTabManager");
                    if (atm != null) {
                        Object v = XposedHelpers.callMethod(atm, "getAiTabWidgetView");
                        if (v != null) {
                            view = v;
                        }
                    }
                }
            }
            if (view == null) {
                return;
            }
            sAiTabView = view;
            XposedHelpers.callMethod(view, "setVisibility", visible ? 0 : 8);
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify AI tab visibility: " + t);
        }
    }

    private static void hideAiTabView() {
        if (sEnabled) {
            setAiTabVisibility(false);
        }
    }

    private static void restoreTabs() {
        List<Object> original;
        Object listObj;
        synchronized (LOCK) {
            original = sOriginalTabs;
            listObj = currentTabList();
        }
        if (original != null && listObj instanceof List) {
            try {
                List<Object> list = (List<Object>) listObj;
                list.clear();
                list.addAll(original);
                log("[simplify][tab] 已恢复 " + original.size() + " 个 Tab");
            } catch (Throwable t) {
                XposedBridge.log("TokClaimLSP simplify restore tabs: " + t);
            }
        }
        sOriginalTabs = null;
        sRefreshDone.set(false);
        sArmed.set(true);
        sForceOptimize = true;
        if (sHandler != null) {
            sHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Object frag = sFragment;
                        if (frag != null) {
                            reloadTabHost(frag);
                        }
                        setAiTabVisibility(true);
                    } catch (Throwable t) {
                        XposedBridge.log("TokClaimLSP simplify restore tab UI: " + t);
                    } finally {
                        sForceOptimize = false;
                        sArmed.set(false);
                    }
                }
            });
        } else {
            sForceOptimize = false;
        }
    }

    // ---------------------------------------------------------------------
    // 我的页管理
    // ---------------------------------------------------------------------

    private static Set<String> parseSwitchOnIds(String text) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        try {
            String[] parts = String.valueOf(text).split("AppConfigInfo\\{");
            for (int i = 1; i < parts.length; i++) {
                String seg = parts[i];
                if (seg.indexOf("appSwitch=true") < 0) {
                    continue;
                }
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("appId=([^,}]+)").matcher(seg);
                if (m.find()) {
                    ids.add(m.group(1).trim());
                }
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify parse ids: " + t);
        }
        return ids;
    }

    private static String timestamp() {
        try {
            return new SimpleDateFormat("yyyyMMddHHmmssSSS", Locale.US)
                    .format(new Date());
        } catch (Throwable t) {
            return String.valueOf(System.currentTimeMillis());
        }
    }

    private static String buildMineJson(Set<String> ids, boolean close) {
        try {
            JSONObject o = new JSONObject();
            JSONArray arr = new JSONArray();
            for (String id : ids) {
                arr.put(id);
            }
            JSONArray empty = new JSONArray();
            o.put("closeAppIds", close ? arr : empty);
            o.put("dataVersion", timestamp());
            o.put("hideAppIds", close ? arr : empty);
            o.put("inHomePage", false);
            o.put("openAppIds", close ? empty : arr);
            o.put("showAppIds", empty);
            return o.toString();
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify build json: " + t);
            return null;
        }
    }

    private static void updateMineLocal(String json) {
        try {
            if (sMineCompanion != null) {
                XposedHelpers.callMethod(sMineCompanion, "updateMyTabSetting", json);
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify update local: " + t);
        }
    }

    private static void applyMineClose(final Set<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        final String json = buildMineJson(ids, true);
        if (json == null) {
            return;
        }
        updateMineLocal(json);
        log("[simplify][mine] 关闭 " + ids.size() + " 个入口: " + ids);
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                pushMine(json, true);
            }
        });
        t.start();
    }

    private static void restoreMine() {
        LinkedHashSet<String> ids;
        String originalModel;
        synchronized (LOCK) {
            ids = new LinkedHashSet<>(sMineAllSwitches);
            if (ids.isEmpty()) {
                ids.addAll(sMineOriginalIds);
            }
            originalModel = sMineOriginalModel;
        }
        if (ids.isEmpty() && originalModel != null && !originalModel.isEmpty()) {
            parseModelIds(originalModel);
            synchronized (LOCK) {
                ids = new LinkedHashSet<>(sMineAllSwitches);
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        final String json;
        if (originalModel != null && !originalModel.isEmpty()) {
            String restored = originalModel;
            try {
                JSONObject o = new JSONObject(originalModel);
                JSONArray arr = new JSONArray();
                for (String id : ids) {
                    arr.put(id);
                }
                o.put("closeAppIds", new JSONArray());
                o.put("hideAppIds", new JSONArray());
                o.put("openAppIds", arr);
                o.put("dataVersion", timestamp());
                o.put("inHomePage", false);
                restored = o.toString();
            } catch (Throwable ignored) {
            }
            json = restored;
            log("[simplify][mine] 恢复全部 " + ids.size() + " 个开关（原始模型 + openAppIds）");
        } else {
            json = buildMineJson(ids, false);
            log("[simplify][mine] 恢复全部 " + ids.size() + " 个开关（openAppIds）");
        }
        if (json != null) {
            updateMineLocal(json);
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    pushMine(json, false);
                }
            });
            t.start();
        }
    }

    private static void pushMine(final String appInfo, final boolean close) {
        try {
            Class<?> reqCls = findClass("com.alipay.contentfusion.biz.myhome.rpc.vo.hybridpb.req."
                    + "AppConfigInfoReq");
            if (reqCls == null) {
                return;
            }
            Object req = XposedHelpers.newInstance(reqCls);
            XposedHelpers.setObjectField(req, "appInfo", appInfo);

            String switchVersion = "";
            try {
                Class<?> astore = findClass("com.alipay.android.widgets.asset.my.data."
                        + "MyStorageModel");
                if (astore != null) {
                    Object inst = null;
                    try {
                        inst = XposedHelpers.getStaticObjectField(astore, "INSTANCE");
                    } catch (Throwable ignored) {
                    }
                    if (inst == null) {
                        inst = XposedHelpers.newInstance(astore);
                    }
                    Object v = XposedHelpers.callMethod(inst, "getSwitchVersionFromKMP");
                    if (v != null) {
                        switchVersion = String.valueOf(v);
                    }
                }
            } catch (Throwable ignored) {
            }
            XposedHelpers.setObjectField(req, "switchVersion", switchVersion);

            String region = "";
            String appMode = "";
            try {
                Class<?> tu = findClass("com.alipay.android.widgets.asset.utils.ToolUtils");
                if (tu != null) {
                    region = String.valueOf(XposedHelpers.callStaticMethod(
                            tu, "getCurrentRegion"));
                    appMode = String.valueOf(XposedHelpers.callStaticMethod(
                            tu, "getAppMode"));
                }
            } catch (Throwable ignored) {
            }
            JSONObject ext = new JSONObject();
            ext.put("curRegion", region);
            ext.put("appMode", appMode);
            ext.put("kmpTarget", "Y");
            XposedHelpers.setObjectField(req, "ext", ext.toString());

            Class<?> msu = findClass("com.alipay.mobile.common.androidannotations."
                    + "MicroServiceUtil");
            Class<?> rpcSvcCls = findClass("com.alipay.mobile.framework.service.common."
                    + "RpcService");
            Class<?> iface = findClass("com.alipay.contentfusion.biz.myhome.rpc."
                    + "MyHomeRpcService");
            if (msu == null || rpcSvcCls == null || iface == null) {
                return;
            }
            Object rpc = XposedHelpers.callStaticMethod(msu, "getMicroService", rpcSvcCls);
            if (rpc == null) {
                return;
            }
            Object proxy = XposedHelpers.callMethod(rpc, "getRpcProxy", iface);
            if (proxy == null) {
                return;
            }
            log("[simplify][mine] → modifyAppConfigInfo " + (close ? "close" : "open")
                    + " switchVersion=" + switchVersion);
            Object resp = XposedHelpers.callMethod(proxy, "modifyAppConfigInfo", req);
            log("[simplify][mine] ← " + String.valueOf(resp));
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify push mine: " + t);
            log("[simplify][mine] push error: " + t);
        }
    }

    // ---------------------------------------------------------------------
    // 视频页管理
    // ---------------------------------------------------------------------

    private static void captureVideoOriginal() {
        if (sVideoOriginallyClosed != null) {
            return;
        }
        try {
            Class<?> tab3 = findClass("com.alipay.android.launcher.Tab3Helper");
            if (tab3 != null) {
                Object v = XposedHelpers.callStaticMethod(tab3, "queryIsLifeTabUserClose");
                sVideoOriginallyClosed = v instanceof Boolean && (Boolean) v;
            }
        } catch (Throwable ignored) {
        }
        if (sVideoOriginallyClosed == null) {
            sVideoOriginallyClosed = Boolean.FALSE;
        }
        persistVideoOriginal();
    }

    private static void scheduleVideoPush() {
        if (sHandler == null || !sEnabled) {
            return;
        }
        sHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!sEnabled) {
                    return;
                }
                captureVideoOriginal();
                pushLifeTab(true);
            }
        }, 6000L);
    }

    private static void pushLifeTab(final boolean off) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Class<?> reqCls = findClass("com.alipay.mobileprod.biz.shared.userconf.req."
                            + "SaveUserConfigReqPB");
                    Class<?> msu = findClass("com.alipay.mobile.common.androidannotations."
                            + "MicroServiceUtil");
                    Class<?> rpcSvcCls = findClass("com.alipay.mobile.framework.service.common."
                            + "RpcService");
                    Class<?> iface = findClass("com.alipay.mobileprod.biz.shared.userconf."
                            + "UserConfigEntityService");
                    if (reqCls == null || msu == null || rpcSvcCls == null || iface == null) {
                        return;
                    }
                    Object req = XposedHelpers.newInstance(reqCls);
                    XposedHelpers.setObjectField(req, "confKey", "AlipayLifeTabControlFlag");
                    XposedHelpers.setObjectField(req, "confValue", off ? "F" : "T");
                    Object rpc = XposedHelpers.callStaticMethod(msu, "getMicroService",
                            rpcSvcCls);
                    if (rpc == null) {
                        return;
                    }
                    Object proxy = XposedHelpers.callMethod(rpc, "getRpcProxy", iface);
                    if (proxy == null) {
                        return;
                    }
                    log("[simplify][video] → saveUserSwitchConfig F/T="
                            + (off ? "F" : "T"));
                    Object resp = XposedHelpers.callMethod(proxy, "saveUserSwitchConfig", req);
                    log("[simplify][video] ← " + String.valueOf(resp));
                } catch (Throwable t) {
                    XposedBridge.log("TokClaimLSP simplify video: " + t);
                    log("[simplify][video] error: " + t);
                }
            }
        });
        t.start();
    }

    private static void restoreVideo() {
        // 延迟到下次支付宝启动再发 T，避免当前进程马上重建视频 Tab 导致首页消息卡片异常。
        if (sContext != null) {
            try {
                sContext.getSharedPreferences(Contract.SIMPLIFY_PREFS, Context.MODE_PRIVATE)
                        .edit().putBoolean(KEY_VIDEO_RESTORE, true).apply();
            } catch (Throwable ignored) {
            }
        }
        log("[simplify][video] 已标记下次启动恢复视频页管理开启");
    }

    // ---------------------------------------------------------------------
    // 持久化
    // ---------------------------------------------------------------------

    private static void loadRestoreState() {
        if (sContext == null) {
            return;
        }
        try {
            SharedPreferences p = sContext.getSharedPreferences(
                    Contract.SIMPLIFY_PREFS, Context.MODE_PRIVATE);
            String ids = p.getString(KEY_MINE_IDS, "");
            if (!ids.isEmpty()) {
                synchronized (LOCK) {
                    if (sMineOriginalIds.isEmpty()) {
                        for (String id : ids.split(",")) {
                            if (!id.trim().isEmpty()) {
                                sMineOriginalIds.add(id.trim());
                            }
                        }
                    }
                }
            }
            String model = p.getString(KEY_MINE_MODEL, "");
            if (!model.isEmpty() && sMineOriginalModel == null) {
                sMineOriginalModel = model;
            }
            String all = p.getString(KEY_MINE_ALL, "");
            if (!all.isEmpty()) {
                synchronized (LOCK) {
                    if (sMineAllSwitches.isEmpty()) {
                        for (String id : all.split(",")) {
                            if (!id.trim().isEmpty()) {
                                sMineAllSwitches.add(id.trim());
                            }
                        }
                    }
                }
            }
            if (sVideoOriginallyClosed == null && p.contains(KEY_VIDEO_CLOSED)) {
                sVideoOriginallyClosed = p.getBoolean(KEY_VIDEO_CLOSED, false);
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify load state: " + t);
        }
    }

    private static void clearRestoreState() {
        sOriginalTabs = null;
        sAiTabView = null;
        synchronized (LOCK) {
            sMineOriginalIds.clear();
            sMineAllSwitches.clear();
            sMineClosedIds.clear();
        }
        sVideoOriginallyClosed = null;
        sMineOriginalModel = null;
        if (sContext != null) {
            try {
                sContext.getSharedPreferences(Contract.SIMPLIFY_PREFS, Context.MODE_PRIVATE)
                        .edit().remove(KEY_MINE_IDS).remove(KEY_MINE_MODEL)
                        .remove(KEY_MINE_ALL).remove(KEY_VIDEO_CLOSED).apply();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void persistMineIds() {
        if (sContext == null) {
            return;
        }
        try {
            StringBuilder sb = new StringBuilder();
            synchronized (LOCK) {
                for (String id : sMineOriginalIds) {
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(id);
                }
            }
            sContext.getSharedPreferences(Contract.SIMPLIFY_PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_MINE_IDS, sb.toString()).apply();
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify persist ids: " + t);
        }
    }

    private static void persistAllIds() {
        if (sContext == null) {
            return;
        }
        try {
            StringBuilder sb = new StringBuilder();
            synchronized (LOCK) {
                for (String id : sMineAllSwitches) {
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(id);
                }
            }
            sContext.getSharedPreferences(Contract.SIMPLIFY_PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_MINE_ALL, sb.toString()).apply();
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify persist all ids: " + t);
        }
    }

    private static void persistMineModel() {
        if (sContext == null || sMineOriginalModel == null) {
            return;
        }
        try {
            sContext.getSharedPreferences(Contract.SIMPLIFY_PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_MINE_MODEL, sMineOriginalModel).apply();
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify persist model: " + t);
        }
    }

    private static void persistVideoOriginal() {
        if (sContext == null || sVideoOriginallyClosed == null) {
            return;
        }
        try {
            sContext.getSharedPreferences(Contract.SIMPLIFY_PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_VIDEO_CLOSED, sVideoOriginallyClosed).apply();
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------------
    // 工具
    // ---------------------------------------------------------------------

    private static Object currentTabList() {
        if (sDaoClass != null) {
            try {
                Object v = XposedHelpers.getStaticObjectField(sDaoClass, "tabWidgetList");
                if (v != null) {
                    sTabList = v;
                }
            } catch (Throwable ignored) {
            }
        }
        return sTabList;
    }

    private static Class<?> findClass(String name) {
        try {
            return XposedHelpers.findClass(name, sLoader);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void log(String line) {
        XposedBridge.log(TAG + " " + line);
        if (sContext != null) {
            try {
                TokClaimHooks.log(line);
            } catch (Throwable ignored) {
            }
        }
    }
}
