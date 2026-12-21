package com.dsh.tokclaim;

public final class Contract {
    public static final String MODULE_PACKAGE = "com.dsh.tokclaim";
    public static final String ALIPAY_PACKAGE = "com.eg.android.AlipayGphone";
    public static final String WAKE_RECEIVER =
            "com.alipay.mobile.base.notification.widget.ButtonBroadcastReceiver";
    public static final String LOG_RECEIVER = "com.dsh.tokclaim.LogReceiver";

    public static final String ACTION_WAKE = "com.dsh.tokclaim.ACTION_WAKE";
    public static final String ACTION_RUN = "com.dsh.tokclaim.ACTION_RUN";
    public static final String ACTION_SPEED = "com.dsh.tokclaim.ACTION_SPEED";
    public static final String ACTION_SIMPLIFY = "com.dsh.tokclaim.ACTION_SIMPLIFY";
    public static final String ACTION_PING = "com.dsh.tokclaim.ACTION_PING";
    public static final String ACTION_LOG = "com.dsh.tokclaim.ACTION_LOG";
    public static final String ACTION_ALARM = "com.dsh.tokclaim.ACTION_ALARM";

    public static final String EXTRA_TOKEN = "token";
    public static final String EXTRA_SOURCE = "source";
    public static final String EXTRA_ENABLED = "enabled";
    public static final String EXTRA_HANDSHAKE = "handshake";
    public static final String EXTRA_NONCE = "nonce";
    public static final String EXTRA_LINE = "line";
    public static final String EXTRA_SLOT = "slot";

    public static final String HANDSHAKE = "dsh-tokclaim-2026-7f3c9a2e";

    public static final String PREFS = "tokclaim";
    public static final String PREF_TOKEN = "token";
    public static final String PREF_LAST_HOOK = "last_hook";
    public static final String PREF_SPEED_ENABLED = "speed_enabled";
    public static final String SPEED_PREFS = "tokclaim_speed";
    public static final String PREF_SIMPLIFY_ENABLED = "simplify_enabled";
    public static final String SIMPLIFY_PREFS = "tokclaim_simplify";
    public static final String LOG_FILE = "tokclaim.log";

    // 与已在本机 LSPilot 测试通过的 TokClaimHook 一致
    public static final String DEFAULT_TOKEN =
            "B:/39OlUJT96dh 或服z h.i.此消息打开 z hi 付保，虹宝随便开，幸福天天见  U:/B MF1954 $684";

    public static final String OPS_SIGN = "alipay.promoprod.applet.sns.sign";
    public static final String OPS_CLAIM =
            "alipay.promoprod.applet.mrchprofit.receiveWithBenefits";

    private Contract() {
    }
}
