package com.dsh.tokclaim;

import android.app.Application;
import android.content.Context;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class XposedEntry implements IXposedHookLoadPackage {
    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (!Contract.ALIPAY_PACKAGE.equals(lpparam.packageName)) {
            return;
        }
        try {
            SpeedMode.installAtLoad(lpparam);
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP speed load: " + t);
        }
        try {
            SimplifyMode.installAtLoad(lpparam);
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP simplify load: " + t);
        }
        try {
            XposedHelpers.findAndHookMethod(Application.class, "attach", Context.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Context context = (Context) param.args[0];
                                String processName = null;
                                try {
                                    processName = (String) XposedHelpers.callStaticMethod(
                                            Class.forName("android.app.ActivityThread"),
                                            "currentProcessName");
                                } catch (Throwable ignored) {
                                }
                                if (processName == null) {
                                    try {
                                        processName = context.getPackageName();
                                    } catch (Throwable ignored) {
                                    }
                                }
                                TokClaimHooks.init(context, processName, lpparam);
                            } catch (Throwable t) {
                                XposedBridge.log("TokClaimLSP attach: " + t);
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log("TokClaimLSP hook: " + t);
        }
    }
}
