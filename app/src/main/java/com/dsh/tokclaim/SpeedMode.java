package com.dsh.tokclaim;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileInputStream;

import dalvik.system.DexClassLoader;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 支付宝极速模式开关。
 *
 * 开启时在支付宝主进程冷启动里加载随 APK 打包的 {@code xiaojw.alipayspeed} 模块代码
 * （来自用户给的“强开支付宝极速模式 1.0.0”），由它在支付宝的 degrade / 系统状态 /
 * SharedPreferences 层强制极速模式。关闭时完全不加载这段代码。
 *
 * 设置保存在支付宝进程自己的 prefs 中，由模块 App 通过 ACTION_SPEED 广播同步；
 * 修改后需要重启支付宝才会按新状态加载。
 */
public final class SpeedMode {
    private static final String KEY_ENABLED = "enabled";
    private static volatile Boolean sInstalled = null;
    private static boolean sEarlyAttempted;
    private static boolean sEarlyEnabled;
    private static boolean sEarlyInstalled;

    private SpeedMode() {
    }

    public static boolean isEnabled(Context context) {
        try {
            SharedPreferences p = context.getSharedPreferences(
                    Contract.SPEED_PREFS, Context.MODE_PRIVATE);
            return p.getBoolean(KEY_ENABLED, true);
        } catch (Throwable t) {
            return true;
        }
    }

    public static void setEnabled(Context context, boolean enabled) {
        try {
            context.getSharedPreferences(Contract.SPEED_PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_ENABLED, enabled).apply();
        } catch (Throwable ignored) {
        }
    }

    /** 在 handleLoadPackage 阶段读取支付宝自己的 speed 开关并加载嵌入 Hook。 */
    public static void installAtLoad(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sEarlyAttempted) {
            return;
        }
        sEarlyAttempted = true;
        sEarlyEnabled = isEnabledEarly();
        if (!sEarlyEnabled) {
            XposedBridge.log("TokClaimLSP speed: disabled by setting");
            return;
        }
        try {
            Class<?> hookClass = Class.forName(
                    "xiaojw.alipayspeed.MainHook", false, SpeedMode.class.getClassLoader());
            invokeHook(hookClass, lpparam);
            sEarlyInstalled = true;
            XposedBridge.log("TokClaimLSP speed: installed at load package");
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP speed early install: " + t);
        }
    }

    /** TokClaimHooks 初始化时把极速模式状态写进模块 App 日志；冷加载失败则晚加载一次。 */
    public static void reportStatus(Context context, XC_LoadPackage.LoadPackageParam lpparam) {
        if (!sEarlyAttempted) {
            installIfEnabled(context, lpparam);
            return;
        }
        if (!sEarlyEnabled) {
            TokClaimHooks.log("[speed] 极速模式：关闭（重启支付宝后保持关闭）");
            return;
        }
        if (sEarlyInstalled) {
            TokClaimHooks.log("[speed] 极速模式：已启用（冷启动加载）");
            return;
        }
        TokClaimHooks.log("[speed] 极速模式冷加载失败，尝试晚加载");
        installIfEnabled(context, lpparam);
    }

    private static boolean isEnabledEarly() {
        try {
            int userId = Process.myUid() / 100000;
            File file = new File("/data/user/" + userId + "/" + Contract.ALIPAY_PACKAGE
                    + "/shared_prefs/" + Contract.SPEED_PREFS + ".xml");
            if (!file.isFile()) {
                return true;
            }
            try (FileInputStream in = new FileInputStream(file)) {
                XmlPullParser parser = Xml.newPullParser();
                parser.setInput(in, "utf-8");
                int event = parser.getEventType();
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG && "boolean".equals(parser.getName())
                            && KEY_ENABLED.equals(parser.getAttributeValue(null, "name"))) {
                        return !"false".equals(parser.getAttributeValue(null, "value"));
                    }
                    event = parser.next();
                }
            }
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP speed read pref: " + t);
        }
        return true;
    }

    public static void installIfEnabled(Context context,
                                        XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null) {
            return;
        }
        if (sInstalled != null) {
            return;
        }
        boolean enabled = isEnabled(context);
        sInstalled = enabled;
        if (!enabled) {
            TokClaimHooks.log("[speed] 极速模式：关闭（重启支付宝后保持关闭）");
            return;
        }
        try {
            Class<?> hookClass = Class.forName(
                    "xiaojw.alipayspeed.MainHook", false, SpeedMode.class.getClassLoader());
            invokeHook(hookClass, lpparam);
            reapply(hookClass.getClassLoader(), context);
            TokClaimHooks.log("[speed] 极速模式：已启用（嵌入支付宝极速模式 1.0.0）");
            return;
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP speed main hook: " + t);
        }
        try {
            String apkPath = moduleApkPath(context);
            if (apkPath == null) {
                TokClaimHooks.log("[speed] 极速模式加载失败：找不到模块 APK");
                return;
            }
            File codeCache = context.getCodeCacheDir();
            if (codeCache == null) {
                codeCache = context.getDir("tokclaim_speed_dex", Context.MODE_PRIVATE);
            }
            DexClassLoader loader = new DexClassLoader(apkPath, codeCache.getAbsolutePath(),
                    null, SpeedMode.class.getClassLoader());
            Class<?> hookClass = Class.forName(
                    "xiaojw.alipayspeed.MainHook", false, loader);
            invokeHook(hookClass, lpparam);
            reapply(hookClass.getClassLoader(), context);
            TokClaimHooks.log("[speed] 极速模式：已启用（嵌入支付宝极速模式 1.0.0，DexClassLoader）");
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP speed fallback: " + t);
            TokClaimHooks.log("[speed] 极速模式加载失败：" + t);
        }
    }

    private static void reapply(ClassLoader loader, Context context) {
        try {
            Class<?> cls = Class.forName(
                    "xiaojw.alipayspeed.hook.PreferenceHookReapply", false, loader);
            Object instance = cls.getField("INSTANCE").get(null);
            cls.getMethod("apply", Context.class).invoke(instance, context);
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP speed reapply: " + t);
        }
    }

    private static void invokeHook(Class<?> hookClass,
                                   XC_LoadPackage.LoadPackageParam lpparam) throws Exception {
        Object hook = hookClass.getDeclaredConstructor().newInstance();
        hookClass.getMethod("handleLoadPackage",
                XC_LoadPackage.LoadPackageParam.class).invoke(hook, lpparam);
    }

    private static String moduleApkPath(Context context) {
        try {
            java.security.CodeSource source = SpeedMode.class.getProtectionDomain().getCodeSource();
            if (source != null && source.getLocation() != null) {
                File file = new File(source.getLocation().toURI());
                if (file.isFile()) {
                    return file.getAbsolutePath();
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            return context.getPackageManager().getApplicationInfo(
                    Contract.MODULE_PACKAGE, 0).sourceDir;
        } catch (Throwable t) {
            return null;
        }
    }
}
