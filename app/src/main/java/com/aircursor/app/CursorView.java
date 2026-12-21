package com.aircursor.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.Log;
import android.view.Choreographer;
import android.view.View;

/**
 * 全屏透明悬浮层上的隔空光标。
 *
 * 由后台服务把识别引擎输出的屏幕坐标交给本 View，View 在每组 VSync（约 60/90/120Hz）里
 * 用插值把光标平滑地推向目标坐标，因此即使摄像头识别只有 25~30fps，光标移动依然流畅跟手。
 *
 * 颜色区分模式：单指 #38D6FF（青蓝） / 双指 #FFB84D（橙） / 三指 #5BE28B（绿）。
 */
public class CursorView extends View implements Choreographer.FrameCallback {

    private static final long PULSE_MS = 360L;

    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint haloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pulsePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zoneFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zoneLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;

    private int mode = GestureEngine.MODE_CURSOR;
    private int color = 0xFF38D6FF;
    private long pulseStart = -1L;

    private float screenW = 1080f;
    private float screenH = 2400f;

    private boolean shown = false;
    private float targetX = 0f;
    private float targetY = 0f;
    private float dispX = 0f;
    private float dispY = 0f;
    private boolean animating = false;
    private long lastFrameNanos = 0L;
    private boolean pulseAnimating = false;

    // ---- 性能采样（自检/调试用）：记录每个 VSync 的帧时间与光标位置 ----
    private boolean perfOn = false;
    private final java.util.ArrayList<Long> perfT = new java.util.ArrayList<>();
    private final java.util.ArrayList<Float> perfX = new java.util.ArrayList<>();
    private final java.util.ArrayList<Float> perfY = new java.util.ArrayList<>();

    // 识别不到 / 识别困难时的屏内提示
    private String hint = null;
    private long hintSince = 0L;
    private final Paint hintBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF hintRect = new RectF();
    // 三指模式下的动作标签（“返回” / “回主页”）
    private final Paint tagBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tagText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tagRect = new RectF();
    private boolean backHome = false;
    /** 是否已吸附到桌面图标中心（由引擎磁吸状态决定） */
    private boolean snapped = false;

    public CursorView(Context context) {
        super(context);
        dp = context.getResources().getDisplayMetrics().density;
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(2.6f * dp);
        dotPaint.setStyle(Paint.Style.FILL);
        haloPaint.setStyle(Paint.Style.FILL);
        pulsePaint.setStyle(Paint.Style.STROKE);
        pulsePaint.setStrokeWidth(2.2f * dp);
        zoneFill.setStyle(Paint.Style.FILL);
        zoneLine.setStyle(Paint.Style.STROKE);
        zoneLine.setStrokeWidth(1.6f * dp);
        zoneLine.setPathEffect(new DashPathEffect(new float[]{8f * dp, 7f * dp}, 0f));
        hintBg.setStyle(Paint.Style.FILL);
        hintBg.setColor(0xE6101A2A);
        hintBorder.setStyle(Paint.Style.STROKE);
        hintBorder.setStrokeWidth(1.6f * dp);
        hintBorder.setColor(0xFFFFB84D);
        hintText.setColor(0xFFF2F6FC);
        hintText.setTextSize(14f * dp);
        hintText.setAntiAlias(true);
        tagBg.setStyle(Paint.Style.FILL);
        tagBg.setColor(0xE6101A2A);
        tagText.setColor(0xFF5BE28B);
        tagText.setTextSize(13f * dp);
        tagText.setTextAlign(Paint.Align.CENTER);
        tagText.setAntiAlias(true);
        applyModeColor();
    }

    /** 引擎坐标系对应的屏幕尺寸（像素）。 */
    public void setScreenSize(float w, float h) {
        if (w > 0 && h > 0) {
            screenW = w;
            screenH = h;
        }
    }

    public void setMode(int newMode) {
        if (mode != newMode) {
            mode = newMode;
            applyModeColor();
            invalidate();
        }
    }

    /** 三指模式下：true 表示本次在底部滑动区起手（上滑回主页），false 表示普通返回。 */
    public void setBackHome(boolean home) {
        if (backHome != home) {
            backHome = home;
            invalidate();
        }
    }

    /** 是否已吸附到桌面图标中心（true 时在光标外画一圈锁定环反馈）。 */
    public void setSnapped(boolean s) {
        if (snapped != s) {
            snapped = s;
            postInvalidate();
        }
    }

    public boolean isCursorVisible() {
        return shown;
    }

    /** 设置光标目标位置（屏幕像素坐标）。 */
    public void setTarget(float x, float y) {
        targetX = x;
        targetY = y;
        if (!shown) {
            shown = true;
            dispX = x;
            dispY = y;
            pulseStart = -1L;
            invalidate();
        }
        startAnim();
    }

