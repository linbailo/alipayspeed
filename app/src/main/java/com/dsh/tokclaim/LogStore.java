package com.dsh.tokclaim;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class LogStore {
    private static final Object LOCK = new Object();
    private static final int MAX_LINES = 2000;
    private static final long MAX_BYTES = 512L * 1024L;

    private LogStore() {
    }

    public static void append(Context context, String line) {
        if (line == null) {
            return;
        }
        synchronized (LOCK) {
            try {
                File file = new File(context.getFilesDir(), Contract.LOG_FILE);
                String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
                byte[] data = (time + " " + line + "\n").getBytes(StandardCharsets.UTF_8);
                try (FileOutputStream out = new FileOutputStream(file, true)) {
                    out.write(data);
                }
                if (file.length() > MAX_BYTES) {
                    trim(file);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static void trim(File file) {
        try {
            String all = readFile(file);
            String[] lines = all.split("\n", -1);
            int start = Math.max(0, lines.length - MAX_LINES);
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < lines.length; i++) {
                if (i > start) {
                    sb.append('\n');
                }
                sb.append(lines[i]);
            }
            String out = sb.toString();
            long bytes = out.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_BYTES) {
                out = out.substring(Math.max(0, out.length() - (int) (MAX_BYTES / 2)));
            }
            try (FileOutputStream fos = new FileOutputStream(file, false)) {
                fos.write(out.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    public static String read(Context context) {
        synchronized (LOCK) {
            try {
                File file = new File(context.getFilesDir(), Contract.LOG_FILE);
                return readFile(file);
            } catch (Throwable t) {
                return "";
            }
        }
    }

    public static void clear(Context context) {
        synchronized (LOCK) {
            try {
                File file = new File(context.getFilesDir(), Contract.LOG_FILE);
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            } catch (Throwable ignored) {
            }
        }
    }

    public static void setLastHook(Context context, long time) {
        SharedPreferences prefs = context.getSharedPreferences(Contract.PREFS, Context.MODE_PRIVATE);
        prefs.edit().putLong(Contract.PREF_LAST_HOOK, time).apply();
    }

    public static long getLastHook(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(Contract.PREFS, Context.MODE_PRIVATE);
        return prefs.getLong(Contract.PREF_LAST_HOOK, 0L);
    }

    public static String getToken(Context context) {
        // 设置界面已移除吱口令；始终使用内置的已测试口令。
        return Contract.DEFAULT_TOKEN;
    }

    public static void setToken(Context context, String token) {
        // 兼容旧版本调用；设置界面已不再暴露吱口令。
    }

    public static boolean isSpeedEnabled(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(Contract.PREFS, Context.MODE_PRIVATE);
        return prefs.getBoolean(Contract.PREF_SPEED_ENABLED, true);
    }

    public static void setSpeedEnabled(Context context, boolean enabled) {
        SharedPreferences prefs = context.getSharedPreferences(Contract.PREFS, Context.MODE_PRIVATE);
        prefs.edit().putBoolean(Contract.PREF_SPEED_ENABLED, enabled).apply();
    }

    public static void migrateSimplifyDefault(Context context) {
        try {
            SharedPreferences prefs = context.getSharedPreferences(
                    Contract.PREFS, Context.MODE_PRIVATE);
            if (!prefs.getBoolean("simplify_migrated_1_5", false)) {
                prefs.edit().putBoolean(Contract.PREF_SIMPLIFY_ENABLED, true)
                        .putBoolean("simplify_migrated_1_5", true).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isSimplifyEnabled(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(Contract.PREFS, Context.MODE_PRIVATE);
        return prefs.getBoolean(Contract.PREF_SIMPLIFY_ENABLED, true);
    }

    public static void setSimplifyEnabled(Context context, boolean enabled) {
        SharedPreferences prefs = context.getSharedPreferences(Contract.PREFS, Context.MODE_PRIVATE);
        prefs.edit().putBoolean(Contract.PREF_SIMPLIFY_ENABLED, enabled).apply();
    }

    private static String readFile(File file) {
        if (!file.exists()) {
            return "";
        }
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }
}
