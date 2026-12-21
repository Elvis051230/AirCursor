package com.aircursor.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 无障碍服务：代替手指执行隔空手势对应的真实触控操作。
 *  - click(x, y)  在光标位置单点
 *  - swipe(...)   在屏幕中部模拟滑动（滚动页面）
 *  - back()       全局返回
 *  - home()       回到桌面主页
 */
public class AirAccessibilityService extends AccessibilityService {

    private static final String TAG = "AirCursor-A11y";
    private static volatile AirAccessibilityService instance;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static boolean isReady() {
        return instance != null;
    }

    public static void click(float x, float y) {
        AirAccessibilityService s = instance;
        if (s != null) {
            s.doClick(x, y);
        }
    }

    public static void swipe(float x1, float y1, float x2, float y2, int durationMs) {
        AirAccessibilityService s = instance;
        if (s != null) {
            s.doSwipe(x1, y1, x2, y2, durationMs);
        }
    }

    public static void back() {
        AirAccessibilityService s = instance;
        if (s != null) {
            s.doBack();
        }
    }

    public static void home() {
        AirAccessibilityService s = instance;
        if (s != null) {
            s.doHome();
        }
    }

    // ------------------------------------------------------------------ 桌面图标位置（用于光标磁吸）

    /** 桌面（Launcher）包名集合：系统默认 HOME 应用 + 常见厂商桌面兜底 */
    private static Set<String> homePackages = null;
    private static final String[] COMMON_LAUNCHERS = {
            "com.bbk.launcher2", "com.android.launcher3", "com.android.launcher",
            "com.miui.home", "com.huawei.android.launcher", "com.honor.android.launcher",
            "com.oppo.launcher", "com.coloros.launcher", "com.oneplus.launcher",
            "com.sec.android.app.launcher", "com.google.android.apps.nexuslauncher",
            "com.meizu.flyme.launcher", "com.zte.mifavor.launcher", "com.transsion.hilauncher"
    };

    private static synchronized Set<String> getHomePackages(Context ctx) {
        if (homePackages == null) {
            Set<String> set = new HashSet<>();
            try {
                Intent intent = new Intent(Intent.ACTION_MAIN);
                intent.addCategory(Intent.CATEGORY_HOME);
                List<ResolveInfo> list = ctx.getPackageManager().queryIntentActivities(intent, 0);
                if (list != null) {
                    for (ResolveInfo ri : list) {
                        if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                            set.add(ri.activityInfo.packageName);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            for (String p : COMMON_LAUNCHERS) {
                set.add(p);
            }
            homePackages = set;
        }
        return homePackages;
    }

    /**
     * 真实屏幕尺寸（含状态栏 / 导航条区域）。Resources 的 DisplayMetrics 可能不含导航条，
     * 会让底部常用栏图标被误判为“超出屏幕”，所以优先用 Display.getRealMetrics。
     */
    private static DisplayMetrics realMetrics(Context ctx) {
        DisplayMetrics dm = new DisplayMetrics();
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null && wm.getDefaultDisplay() != null) {
                wm.getDefaultDisplay().getRealMetrics(dm);
                if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                    return dm;
                }
            }
        } catch (Throwable ignored) {
        }
        return ctx.getResources().getDisplayMetrics();
    }

