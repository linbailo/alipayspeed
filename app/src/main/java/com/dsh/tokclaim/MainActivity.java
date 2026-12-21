package com.dsh.tokclaim;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.webkit.WebSettings;
import android.webkit.WebView;

/**
 * 控制台入口：assets/webui/index.html（参考 byd-lsp 的深色 HUD 界面）。
 */
public final class MainActivity extends Activity {
    private WebView web;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LogStore.migrateSimplifyDefault(this);
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#0A0E13"));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setSupportZoom(false);
        s.setTextZoom(100);
        web.addJavascriptInterface(new WebBridge(this), "TokClaim");
        setContentView(web);
        web.loadUrl("file:///android_asset/webui/index.html");
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 定时任务已删除：打开 App 时只清理旧版本留下的闹钟。
        AppAlarm.cancelAll(this);
        WakeSender.sendSpeed(this, LogStore.isSpeedEnabled(this));
        WakeSender.sendSimplify(this, LogStore.isSimplifyEnabled(this));
        if (web != null) {
            web.evaluateJavascript("window.TC_onResume && window.TC_onResume();", null);
        }
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.removeJavascriptInterface("TokClaim");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }
}
