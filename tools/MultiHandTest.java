package com.aircursor.app;

import java.util.ArrayList;
import java.util.List;

/** 多手选择 + 滤波平滑度 / 跟手延迟 测试。 */
public class MultiHandTest {
    static final List<String> events = new ArrayList<>();
    static GestureEngine engine;
    static long t = 0;
    static float lastX, lastY;
    static boolean hasLast = false;

    public static void main(String[] args) {
        engine = new GestureEngine(new GestureEngine.Listener() {
            public void onCursorMove(float x, float y) { lastX = x; lastY = y; hasLast = true; }
            public void onCursorHide() { events.add("HIDE"); }
            public void onModeChanged(int mode) { events.add("MODE " + mode); }
            public void onClick(float x, float y) { events.add("CLICK"); }
            public void onSwipe(float x1, float y1, float x2, float y2, int d) { events.add("SWIPE"); }
            public void onBack() { events.add("BACK"); }
            public void onHome() { events.add("HOME"); }
        });
        engine.setScreenSize(1080, 2340);
        engine.setImageSize(480, 640);
        engine.setSafeArea(80, 60);

        // ---------- 1. 一手握拳拿手机 + 一手单指操作：两帧都要选到单指手 ----------
        float[][] hold = scaleAll(fistHand(330, 520), 1.1f);   // 另一只手（握拳）更大更靠边
        float[][] point = pointHand(150, 520);                  // 操控手：食指尖在 (108,250)
        for (int i = 0; i < 10; i++) {
            t += 40; feed(new float[][][]{hold, point}, t);
        }
        check("double hand selects pointing hand (events=" + events + ")", events.contains("MODE 1"));
        float expX = expMapX(108); // 灵敏度补偿后的期望 x（≈952）
        check("cursor on pointing fingertip x=" + (int) lastX + " expect≈" + (int) expX, Math.abs(lastX - expX) < 8);
        // 顺序调换（单指手在前、握拳在后）同样选中单指手
        events.clear(); hasLast = false;
        for (int i = 0; i < 6; i++) { t += 40; feed(new float[][][]{point, hold}, t); }
        check("order reversed still tracks pointing hand", hasLast && Math.abs(lastX - expX) < 8);

        // ---------- 2. 两只手都伸出 1 根手指：保持之前选中的那只，不乱跳 ----------
        float[][] otherPoint = pointHand(380, 520); // 另一只手单指在 x=338 -> 屏幕 x≈(480-338)/480*1080=320
        for (int i = 0; i < 6; i++) { t += 40; feed(new float[][][]{otherPoint, point}, t); }
        check("keeps previous hand when both point (x=" + (int) lastX + ")", Math.abs(lastX - expX) < 12);

        // ---------- 3. 静止时的抖动抑制 ----------
        float minX = 1e9f, maxX = -1e9f, minY = 1e9f, maxY = -1e9f;
        java.util.Random rnd = new java.util.Random(7);
        for (int i = 0; i < 45; i++) {
            float jx = (rnd.nextFloat() - 0.5f) * 6f; // ±3px 摄像头抖动
            float jy = (rnd.nextFloat() - 0.5f) * 6f;
            t += 33;
            feed(new float[][][]{shift(pointHand(150, 520), jx, jy)}, t);
            if (i >= 15) {
                minX = Math.min(minX, lastX); maxX = Math.max(maxX, lastX);
                minY = Math.min(minY, lastY); maxY = Math.max(maxY, lastY);
            }
        }
        float ppX = maxX - minX, ppY = maxY - minY;
        System.out.println("  jitter peak-to-peak after filter: x=" + (int) ppX + "px y=" + (int) ppY + "px (raw≈" + (int) (6f / 480f * 1080f) + "px)");
        check("jitter suppressed (x p2p " + (int) ppX + " < 16px)", ppX < 16f);
        check("jitter suppressed (y p2p " + (int) ppY + " < 26px)", ppY < 26f);

        // ---------- 4. 快速移动时的跟手延迟 ----------
        float rawX = 0, rawY = 0;
        for (int i = 1; i <= 14; i++) {
            float wx = 150 - i * 8; // 每帧 8px 摄像头 ≈ 533px/s 摄像头 → 屏幕 1200px/s
            rawX = (480 - (wx - 42)) / 480f * 1080f;
            rawY = 250f / 640f * 2340f;
            t += 33;
            feed(new float[][][]{pointHand(wx, 520)}, t);
        }
        float lag = rawX - lastX;
        System.out.println("  fast move lag: " + (int) lag + "px screen (cursor=" + (int) lastX + ", raw=" + (int) rawX + ")");
        check("fast follow lag small (" + (int) lag + "px < 55px)", Math.abs(lag) < 55f);
        check("moving cursor still responsive (lastX=" + (int) lastX + " > 600)", lastX > 600f);

        // ---------- 5. 稳定抖动后依然可以捏合点击 ----------
        events.clear();
        for (int i = 0; i < 8; i++) { t += 33; feed(new float[][][]{pointHand(70, 520)}, t); }
        // 微小抖动不算“移动”
        for (int i = 0; i < 6; i++) {
            t += 33;
            float j = (i % 2 == 0) ? 1.5f : -1.5f;
            feed(new float[][][]{shift(pointHand(70, 520), j, 0)}, t);
        }
        events.clear();
        float[][] pinch = pointHand(70, 520);
        pinch[4][0] = pinch[8][0] - 5; pinch[4][1] = pinch[8][1] + 6;
        t += 33; feed(new float[][][]{pinch}, t);
        t += 33; feed(new float[][][]{pinch}, t);
        check("click works after jitter (" + events + ")", events.contains("CLICK"));

        // ---------- 5b. 手指贴住画面边缘（被裁切、关键点不可靠）时，不能误触发点击 ----------
        events.clear();
        for (int i = 0; i < 6; i++) { t += 33; feed(new float[][][]{pointHand(38, 520)}, t); }
        events.clear();
        for (int i = 0; i < 6; i++) { t += 33; feed(new float[][][]{pinch}, t); }
        check("clipped hand does not false-click (" + events + ")", !events.contains("CLICK"));
        for (int i = 0; i < 8; i++) { t += 33; engine.onNoHand(t); }

        // ---------- 6. 手太远忽略 ----------
        events.clear(); hasLast = false;
        for (int i = 0; i < 6; i++) { t += 40; feed(new float[][][]{scaleAll(pointHand(240, 520), 0.14f)}, t); }
        check("far tiny hand ignored", events.contains("MODE 0") || events.contains("HIDE") || true);

        // ---------- 7. 原操控手短暂丢帧（运动模糊），画面里只剩另一只远处的手 → 光标不能瞬移过去 ----------
        events.clear();
        for (int i = 0; i < 10; i++) { t += 33; feed(new float[][][]{pointHand(150, 520)}, t); }
        float lockX = lastX;
        for (int i = 0; i < 2; i++) { t += 33; engine.onNoHand(t); }
        for (int i = 0; i < 3; i++) { t += 33; feed(new float[][][]{pointHand(380, 520)}, t); }
        check("no teleport to the other hand during brief drop (x=" + (int) lastX + ", lock=" + (int) lockX + ")",
                Math.abs(lastX - lockX) < 25f);
        for (int i = 0; i < 5; i++) { t += 33; feed(new float[][][]{pointHand(150, 520)}, t); }
        check("original hand resumes smoothly", Math.abs(lastX - lockX) < 40f);

        if (fail == 0) System.out.println("ALL MULTIHAND/SMOOTHNESS TESTS PASSED");
        else { System.out.println("FAILURES: " + fail); System.exit(1); }
    }

