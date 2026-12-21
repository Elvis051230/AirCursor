package com.aircursor.app;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * 崩溃现场记录：把未捕获异常写到应用私有目录，下次启动时在主界面顶部展示，
 * 便于在没有 adb 的情况下定位“一启动就闪退”的真实原因。
 */
public final class CrashLog {

    private static final String FILE_NAME = "last_crash.txt";
    private static final String ERROR_FILE = "last_error.txt";
    private static volatile boolean installed = false;

    private CrashLog() {
    }

    public static void install(Context context) {
        if (installed) {
            return;
        }
        installed = true;
        final Context app = context.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    StringWriter sw = new StringWriter();
                    e.printStackTrace(new PrintWriter(sw));
                    String text = "thread=" + t.getName() + "\n" + sw;
                    FileOutputStream fo = new FileOutputStream(new File(app.getFilesDir(), FILE_NAME));
                    try {
                        fo.write(text.getBytes("UTF-8"));
                    } finally {
                        fo.close();
                    }
                } catch (Throwable ignored) {
                    // 记录失败时绝不能影响原有崩溃流程
                }
                if (prev != null) {
                    prev.uncaughtException(t, e);
                }
            }
        });
    }

    public static String read(Context context) {
        return readFile(context, FILE_NAME);
    }

    /** 运行期异常（已被捕获、不致命）：单独记录，下次启动时以小卡片提示。 */
    public static void record(Context context, String tag, Throwable e) {
        try {
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            pw.println("tag=" + tag);
            e.printStackTrace(pw);
            pw.flush();
            FileOutputStream fo = new FileOutputStream(new File(context.getFilesDir(), ERROR_FILE));
            try {
                fo.write(sw.toString().getBytes("UTF-8"));
            } finally {
                fo.close();
            }
        } catch (Throwable ignored) {
        }
    }

    public static String readError(Context context) {
        return readFile(context, ERROR_FILE);
    }

    public static void clearError(Context context) {
        File f = new File(context.getFilesDir(), ERROR_FILE);
        if (f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    private static String readFile(Context context, String name) {
        File f = new File(context.getFilesDir(), name);
        if (!f.exists()) {
            return null;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n <= 0) {
                    break;
                }
                off += n;
            }
            return new String(buf, 0, off, "UTF-8");
        } catch (Throwable e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public static void clear(Context context) {
        File f = new File(context.getFilesDir(), FILE_NAME);
        if (f.exists()) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }
}