    public void hideCursor() {
        if (shown) {
            shown = false;
            invalidate();
        }
    }

    /**
     * 显示一条屏内提示（识别不到手 / 离太远 / 太近 / 光线太暗等）。
     * 传 null 表示恢复正常，提示自动消失。
     */
    public void setHint(String text) {
        if (text == null ? hint == null : text.equals(hint)) {
            return;
        }
        hint = text;
        hintSince = SystemClock.uptimeMillis();
        // 可能来自相机分析线程，必须走 postInvalidate
        postInvalidate();
    }

    public void pulse() {
        pulseStart = SystemClock.uptimeMillis();
        invalidate();
    }

    /** 开始采样光标动画帧率与轨迹（自检模式）。 */
    public void perfStart() {
        perfT.clear();
        perfX.clear();
        perfY.clear();
        perfOn = true;
    }

    /** 结束采样并输出统计：帧率、帧间隔 P95/最大、每帧位移、静止段抖动。返回摘要字符串。 */
    public String perfStopAndLog(String label) {
        perfOn = false;
        int n = perfT.size();
        if (n < 5) {
            Log.i("AirCursor-Perf", label + " samples=" + n + " (too few)");
            return "samples=" + n;
        }
        long t0 = perfT.get(0);
        long tEnd = perfT.get(n - 1);
        double durSec = (tEnd - t0) / 1e9;
        double fps = (n - 1) / Math.max(1e-3, durSec);

        // 帧间隔
        double[] iv = new double[n - 1];
        for (int i = 1; i < n; i++) iv[i - 1] = (perfT.get(i) - perfT.get(i - 1)) / 1e6;
        java.util.Arrays.sort(iv);
        double p50 = iv[(int) (iv.length * 0.50)];
        double p95 = iv[Math.min(iv.length - 1, (int) (iv.length * 0.95))];
        double max = iv[iv.length - 1];

        // 每帧位移
        double sumStep = 0, maxStep = 0;
        for (int i = 1; i < n; i++) {
            double d = Math.hypot(perfX.get(i) - perfX.get(i - 1), perfY.get(i) - perfY.get(i - 1));
            sumStep += d;
            if (d > maxStep) maxStep = d;
        }
        double avgStep = sumStep / (n - 1);

        // 末尾 600ms 视为静止段：算位置标准差
        double sx = 0, sy = 0, sxx = 0, syy = 0;
        int m = 0;
        for (int i = n - 1; i >= 0 && (tEnd - perfT.get(i)) < 600_000_000L; i--) {
            double x = perfX.get(i), y = perfY.get(i);
            sx += x; sy += y; sxx += x * x; syy += y * y; m++;
        }
        double sd = 0;
        if (m > 2) {
            double mx = sx / m, my = sy / m;
            double vx = sxx / m - mx * mx, vy = syy / m - my * my;
            sd = Math.sqrt(Math.max(0, vx + vy));
        }

        String out = String.format(java.util.Locale.US,
                "%s frames=%d dur=%.2fs fps=%.1f interval(ms) p50=%.1f p95=%.1f max=%.1f | step(px) avg=%.1f max=%.1f | tailStd(px)=%.2f",
                label, n, durSec, fps, p50, p95, max, avgStep, maxStep, sd);
        Log.i("AirCursor-Perf", out);
        Diag.log(getContext(), "PERF " + out);
        return out;
    }