    /**
     * 收集当前桌面上的图标中心坐标，返回 [x0,y0,x1,y1,...]（整屏像素坐标）。
     * 只在当前前台窗口是系统桌面（Launcher）时返回结果；在任何其它 App 里都返回 null，
     * 即“只在桌面做磁吸，不读取其它应用界面内容”。
     */
    public static float[] collectHomeSnapTargets(Context ctx) {
        AirAccessibilityService s = instance;
        if (s == null || ctx == null) {
            return null;
        }
        AccessibilityNodeInfo root = null;
        try {
            root = s.getRootInActiveWindow();
            if (root == null) {
                return null;
            }
            CharSequence pkgCs = root.getPackageName();
            String pkg = pkgCs == null ? "" : pkgCs.toString();
            if (!getHomePackages(ctx).contains(pkg)) {
                return null;
            }
            DisplayMetrics dm = realMetrics(ctx);
            int sw = dm.widthPixels;
            int sh = dm.heightPixels;
            if (sw <= 0 || sh <= 0) {
                return null;
            }
            ArrayList<float[]> centers = new ArrayList<>();
            float minSide = 30f * dm.density;
            s.collectIconNodes(root, sw, sh, minSide, centers, 0, pkg);
            if (centers.isEmpty()) {
                return null;
            }
            float[] out = new float[centers.size() * 2];
            for (int i = 0; i < centers.size(); i++) {
                out[i * 2] = centers.get(i)[0];
                out[i * 2 + 1] = centers.get(i)[1];
            }
            return out;
        } catch (Throwable t) {
            Log.w(TAG, "collectHomeSnapTargets failed", t);
            return null;
        } finally {
            // API 33 以下手动回收根节点；子节点在遍历时由调用方回收
            if (root != null && android.os.Build.VERSION.SDK_INT < 33) {
                try {
                    root.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 【仅调试版】桌面节点采集诊断结果：当前前台包名、是否桌面、命中图标数与前几个中心坐标。 */
    static String debugSnapDump(Context ctx) {
        AirAccessibilityService s = instance;
        if (s == null) {
            return "SNAPCHK service=null";
        }
        AccessibilityNodeInfo root = null;
        try {
            root = s.getRootInActiveWindow();
            if (root == null) {
                return "SNAPCHK root=null";
            }
            CharSequence p = root.getPackageName();
            String pkg = p == null ? "" : p.toString();
            float[] t = collectHomeSnapTargets(ctx);
            StringBuilder sb = new StringBuilder("SNAPCHK pkg=").append(pkg)
                    .append(" home=").append(getHomePackages(ctx).contains(pkg))
                    .append(" n=").append(t == null ? -1 : t.length / 2);
            if (t != null) {
                sb.append(" c=");
                for (int i = 0; i + 1 < t.length && i < 40; i += 2) {
                    sb.append((int) t[i]).append(",").append((int) t[i + 1]).append(";");
                }
            }
            sb.append(" nodes:");
            DisplayMetrics dm = realMetrics(ctx);
            s.debugListClickable(root, sb, 0, dm.widthPixels, dm.heightPixels, 30f * dm.density);
            return sb.toString();
        } catch (Throwable th) {
            return "SNAPCHK err=" + th;
        } finally {
            if (root != null && android.os.Build.VERSION.SDK_INT < 33) {
                try {
                    root.recycle();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 【仅调试版】列出可见且可点击的节点（类名 / 坐标 / 包名 / 标签），用于排查不同厂商桌面结构。 */
    private void debugListClickable(AccessibilityNodeInfo node, StringBuilder sb, int depth, int sw, int sh, float minSide) {
        if (node == null || depth > 30 || sb.length() > 3600) {
            return;
        }
        try {
            Rect b = new Rect();
            node.getBoundsInScreen(b);
            if (node.isVisibleToUser() && node.isClickable() && b.width() > 0 && b.height() > 0) {
                CharSequence cls = node.getClassName();
                String simple = cls == null ? "?" : cls.toString();
                int dot = simple.lastIndexOf('.');
                if (dot >= 0) {
                    simple = simple.substring(dot + 1);
                }
                CharSequence tx = node.getText();
                CharSequence ds = node.getContentDescription();
                String label = tx != null && tx.length() > 0 ? tx.toString()
                        : (ds != null && ds.length() > 0 ? ds.toString() : "");
                if (label.length() > 10) {
                    label = label.substring(0, 10);
                }
                boolean dSize = b.width() >= minSide && b.height() >= minSide
                        && b.width() <= sw * 0.34f && b.height() <= sh * 0.24f;
                boolean dIn = b.top >= sh * 0.03f && b.bottom <= sh * 0.985f
                        && b.left >= -4 && b.right <= sw + 4;
                sb.append(" [").append(simple).append(" ").append(b.left).append(",").append(b.top)
                        .append(",").append(b.right).append(",").append(b.bottom).append(" ")
                        .append(node.getPackageName()).append(" ").append(label)
                        .append(" s=").append(dSize ? 1 : 0).append(" i=").append(dIn ? 1 : 0).append("]");
            }
            int n = node.getChildCount();
            for (int i = 0; i < n; i++) {
                AccessibilityNodeInfo c = null;
                try {
                    c = node.getChild(i);
                    if (c != null) {
                        debugListClickable(c, sb, depth + 1, sw, sh, minSide);
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (c != null && android.os.Build.VERSION.SDK_INT < 33) {
                        try {
                            c.recycle();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 深度遍历桌面节点树，挑出“像桌面图标”的可点击条目并取其中心。
     * 判定：可点击、可见、带文字 / 内容描述（或图标子节点），尺寸落在图标条目的合理范围内，
     * 并排除状态栏 / 导航条区域；若条目内部有接近正方形的图标子节点，则优先用图标子节点的中心。
     * 只认桌面自身包名的节点：桌面里内嵌的第三方小部件（搜索框、时钟天气卡片、卡片推荐等）不算图标。
     */
    private void collectIconNodes(AccessibilityNodeInfo node, int sw, int sh, float minSide,
                                  ArrayList<float[]> out, int depth, String rootPkg) {
        if (node == null || depth > 30 || out.size() >= 80) {
            return;
        }
        Rect b = new Rect();
        try {
            node.getBoundsInScreen(b);
        } catch (Throwable t) {
            return;
        }
        // 只把“桌面自己包名”的节点当作候选图标；第三方小部件（搜索框、时钟天气卡片等）即使可点击也不算。
        // 注意：只过滤节点本身、仍继续向下遍历——某些厂商桌面会用一个其它包名的容器包住桌面图标 / 底部常用栏。
        boolean ownPkg = true;
        if (rootPkg != null && !rootPkg.isEmpty()) {
            CharSequence np = node.getPackageName();
            if (np != null && np.length() > 0 && !rootPkg.equals(np.toString())) {
                ownPkg = false;
            }
        }
        boolean visible = node.isVisibleToUser();
        boolean clickable = node.isClickable();
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        boolean labeled = (text != null && text.length() > 0) || (desc != null && desc.length() > 0);

        if (ownPkg && visible && clickable && b.width() > 0 && b.height() > 0) {
            float maxW = sw * 0.34f;
            float maxH = sh * 0.24f;
            boolean sizeOk = b.width() >= minSide && b.height() >= minSide
                    && b.width() <= maxW && b.height() <= maxH;
            boolean insideScreen = b.top >= sh * 0.03f && b.bottom <= sh * 0.985f
                    && b.left >= -4 && b.right <= sw + 4;
            if (sizeOk && insideScreen && (labeled || hasIconChild(node, b))) {
                float[] c = iconCenterOf(node, b);
                out.add(c);
                // 已把整个条目当作一个图标，不再深入它的子节点（避免重复收集标签 / 角标）
                return;
            }
        }
        int count = 0;
        try {
            count = node.getChildCount();
        } catch (Throwable ignored) {
        }
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = null;
            try {
                child = node.getChild(i);
            } catch (Throwable ignored) {
            }
            if (child == null) {
                continue;
            }
            try {
                collectIconNodes(child, sw, sh, minSide, out, depth + 1, rootPkg);
            } finally {
                if (android.os.Build.VERSION.SDK_INT < 33) {
                    try {
                        child.recycle();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }

    /** 条目里是否有“图标子节点”：接近正方形、高度占条目一半以上、面积占三成以上。 */
    private boolean hasIconChild(AccessibilityNodeInfo node, Rect parent) {
        int n = 0;
        try {
            n = node.getChildCount();
        } catch (Throwable ignored) {
        }
        Rect r = new Rect();
        for (int i = 0; i < n; i++) {
            AccessibilityNodeInfo c = null;
            try {
                c = node.getChild(i);
                if (c == null) {
                    continue;
                }
                c.getBoundsInScreen(r);
                if (r.width() > 0 && r.height() > 0
                        && r.width() <= parent.width() + 2 && r.height() <= parent.height() + 2) {
                    float aspect = r.width() / (float) r.height();
                    float areaRatio = (r.width() * r.height()) / (float) (parent.width() * parent.height());
                    if (aspect >= 0.65f && aspect <= 1.55f && r.height() >= parent.height() * 0.45f
                            && areaRatio >= 0.28f) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null && android.os.Build.VERSION.SDK_INT < 33) {
                    try {
                        c.recycle();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return false;
    }

    /**
     * 图标条目的精确中心：如果条目里有一个接近正方形、占比较大的图标子节点，
     * 用该子节点的中心（真正的图标中心）；否则用条目中心（大多数启动器条目 = 图标 + 文字，整体中心也可点中）。
     */
    private float[] iconCenterOf(AccessibilityNodeInfo node, Rect parent) {
        int n = 0;
        try {
            n = node.getChildCount();
        } catch (Throwable ignored) {
        }
        Rect r = new Rect();
        Rect best = null;
        float bestArea = 0f;
        for (int i = 0; i < n; i++) {
            AccessibilityNodeInfo c = null;
            try {
                c = node.getChild(i);
                if (c == null) {
                    continue;
                }
                c.getBoundsInScreen(r);
                if (r.width() > 0 && r.height() > 0
                        && r.width() <= parent.width() + 2 && r.height() <= parent.height() + 2) {
                    float aspect = r.width() / (float) r.height();
                    float areaRatio = (r.width() * r.height()) / (float) (parent.width() * parent.height());
                    float area = (float) r.width() * r.height();
                    if (aspect >= 0.65f && aspect <= 1.55f && r.height() >= parent.height() * 0.45f
                            && areaRatio >= 0.28f && area > bestArea) {
                        bestArea = area;
                        if (best == null) {
                            best = new Rect();
                        }
                        best.set(r);
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null && android.os.Build.VERSION.SDK_INT < 33) {
                    try {
                        c.recycle();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (best != null) {
            return new float[]{best.exactCenterX(), best.exactCenterY()};
        }
        return new float[]{parent.exactCenterX(), parent.exactCenterY()};
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.i(TAG, "Accessibility service connected");
    }

    @Override
    public boolean onUnbind(Intent intent) {
        if (instance == this) {
            instance = null;
        }
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // 不解析任何事件内容。唯一的节点读取是：桌面（Launcher）在前台时枚举桌面图标节点位置，供光标磁吸使用
    }

    @Override
    public void onInterrupt() {
    }

    private float clampX(float x, int w) {
        return Math.max(1f, Math.min(x, w - 2f));
    }

    private float clampY(float y, int h) {
        return Math.max(1f, Math.min(y, h - 2f));
    }

    private void doClick(final float x, final float y) {
        mainHandler.post(() -> {
            try {
                DisplayMetrics dm = getResources().getDisplayMetrics();
                Path path = new Path();
                path.moveTo(clampX(x, dm.widthPixels), clampY(y, dm.heightPixels));
                GestureDescription gesture = new GestureDescription.Builder()
                        .addStroke(new GestureDescription.StrokeDescription(path, 0, 70))
                        .build();
                dispatchGesture(gesture, null, null);
            } catch (Exception e) {
                Log.w(TAG, "click failed", e);
            }
        });
    }

    private void doSwipe(final float x1, final float y1, final float x2, final float y2,
                         final int durationMs) {
        mainHandler.post(() -> {
            try {
                DisplayMetrics dm = getResources().getDisplayMetrics();
                int w = dm.widthPixels;
                int h = dm.heightPixels;
                Path path = new Path();
                path.moveTo(clampX(x1, w), clampY(y1, h));
                path.lineTo(clampX(x2, w), clampY(y2, h));
                GestureDescription gesture = new GestureDescription.Builder()
                        .addStroke(new GestureDescription.StrokeDescription(path, 0, Math.max(60, durationMs)))
                        .build();
                dispatchGesture(gesture, null, null);
            } catch (Exception e) {
                Log.w(TAG, "swipe failed", e);
            }
        });
    }

    private void doBack() {
        mainHandler.post(() -> {
            try {
                performGlobalAction(GLOBAL_ACTION_BACK);
            } catch (Exception e) {
                Log.w(TAG, "back failed", e);
            }
        });
    }

    private void doHome() {
        mainHandler.post(() -> {
            try {
                performGlobalAction(GLOBAL_ACTION_HOME);
            } catch (Exception e) {
                Log.w(TAG, "home failed", e);
            }
        });
    }
}