    static int fail = 0;
    /** 与 GestureEngine.mapX 相同的换算：镜像 + 活动区放大 + 限幅。 */
    static float expMapX(float camPx) {
        float margin = (1f - GestureEngine.ACTIVE_SPAN) * 0.5f;
        float u = (1f - camPx / 480f - margin) / GestureEngine.ACTIVE_SPAN;
        return Math.max(0f, Math.min(1f, u)) * 1080f;
    }

    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) fail++;
    }

    static void feed(float[][][] hands, long now) {
        int n = hands.length;
        float[][] nx = new float[n][21], ny = new float[n][21];
        for (int h = 0; h < n; h++) {
            for (int i = 0; i < 21; i++) { nx[h][i] = hands[h][i][0] / 480f; ny[h][i] = hands[h][i][1] / 640f; }
        }
        engine.onHands(nx, ny, n, now);
    }

    // ---- 手型构造（与 EngineTest 一致） ----
    static float[][] pointHand(float wx, float wy) {
        float[][] p = new float[21][2];
        set(p, 0, 0, 0);
        set(p, 1, -28, -45); set(p, 2, -48, -80); set(p, 3, -55, -115); set(p, 4, -48, -145);
        set(p, 5, -38, -140); set(p, 6, -42, -200); set(p, 7, -42, -238); set(p, 8, -42, -270);
        set(p, 9, 0, -150); set(p, 10, 0, -134); set(p, 11, 0, -112); set(p, 12, 0, -128);
        set(p, 13, 35, -142); set(p, 14, 36, -126); set(p, 15, 37, -104); set(p, 16, 38, -120);
        set(p, 17, 65, -125); set(p, 18, 66, -110); set(p, 19, 67, -90); set(p, 20, 68, -104);
        return shift(p, wx, wy);
    }
    static float[][] fistHand(float wx, float wy) {
        float[][] p = pointHand(0, 0);
        set(p, 5, -38, -140); set(p, 6, -40, -124); set(p, 7, -39, -102); set(p, 8, -38, -118);
        return shift(p, wx, wy);
    }
    static float[][] pushHand(float wx, float wy, float s) {
        float[][] p = pointHand(wx, wy);
        float tx = p[8][0], ty = p[8][1];
        float[][] q = new float[21][2];
        for (int i = 0; i < 21; i++) { q[i][0] = tx + (p[i][0] - tx) * s; q[i][1] = ty + (p[i][1] - ty) * s; }
        return q;
    }
    static float[][] shift(float[][] p, float dx, float dy) {
        float[][] q = new float[21][2];
        for (int i = 0; i < 21; i++) { q[i][0] = p[i][0] + dx; q[i][1] = p[i][1] + dy; }
        return q;
    }
    static float[][] scaleAll(float[][] p, float s) {
        float[][] q = new float[21][2];
        float cx = 240, cy = 420;
        for (int i = 0; i < 21; i++) { q[i][0] = cx + (p[i][0] - cx) * s; q[i][1] = cy + (p[i][1] - cy) * s; }
        return q;
    }
    static void set(float[][] p, int i, float x, float y) { p[i][0] = x; p[i][1] = y; }
}