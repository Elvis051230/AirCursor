package com.aircursor.app;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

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
        // 仅用于派发手势，不读取屏幕内容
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