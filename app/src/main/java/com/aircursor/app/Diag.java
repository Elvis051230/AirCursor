package com.aircursor.app;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 调试日志落盘：部分手机系统（如 OriginOS）会屏蔽第三方应用的 logcat 输出，
 * debug 包把自检/性能日志同时写进应用私有目录 diag.log，便于 adb run-as 读取。
 */
final class Diag {
    private static final Object LOCK = new Object();

    private Diag() {
    }

    static void log(Context ctx, String line) {
        if (ctx == null) {
            return;
        }
        // 正式版不落盘调试日志：省掉每帧的磁盘写入，也避免长期占用存储
        if ((ctx.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) {
            return;
        }
        try {
            synchronized (LOCK) {
                Context app = ctx.getApplicationContext();
                File f = new File(app.getFilesDir(), "diag.log");
                if (f.length() > 1024 * 1024) {
                    File old = new File(app.getFilesDir(), "diag.old");
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                    //noinspection ResultOfMethodCallIgnored
                    f.renameTo(old);
                }
                FileOutputStream fo = new FileOutputStream(f, true);
                try {
                    fo.write((System.currentTimeMillis() + " " + line + "\n").getBytes("UTF-8"));
                } finally {
                    fo.close();
                }
            }
        } catch (Throwable ignored) {
        }
    }
}
