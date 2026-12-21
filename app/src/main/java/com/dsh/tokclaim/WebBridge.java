package com.dsh.tokclaim;

import android.content.Context;
import android.webkit.JavascriptInterface;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * WebView 与原生层的桥，界面参考 byd-lsp 的深色控制台。
 */
public final class WebBridge {
    private final Context app;

    public WebBridge(Context ctx) {
        this.app = ctx.getApplicationContext();
    }

    @JavascriptInterface
    public String getState() {
        try {
            JSONObject o = new JSONObject();
            long hookAt = LogStore.getLastHook(app);
            String log = LogStore.read(app);
            o.put("version", "2.0");
            o.put("hookLast", hookAt);
            o.put("hookLastText", hookAt <= 0 ? "" : fmt(hookAt));
            o.put("hookOnline", hookAt > 0
                    && System.currentTimeMillis() - hookAt < 5 * 60_000L);
            o.put("next", AppAlarm.describe(app));
            o.put("nextAt", AppAlarm.nextAt(app));
            o.put("exact", AppAlarm.canExact(app));
            o.put("lastAlarm", AppAlarm.lastState(app));
            o.put("speedEnabled", LogStore.isSpeedEnabled(app));
            o.put("simplifyEnabled", LogStore.isSimplifyEnabled(app));
            o.put("uid", lastMatch(log, "当前登录 uid = (\\d+)"));
            o.put("lastSign", parseLastJson(log, "sns.sign RESP = "));
            o.put("lastClaim", parseLastJson(log, "领取 RESP = "));
            o.put("lastTimer", truncate(lastLine(log, new String[]{"scheduler", "alarm"}), 120));
            return o.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    @JavascriptInterface
    public String getLogs() {
        return LogStore.read(app);
    }

    @JavascriptInterface
    public boolean runNow() {
        try {
            String token = LogStore.getToken(app);
            LogStore.append(app, "[ui] 立即执行");
            return WakeSender.sendRun(app, token, "manual");
        } catch (Throwable t) {
            LogStore.append(app, "[ui] 立即执行失败：" + t);
            return false;
        }
    }

    @JavascriptInterface
    public boolean ping() {
        try {
            LogStore.append(app, "[ui] 测试连接");
            WakeSender.sendPing(app);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    @JavascriptInterface
    public void setSpeedEnabled(boolean enabled) {
        LogStore.setSpeedEnabled(app, enabled);
        WakeSender.sendSpeed(app, enabled);
        LogStore.append(app, "[ui] 极速模式：" + (enabled ? "开" : "关")
                + "（重启支付宝后生效）");
    }

    @JavascriptInterface
    public void setSimplifyEnabled(boolean enabled) {
        LogStore.setSimplifyEnabled(app, enabled);
        WakeSender.sendSimplify(app, enabled);
        LogStore.append(app, "[ui] 简洁模式：" + (enabled ? "开" : "关")
                + "（已通知支付宝，部分界面需重启支付宝生效）");
    }

    @JavascriptInterface
    public void reschedule() {
        AppAlarm.cancelAll(app);
        LogStore.append(app, "[ui] 定时任务已删除，已清理旧闹钟");
    }

    @JavascriptInterface
    public void requestExactAlarm() {
        AppAlarm.openExactAlarmSettings(app);
    }

    @JavascriptInterface
    public void openBatterySettings() {
        AppAlarm.openBatterySettings(app);
    }

    @JavascriptInterface
    public void clearLogs() {
        LogStore.clear(app);
        LogStore.setLastHook(app, 0L);
    }

    private static String fmt(long ms) {
        return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(ms));
    }

    private static String lastLine(String log, String[] needles) {
        if (log == null) {
            return "";
        }
        String[] lines = log.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i];
            for (String needle : needles) {
                if (line.contains(needle)) {
                    return line;
                }
            }
        }
        return "";
    }

    private static String lastLine(String log, String needle) {
        return lastLine(log, new String[]{needle});
    }

    private static String lastMatch(String log, String regex) {
        try {
            Matcher m = Pattern.compile(regex).matcher(log == null ? "" : log);
            String last = "";
            while (m.find()) {
                last = m.group(1);
            }
            return last;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String parseLastJson(String log, String prefix) {
        String line = lastLine(log, prefix);
        if (line == null || line.isEmpty()) {
            return "";
        }
        int idx = line.lastIndexOf(prefix);
        if (idx < 0) {
            return "";
        }
        String body = line.substring(idx + prefix.length()).trim();
        try {
            JSONObject jo = new JSONObject(body);
            String code = jo.optString("errorCode", "");
            String msg = jo.optString("errorMsg", "");
            if (msg.isEmpty()) {
                msg = jo.optBoolean("success", false) ? "成功" : code;
            }
            return truncate(msg + (code.isEmpty() ? "" : " (" + code + ")"), 180);
        } catch (Throwable t) {
            return truncate(body, 180);
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        s = s.trim();
        if (s.length() <= max) {
            return s;
        }
        return s.substring(0, max) + "…";
    }
}