    private void startAnim() {
        if (!animating) {
            animating = true;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        animating = false;
        if (!shown) {
            return;
        }
        float dx = targetX - dispX;
        float dy = targetY - dispY;
        if (dx * dx + dy * dy > 0.02f) {
            // 自适应插值：离目标远就几乎直接跟手（不拖尾、不“橡皮筋”），
            // 离目标近则缓一点收口（停住时不抖、不来回微摆）；
            // 再按真实帧间隔换算，60/90/120Hz 手感一致。
            float dist = (float) Math.sqrt(dx * dx + dy * dy);
            float k = 0.34f + 0.62f * Math.min(1f, dist / (screenW * 0.09f));
            float dtMs = lastFrameNanos > 0 ? (frameTimeNanos - lastFrameNanos) / 1_000_000f : 16.7f;
            if (dtMs < 4f) dtMs = 4f;
            if (dtMs > 40f) dtMs = 40f;
            float steps = Math.max(1f, dtMs / 16.7f);
            k = 1f - (float) Math.pow(1f - k, steps);
            dispX += dx * k;
            dispY += dy * k;
            animating = true;
            lastFrameNanos = frameTimeNanos;
            Choreographer.getInstance().postFrameCallback(this);
        } else {
            dispX = targetX;
            dispY = targetY;
        }
        if (perfOn) {
            perfT.add(frameTimeNanos);
            perfX.add(dispX);
            perfY.add(dispY);
        }
        invalidate();
    }

    /**
     * 双指模式下画出四条边的“可滑动区”，提醒用户只能从边缘起手滑动。
     * 光标所在的那条边会高亮。
     */
    private void drawSwipeZones(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        float sideW = w * GestureEngine.ZONE_SIDE_RATIO;
        float topH = h * GestureEngine.ZONE_TOP_RATIO;
        float bottomH = h * GestureEngine.ZONE_BOTTOM_RATIO;

        float cx = dispX * (w / screenW);
        float cy = dispY * (h / screenH);

        int zone = zoneOf(cx, cy, w, h, sideW, topH, bottomH);

        // 底：极淡填充
        zoneFill.setColor(0xFFFFB84D);
        zoneFill.setAlpha(16);
        canvas.drawRect(0, 0, sideW, h, zoneFill);
        canvas.drawRect(w - sideW, 0, w, h, zoneFill);
        canvas.drawRect(0, 0, w, topH, zoneFill);
        canvas.drawRect(0, h - bottomH, w, h, zoneFill);

        // 高亮当前所在滑动区
        if (zone > 0) {
            zoneFill.setAlpha(46);
            if (zone == 1) {
                canvas.drawRect(0, 0, sideW, h, zoneFill);
            } else if (zone == 2) {
                canvas.drawRect(w - sideW, 0, w, h, zoneFill);
            } else if (zone == 3) {
                canvas.drawRect(0, 0, w, topH, zoneFill);
            } else {
                canvas.drawRect(0, h - bottomH, w, h, zoneFill);
            }
        }

        // 虚分隔线
        zoneLine.setColor(0xFFFFB84D);
        zoneLine.setAlpha(110);
        canvas.drawLine(sideW, 0, sideW, h, zoneLine);
        canvas.drawLine(w - sideW, 0, w - sideW, h, zoneLine);
        canvas.drawLine(0, topH, w, topH, zoneLine);
        canvas.drawLine(0, h - bottomH, w, h - bottomH, zoneLine);
    }

    /** 1=左 2=右 3=上 4=下 0=不在任何滑动区。 */
    private int zoneOf(float cx, float cy, float w, float h, float sideW, float topH, float bottomH) {
        if (cx <= sideW) return 1;
        if (cx >= w - sideW) return 2;
        if (cy <= topH) return 3;
        if (cy >= h - bottomH) return 4;
        return 0;
    }

    private void applyModeColor() {
        switch (mode) {
            case GestureEngine.MODE_SCROLL:
                color = 0xFFFFB84D;
                break;
            case GestureEngine.MODE_BACK:
                color = 0xFF5BE28B;
                break;
            case GestureEngine.MODE_CURSOR:
            default:
                color = 0xFF38D6FF;
                break;
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (getWidth() == 0 || getHeight() == 0) {
            return;
        }
        if (!shown) {
            drawHint(canvas);
            return;
        }
        if (mode == GestureEngine.MODE_SCROLL) {
            drawSwipeZones(canvas);
        }
        // 引擎使用整屏像素坐标；View 实际尺寸若因挖孔/系统栏略有差异，这里按比例换算
        float sx = getWidth() / screenW;
        float sy = getHeight() / screenH;
        float cx = dispX * sx;
        float cy = dispY * sy;
        float r = 18f * dp;

        // 外发光
        haloPaint.setColor(color);
        haloPaint.setAlpha(40);
        canvas.drawCircle(cx, cy, r + 6f * dp, haloPaint);

        // 外环
        ringPaint.setColor(color);
        ringPaint.setAlpha(255);
        canvas.drawCircle(cx, cy, r, ringPaint);

        // 内圈细环
        ringPaint.setAlpha(120);
        canvas.drawCircle(cx, cy, r * 0.55f, ringPaint);

        // 已吸附到桌面图标中心：外圈加一圈“锁定环 + 四个刻度”，提示现在点击会稳稳落在图标中心
        if (snapped && mode == GestureEngine.MODE_CURSOR) {
            ringPaint.setColor(color);
            ringPaint.setAlpha(215);
            float sr = r + 8f * dp;
            canvas.drawCircle(cx, cy, sr, ringPaint);
            float tick = 5f * dp;
            float off = sr + 2.5f * dp;
            canvas.drawLine(cx, cy - off, cx, cy - off - tick, ringPaint);
            canvas.drawLine(cx, cy + off, cx, cy + off + tick, ringPaint);
            canvas.drawLine(cx - off, cy, cx - off - tick, cy, ringPaint);
            canvas.drawLine(cx + off, cy, cx + off + tick, cy, ringPaint);
        }

        // 中心点
        dotPaint.setColor(Color.WHITE);
        canvas.drawCircle(cx, cy, 5.5f * dp, dotPaint);

        // 三指模式：在光标上方标出这次会执行的动作（返回 / 回主页），让用户滑之前心里有数
        if (mode == GestureEngine.MODE_BACK) {
            drawBackTag(canvas, cx, cy, r);
        }

        // 点击 / 滑动涟漪
        if (pulseStart >= 0) {
            long elapsed = SystemClock.uptimeMillis() - pulseStart;
            if (elapsed >= 0 && elapsed < PULSE_MS) {
                float t = elapsed / (float) PULSE_MS;
                float pr = r + t * 24f * dp;
                pulsePaint.setColor(color);
                pulsePaint.setAlpha((int) (230 * (1f - t)));
                canvas.drawCircle(cx, cy, pr, pulsePaint);
                pulseAnimating = true;
                postInvalidateOnAnimation();
            } else {
                pulseStart = -1L;
                pulseAnimating = false;
            }
        }

        drawHint(canvas);
    }

    /** 三指手势标签：底部区域内显示“↑ 松手回主页”，其余区域显示“↓ 下滑返回”。 */
    private void drawBackTag(Canvas canvas, float cx, float cy, float r) {
        String label = backHome ? "↑ 上滑回主页" : "↓ 下滑返回";
        float tw = tagText.measureText(label);
        float padH = 10f * dp;
        float h = tagText.getTextSize() + 12f * dp;
        float w = tw + padH * 2f;
        float left = cx - w * 0.5f;
        float bottom = cy - r - 12f * dp;
        float top = bottom - h;
        // 贴到屏幕顶部时改画在光标下方，避免被裁掉
        if (top < 8f * dp) {
            top = cy + r + 12f * dp;
            bottom = top + h;
        }
        // 左右不出屏
        if (left < 8f * dp) left = 8f * dp;
        if (left + w > getWidth() - 8f * dp) left = getWidth() - 8f * dp - w;
        tagRect.set(left, top, left + w, bottom);
        canvas.drawRoundRect(tagRect, h * 0.5f, h * 0.5f, tagBg);
        float baseline = top + 6f * dp + tagText.getTextSize() * 0.92f;
        canvas.drawText(label, left + w * 0.5f, baseline, tagText);
    }

    /** 在屏幕下方画一条提示气泡：说明为什么识别不到 / 识别困难。 */
    private void drawHint(Canvas canvas) {
        try {
            drawHintInner(canvas);
        } catch (Throwable ignored) {
            // 绘制提示失败时宁可只显示光标，也不能让悬浮层崩掉
        }
    }

    private void drawHintInner(Canvas canvas) {
        if (hint == null || hint.isEmpty()) {
            return;
        }
        float w = getWidth();
        float h = getHeight();
        float maxTextW = w - 72f * dp;

        // 手动折行（中英混排按字符测量宽度）
        java.util.List<String> lines = new java.util.ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < hint.length(); i++) {
            char c = hint.charAt(i);
            line.append(c);
            if (hintText.measureText(line.toString()) > maxTextW || c == '\n') {
                if (c == '\n') {
                    line.setLength(line.length() - 1);
                }
                lines.add(line.toString());
                line.setLength(0);
            }
        }
        if (line.length() > 0) {
            lines.add(line.toString());
        }
        if (lines.isEmpty()) {
            return;
        }

        float lineH = hintText.getTextSize() * 1.45f;
        float boxW = 0f;
        for (String l : lines) {
            boxW = Math.max(boxW, hintText.measureText(l));
        }
        boxW = Math.min(boxW + 36f * dp, w - 32f * dp);
        float boxH = lines.size() * lineH + 24f * dp;
        float left = (w - boxW) * 0.5f;
        float bottom = h - 96f * dp;
        float top = bottom - boxH;
        hintRect.set(left, top, left + boxW, bottom);

        // 出现后轻微淡入
        long shownFor = SystemClock.uptimeMillis() - hintSince;
        float alpha = Math.min(1f, 0.35f + shownFor / 220f);
        hintBg.setAlpha((int) (230 * alpha));
        hintBorder.setAlpha((int) (255 * alpha));
        hintText.setAlpha((int) (255 * alpha));
        canvas.drawRoundRect(hintRect, 18f * dp, 18f * dp, hintBg);
        canvas.drawRoundRect(hintRect, 18f * dp, 18f * dp, hintBorder);

        float ty = top + 12f * dp + hintText.getTextSize();
        for (String l : lines) {
            float tx = (w - hintText.measureText(l)) * 0.5f;
            canvas.drawText(l, tx, ty, hintText);
            ty += lineH;
        }
        if (alpha < 1f) {
            postInvalidateOnAnimation();
        }
    }
}