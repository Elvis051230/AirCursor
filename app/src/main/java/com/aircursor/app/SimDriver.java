package com.aircursor.app;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 【仅调试版可用】自检驱动：用合成的手部 21 关键点直接喂给 GestureEngine。
 *
 * 目的：在没有真人把手放到摄像头前的情况下，把「引擎识别 → 光标动画 → 无障碍手势」整条链路
 * 在真机上跑一遍：光标是否跟手、点按是否落在瞄准点并打开应用、滑动/返回是否被正确派发、
 * 提示气泡是否在对应状态出现。
 *
 * 坐标为前置画面像素（480 x 640，竖屏正向、未镜像），与 MediaPipe 输出经归一化后等价。
 */
final class SimDriver {

    private static final String TAG = "AirCursor-Sim";
    static final int IMG_W = 480;
    static final int IMG_H = 640;
    /** 与引擎里的灵敏度补偿一致：画面中央 72% 活动区映射到整屏。 */
    private static final float SPAN = GestureEngine.ACTIVE_SPAN;
    private static final float MARGIN = (1f - SPAN) * 0.5f;
    private static final long FRAME_MS = 33L;

    private final Context ctx;
    private final Handler handler;
    private final GestureEngine engine;
    private final CursorView cursorView;

    private boolean running = false;
    private Runnable pending = null;

    SimDriver(Context ctx, Handler handler, GestureEngine engine, CursorView cursorView) {
        this.ctx = ctx;
        this.handler = handler;
        this.engine = engine;
        this.cursorView = cursorView;
    }

    void stop() {
        running = false;
        if (pending != null) {
            handler.removeCallbacks(pending);
            pending = null;
        }
    }

    // ------------------------------------------------------------------ 对外入口

    /**
     * seq: cursor / pinch / swipe_left / swipe_right / swipe_down / swipe_up / back / home / fist / far / near
     *      反例（不应触发手势）：swipe_mid / swipe_short / back_up / back_hold / pinch_hold / hide /
     *      home_short / home_side / home_down；pinch_retry 用于验证连续两次点击
     */
    void start(String seq, float u, float v) {
        stop();
        engine.reset();
        engine.setImageSize(IMG_W, IMG_H);
        running = true;
        List<Object> plan = new ArrayList<>();
        switch (seq == null ? "" : seq) {
            case "cursor":
                buildCursor(plan);
                break;
            case "pinch":
                buildPinch(plan, u, v);
                break;
            case "swipe_left":
                buildHorizontalSwipe(plan, true);
                break;
            case "swipe_right":
                buildHorizontalSwipe(plan, false);
                break;
            case "swipe_down":
                buildVerticalSwipe(plan, true);
                break;
            case "swipe_up":
                buildVerticalSwipe(plan, false);
                break;
            case "back":
                buildBack(plan);
                break;
            case "home":
                // 三指在底部滑动区起手向上滑 -> 回主页（HOME）
                buildHome(plan);
                break;
            case "home_short":
                // 反例：底部区域起手但只上滑约 6.5% 屏高（低于 18% 阈值）-> 不应触发任何手势
                buildHomeShort(plan);
                break;
            case "home_side":
                // 反例：底部区域起手横向移动 -> 不应触发回主页 / 返回
                buildHomeSide(plan);
                break;
            case "home_down":
                // 反例：底部区域起手向下滑 -> 不应触发回主页（也不应误当返回）
                buildHomeDown(plan);
                break;
            case "fist":
                // 握拳：五指全部蜷起（食指指尖收回掌心附近，不再伸直）
                for (int i = 0; i < 16; i++) plan.add(fist(250f, 480f));
                break;
            case "far":
                // 很小的手：掌心尺度 150px * 0.15 = 22.5 < 30 -> 判定“离太远”
                for (int i = 0; i < 16; i++) plan.add(scaled(point(240f, 520f, true), 0.15f));
                break;
            case "near":
                // 手贴到画面上沿：多个关键点被画面边缘截断 -> 判定“离太近 / 太靠边”
                for (int i = 0; i < 16; i++) plan.add(point(30f, 60f, true));
                break;
            case "swipe_mid":
                // 反例：双指在屏幕中部（不在四条边的滑动区）横移 -> 不应触发滑动
                buildMidSwipe(plan);
                break;
            case "swipe_short":
                // 反例：从右侧滑动区起手但位移太小（约 10% 屏宽 < 13% 阈值）-> 不应触发滑动
                buildShortSwipe(plan);
                break;
            case "back_up":
                // 反例：三指往上移 -> 不应触发返回
                buildBackUp(plan);
                break;
            case "back_hold":
                // 反例：三指静止不动 -> 不应触发返回
                for (int i = 0; i < 20; i++) plan.add(threeAtMid(camXForScreenU(0.5f), IMG_H * 0.26f));
                break;
            case "pinch_hold":
                // 捏合保持 16 帧 -> 只允许触发一次点击（防连点）
                buildPinchHold(plan, u, v);
                break;
            case "pinch_retry":
                // 点一次 -> 松手到自然指姿（拇食指距离约 0.59 倍掌心）-> 再点一次；应产生两次 CLICK
                buildPinchRetry(plan, u, v);
                break;
            case "two_bottom_noisy":
                // 双指在底部滑动区上滑，同时无名指指尖被噪声“拉长”（旧版会误数成三指 -> 回主页）
                // 期望：正常派发 SWIPE，且绝不出现 mode=3 / HOME / BACK
                buildTwoBottomNoisy(plan);
                break;
            case "shake_pinch":
                // 手机晃动（IMU 报运动中）时捏合不点击；手机静止后再捏合应点击一次
                buildShakePinch(plan, u, v);
                break;
            case "hide":
                // 先单指划出一段光标，再握拳 -> 光标应隐藏（mode 1 -> 0）
                buildHide(plan);
                break;
            case "stop":
            default:
                running = false;
                Log.i(TAG, "seq=" + seq + " (none)");
                return;
        }
        Log.i(TAG, "seq=" + seq + " start, frames=" + plan.size());
        Diag.log(ctx, "SIM seq=" + seq + " start frames=" + plan.size());
        play(plan, 0);
    }

    private void play(final List<Object> plan, final int idx) {
        if (!running) {
            return;
        }
        if (idx >= plan.size()) {
            running = false;
            pending = null;
            Log.i(TAG, "seq done");
            Diag.log(ctx, "SIM seq done");
            return;
        }
        Object o = plan.get(idx);
        if (o instanceof float[][]) {
            float[][] p = (float[][]) o;
            float[] nx = new float[21];
            float[] ny = new float[21];
            for (int i = 0; i < 21; i++) {
                nx[i] = p[i][0] / IMG_W;
                ny[i] = p[i][1] / IMG_H;
            }
            engine.onHand(nx, ny, SystemClock.uptimeMillis());
            if (idx % 4 == 0) {
                Diag.log(ctx, "SIM f=" + idx + " " + engine.debugState());
            }
        } else if (o instanceof String) {
            String marker = (String) o;
            if (marker.startsWith("PERF_START") && cursorView != null) {
                cursorView.perfStart();
            } else if (marker.startsWith("PERF_STOP:") && cursorView != null) {
                cursorView.perfStopAndLog(marker.substring("PERF_STOP:".length()));
            } else if (marker.equals("NOHAND")) {
                engine.onNoHand(SystemClock.uptimeMillis());
            } else if (marker.equals("RESET")) {
                engine.reset();
            } else if (marker.equals("MOTION_ON")) {
                engine.setDeviceMotion(2.5f, 3.0f, SystemClock.uptimeMillis());
            } else if (marker.equals("MOTION_OFF")) {
                engine.setDeviceMotion(0f, 0f, SystemClock.uptimeMillis());
            }
        }
        pending = new Runnable() {
            @Override
            public void run() {
                play(plan, idx + 1);
            }
        };
        handler.postDelayed(pending, FRAME_MS);
    }

    // ------------------------------------------------------------------ 场景编排

    /** 单指光标：先画圆（约 4 秒），再静止 1 秒，采样帧率 / 帧间隔 / 静止抖动。 */
    private void buildCursor(List<Object> plan) {
        float[][] base = point(250f, 480f, true);
        for (int i = 0; i < 6; i++) plan.add(base);
        plan.add("PERF_START:cursor");
        float cx = 208f, cy = 200f, rx = 100f, ry = 150f; // 食指尖的圆心与半径
        // 从起始指尖 (208, 210) 平滑过渡到圆周起点，避免统计里出现一次“假跳变”
        float tipStartX = 208f, tipStartY = 210f;
        float firstX = cx + rx, firstY = cy;
        for (int i = 1; i <= 12; i++) {
            float k = i / 12f;
            plan.add(pointAtTip(tipStartX + (firstX - tipStartX) * k,
                    tipStartY + (firstY - tipStartY) * k, true));
        }
        int n = 120;
        for (int i = 1; i <= n; i++) {
            double th = 2 * Math.PI * i / n;
            float tipX = cx + (float) (rx * Math.cos(th));
            float tipY = cy + (float) (ry * Math.sin(th));
            plan.add(pointAtTip(tipX, tipY, true));
        }
        // 从圆周平滑回到圆心，再静止 1 秒（约 30 帧）
        for (int i = 1; i <= 10; i++) {
            float k = i / 10f;
            plan.add(pointAtTip(firstX + (cx - firstX) * k, firstY + (cy - firstY) * k, true));
        }
        for (int i = 0; i < 30; i++) plan.add(pointAtTip(cx, cy, true));
        plan.add("PERF_STOP:cursor-circle");
        for (int i = 0; i < 10; i++) plan.add("NOHAND");
    }

    /** 捏合点击：光标移动到 (u,v) 屏幕位置停稳后，拇食指接触 -> 点击。 */
    private void buildPinch(List<Object> plan, float u, float v) {
        float tx = camXForScreenU(u);
        float ty = camYForScreenV(v);
        float sx = 208f, sy = 200f; // 起始食指尖（屏幕中心附近）
        // 目标贴近屏幕底部（如桌面底部常用栏图标）时，全尺寸手型的手腕会被画面下沿裁掉，
        // 按所需比例缩小手型（等效真机上手离摄像头稍远一点），保证整只手都在画面内。
        float s = 1f;
        if (ty + 280f > IMG_H - 8) {
            s = Math.max(0.3f, (IMG_H - 8 - ty) / 280f);
        }
        for (int i = 0; i < 8; i++) plan.add(pointAtTip(sx, sy, true));
        for (int i = 1; i <= 10; i++) {
            float k = i / 10f;
            plan.add(pointAtTip(sx + (tx - sx) * k, sy + (ty - sy) * k, true));
        }
        for (int i = 0; i < 30; i++) plan.add(pointAtTipScaled(tx, ty, s));
        for (int i = 0; i < 6; i++) plan.add(pinchAtTipScaled(tx, ty, s));
        for (int i = 0; i < 8; i++) plan.add(pointAtTipScaled(tx, ty, s));
        for (int i = 0; i < 10; i++) plan.add("NOHAND");
    }

    /** 双指横向滑动：从右/左边缘滑动区起手。rightStart=true 表示从右边缘起手向左滑（翻下一页）。 */
    private void buildHorizontalSwipe(List<Object> plan, boolean rightStart) {
        float uStart = rightStart ? 0.86f : 0.14f;
        float uEnd = rightStart ? 0.66f : 0.34f;
        float my = camYForScreenV(0.5f);
        // 进入双指模式并停稳
        for (int i = 0; i < 12; i++) plan.add(twoAtMid(camXForScreenU(uStart), my));
        float m1 = camXForScreenU(uStart);
        float m2 = camXForScreenU(uEnd);
        int steps = 9;
        for (int i = 1; i <= steps; i++) {
            plan.add(twoAtMid(m1 + (m2 - m1) * i / steps, my));
        }
        // 模拟手指收回（反向移动）- 不应再次触发滑动
        for (int i = 1; i <= 6; i++) {
            plan.add(twoAtMid(m1 + (m2 - m1) + (m2 - m1) * (-i / 6f), my));
        }
        for (int i = 0; i < 10; i++) plan.add("NOHAND");
    }

    /** 双指纵向滑动：从上/下边缘滑动区起手。fromTop=true 表示从顶部起手向下滑。 */
    private void buildVerticalSwipe(List<Object> plan, boolean fromTop) {
        float vStart = fromTop ? 0.10f : 0.86f;
        float vEnd = fromTop ? 0.27f : 0.66f;
        float mx = camXForScreenU(0.5f);
        // 起手点贴近画面底部时，手腕会超出画面下沿被裁掉，改用小一号手型（等效真机上手略远）
        float sc = fromTop ? 1f : 0.45f;
        for (int i = 0; i < 12; i++) plan.add(twoAtMidScaled(mx, camYForScreenV(vStart), sc));
        float m1 = camYForScreenV(vStart);
        float m2 = camYForScreenV(vEnd);
        int steps = 9;
        for (int i = 1; i <= steps; i++) {
            plan.add(twoAtMidScaled(mx, m1 + (m2 - m1) * i / steps, sc));
        }
        for (int i = 0; i < 10; i++) plan.add("NOHAND");
    }

    /** 三指下滑返回。 */
    private void buildBack(List<Object> plan) {
        float mx = camXForScreenU(0.5f);
        float y0 = IMG_H * 0.26f;
        for (int i = 0; i < 12; i++) plan.add(threeAtMid(mx, y0));
        int steps = 9;
        for (int i = 1; i <= steps; i++) {
            plan.add(threeAtMid(mx, y0 + 20f * i));
        }
        for (int i = 0; i < 10; i++) plan.add("NOHAND");
    }

    /** 底部区域三指回主页用的小号手型比例：三指指尖贴近屏幕底部时，手腕会超出前置画面下沿，缩小手型避免被裁切。 */
    private static final float HOME_HAND_SCALE = 0.45f;

    /** 三指在底部滑动区起手（屏幕高度 86% 处，处于底部 18% 滑动区内）向上滑 90px 画面（约 19.5% 屏高）。 */
    private void buildHome(List<Object> plan) {
        float mx = camXForScreenU(0.5f);
        float y0 = camYForScreenV(0.86f);
        for (int i = 0; i < 12; i++) plan.add(threeAtMidScaled(mx, y0, HOME_HAND_SCALE));
        int steps = 9;
        for (int i = 1; i <= steps; i++) {
            plan.add(threeAtMidScaled(mx, y0 - 10f * i, HOME_HAND_SCALE));
        }
        for (int i = 0; i < 10; i++) plan.add("NOHAND");
    }

    /** 反例：底部区域起手上滑距离不足（6 步 × 5px = 30px ≈ 6.5% 屏高 < 18%）。 */
    private void buildHomeShort(List<Object> plan) {
        float mx = camXForScreenU(0.5f);
        float y0 = camYForScreenV(0.86f);
        for (int i = 0; i < 12; i++) plan.add(threeAtMidScaled(mx, y0, HOME_HAND_SCALE));
        for (int i = 1; i <= 6; i++) {
            plan.add(threeAtMidScaled(mx, y0 - 5f * i, HOME_HAND_SCALE));
        }
        for (int i = 0; i < 10; i++) plan.add("NOHAND");
    }

    /** 反例：底部区域起手横向移动（约 14.5% 屏宽）。 */
    private void buildHomeSide(List<Object> plan) {
        float mx = camXForScreenU(0.5f);
        float y0 = camYForScreenV(0.86f);
        for (int i = 0; i < 12; i++) plan.add(threeAtMidScaled(mx, y0, HOME_HAND_SCALE));
        for (int i = 1; i <= 8; i++) {
            plan.add(threeAtMidScaled(mx + 6.25f * i, y0, HOME_HAND_SCALE));
        }
        for (int i = 0; i < 10; i++) plan.add("NOHAND");
    }

    /** 反例：底部区域（84% 高度处）起手向下滑 9 步 × 8px。 */
    private void buildHomeDown(List<Object> plan) {
        float mx = camXForScreenU(0.5f);
        float y0 = camYForScreenV(0.84f);
        for (int i = 0; i < 12; i++) plan.add(threeAtMidScaled(mx, y0, HOME_HAND_SCALE));
        for (int i = 1; i <= 9; i++) {
            plan.add(threeAtMidScaled(mx, y0 + 8f * i, HOME_HAND_SCALE));
        }
        for (int i = 0; i < 10; i++) plan.add("NOHAND");
    }

    /** 反例：屏幕中部双指横移（不在滑动区）。 */
    private void buildMidSwipe(List<Object> plan) {
        float my = camYForScreenV(0.5f);
        float x1 = camXForScreenU(0.62f);
        float x2 = camXForScreenU(0.30f);
        for (int i = 0; i < 12; i++) plan.add(twoAtMid(x1, my));
        int steps = 9;
        for (int i = 1; i <= steps; i++) {
            plan.add(twoAtMid(x1 + (x2 - x1) * i / steps, my));
        }
        for (int i = 0; i < 8; i++) plan.add("NOHAND");
    }

    /** 反例：右侧滑动区起手但只移动 10% 屏宽（低于 13% 阈值）。 */
    private void buildShortSwipe(List<Object> plan) {
        float my = camYForScreenV(0.5f);
        float x1 = camXForScreenU(0.86f);
        float x2 = camXForScreenU(0.76f);
        for (int i = 0; i < 12; i++) plan.add(twoAtMid(x1, my));
        int steps = 6;
        for (int i = 1; i <= steps; i++) {
            plan.add(twoAtMid(x1 + (x2 - x1) * i / steps, my));
        }
        for (int i = 0; i < 8; i++) plan.add("NOHAND");
    }

    /** 反例：三指向上滑。 */
    private void buildBackUp(List<Object> plan) {
        float mx = camXForScreenU(0.5f);
        float y0 = IMG_H * 0.52f;
        for (int i = 0; i < 12; i++) plan.add(threeAtMid(mx, y0));
        int steps = 9;
        for (int i = 1; i <= steps; i++) {
            plan.add(threeAtMid(mx, y0 - 20f * i));
        }
        for (int i = 0; i < 8; i++) plan.add("NOHAND");
    }

    /** 捏合保持：只触发一次点击。 */
    private void buildPinchHold(List<Object> plan, float u, float v) {
        float tx = camXForScreenU(u);
        float ty = camYForScreenV(v);
        for (int i = 0; i < 20; i++) plan.add(pointAtTip(tx, ty, true));
        for (int i = 0; i < 16; i++) plan.add(pinchAtTip(tx, ty));
        for (int i = 0; i < 10; i++) plan.add("NOHAND");
    }

    /** 连续两次点击：第一次点击后松手到自然指姿（拇食指并未张得很开），应能再次点击。 */
    private void buildPinchRetry(List<Object> plan, float u, float v) {
        float tx = camXForScreenU(u);
        float ty = camYForScreenV(v);
        float sx = 208f, sy = 200f;
        for (int i = 0; i < 8; i++) plan.add(pointAtTip(sx, sy, true));
        for (int i = 1; i <= 10; i++) {
            float k = i / 10f;
            plan.add(pointAtTip(sx + (tx - sx) * k, sy + (ty - sy) * k, true));
        }
        for (int i = 0; i < 30; i++) plan.add(pointAtTip(tx, ty, true));
        for (int i = 0; i < 6; i++) plan.add(pinchAtTip(tx, ty));       // 第 1 次点击
        for (int i = 0; i < 30; i++) plan.add(pointRelaxedAtTip(tx, ty)); // 松手约 1 秒
        for (int i = 0; i < 6; i++) plan.add(pinchAtTip(tx, ty));       // 第 2 次点击
        for (int i = 0; i < 10; i++) plan.add("NOHAND");
    }

    /** 在双指手型上把无名指指尖“噪声拉长”（PIP 仍折叠在 MCP 下方，只把指尖 16 拉到 MCP 上方）。 */
    private static float[][] withNoisyRing(float[][] p, float s) {
        float[][] q = new float[21][2];
        for (int i = 0; i < 21; i++) { q[i][0] = p[i][0]; q[i][1] = p[i][1]; }
        q[16][0] = q[13][0] + 2f * s;
        q[16][1] = q[13][1] - 48f * s;
        return q;
    }

    /** 双指底部滑动区上滑 + 无名指噪声：应保持双指滑动，不应变成三指 / 回主页。 */
    private void buildTwoBottomNoisy(List<Object> plan) {
        float mx = camXForScreenU(0.5f);
        float y0 = camYForScreenV(0.86f);
        float s = 0.45f;
        for (int i = 0; i < 12; i++) plan.add(twoAtMidScaled(mx, y0, s));
        for (int i = 1; i <= 10; i++) {
            plan.add(withNoisyRing(twoAtMidScaled(mx, y0 - 10f * i, s), s));
        }
        for (int i = 0; i < 8; i++) plan.add("NOHAND");
    }

    /** 晃动时捏合不点击，静止后捏合点击一次。 */
    private void buildShakePinch(List<Object> plan, float u, float v) {
        float tx = camXForScreenU(u);
        float ty = camYForScreenV(v);
        for (int i = 0; i < 24; i++) plan.add(pointAtTip(tx, ty, true));
        for (int i = 0; i < 14; i++) {
            plan.add("MOTION_ON");
            plan.add(pinchAtTip(tx + ((i % 2 == 0) ? 3f : -3f), ty));
        }
        for (int i = 0; i < 14; i++) {
            plan.add("MOTION_OFF");
            plan.add(pointAtTip(tx, ty, true));
        }
        for (int i = 0; i < 5; i++) plan.add(pinchAtTip(tx, ty));
        for (int i = 0; i < 8; i++) plan.add("NOHAND");
    }

    /** 单指比划几帧后握拳：光标应从显示变为隐藏。 */
    private void buildHide(List<Object> plan) {
        float tipX = 208f, tipY = 210f;
        for (int i = 0; i < 16; i++) plan.add(pointAtTip(tipX + i * 2f, tipY, true));
        for (int i = 0; i < 14; i++) plan.add(fist(250f + i * 2f, 482f));
        for (int i = 0; i < 8; i++) plan.add("NOHAND");
    }

    // ------------------------------------------------------------------ 坐标换算与手型

    /** 屏幕横坐标比例 u（0~1）对应的前置画面像素 x（镜像）。 */
    static float camXForScreenU(float u) {
        return IMG_W * (1f - (MARGIN + u * SPAN));
    }

    /** 屏幕纵坐标比例 v（0~1）对应的前置画面像素 y。 */
    static float camYForScreenV(float v) {
        return IMG_H * (MARGIN + v * SPAN);
    }

    /** 以手腕为中心的“单指点按”手型：食指伸直，其余弯曲。参数为手腕像素坐标。 */
    private static float[][] point(float wx, float wy, boolean dummy) {
        float[][] p = new float[21][2];
        set(p, 0, 0, 0);
        // 拇指收起
        set(p, 1, -28, -45); set(p, 2, -48, -80); set(p, 3, -55, -115); set(p, 4, -48, -145);
        // 食指伸直（指尖 8 在手腕上方 270px、左侧 42px）
        set(p, 5, -38, -140); set(p, 6, -42, -200); set(p, 7, -42, -238); set(p, 8, -42, -270);
        // 中指弯曲
        set(p, 9, 0, -150); set(p, 10, 0, -134); set(p, 11, 0, -112); set(p, 12, 0, -128);
        // 无名指弯曲
        set(p, 13, 35, -142); set(p, 14, 36, -126); set(p, 15, 37, -104); set(p, 16, 38, -120);
        // 小指弯曲
        set(p, 17, 65, -125); set(p, 18, 66, -110); set(p, 19, 67, -90); set(p, 20, 68, -104);
        return shift(p, wx, wy);
    }

    /** 握拳手型：在单指手型基础上把食指蜷回掌心。参数为手腕像素坐标。 */
    private static float[][] fist(float wx, float wy) {
        float[][] p = point(wx, wy, true);
        set(p, 5, -38, -140); set(p, 6, -40, -124); set(p, 7, -39, -102); set(p, 8, -38, -118);
        return p;
    }

    /** 让食指尖落在 (tipX, tipY) 的单指手型。 */
    private static float[][] pointAtTip(float tipX, float tipY, boolean dummy) {
        return point(tipX + 42f, tipY + 270f, dummy);
    }

    /** 松手后的自然指姿：食指尖位置不变，拇指自然收在食指下方（拇食指距离约 0.59 倍掌心尺度）。 */
    private static float[][] pointRelaxedAtTip(float tipX, float tipY) {
        float[][] p = pointAtTip(tipX, tipY, true);
        p[4][0] = tipX + 12f; p[4][1] = tipY + 88f;
        return p;
    }

    /** 捏合手型：拇指尖贴到食指尖旁边（与单元测试里的 pinch 一致）。 */
    private static float[][] pinchAtTip(float tipX, float tipY) {
        float[][] p = pointAtTip(tipX, tipY, true);
        p[4][0] = tipX - 6f;  p[4][1] = tipY + 8f;
        p[3][0] = tipX + 20f; p[3][1] = tipY + 55f;
        return p;
    }

    /** 以食指尖为锚点缩放后的单指手型。 */
    private static float[][] pointAtTipScaled(float tipX, float tipY, float s) {
        return scaleAboutTip(pointAtTip(tipX, tipY, true), tipX, tipY, s);
    }

    /** 以食指尖为锚点缩放后的捏合手型。 */
    private static float[][] pinchAtTipScaled(float tipX, float tipY, float s) {
        return scaleAboutTip(pinchAtTip(tipX, tipY), tipX, tipY, s);
    }

    private static float[][] scaleAboutTip(float[][] p, float tipX, float tipY, float s) {
        if (s >= 0.999f) return p;
        float[][] q = new float[21][2];
        for (int i = 0; i < 21; i++) {
            q[i][0] = tipX + (p[i][0] - tipX) * s;
            q[i][1] = tipY + (p[i][1] - tipY) * s;
        }
        return q;
    }

    /** 食指 + 中指伸出，食中指指尖中点在画面 (mx,my)。 */
    private static float[][] twoAtMid(float mx, float my) {
        float[][] p = point(0, 0, true);
        set(p, 9, 0, -150); set(p, 10, 1, -210); set(p, 11, 2, -250); set(p, 12, 2, -276);
        // 指尖 8 = (-42,-270)，指尖 12 = (2,-276)，中点 = (-20,-273)
        return shift(p, mx + 20f, my + 273f);
    }

    /** 食指 + 中指 + 无名指伸出，三指指尖均值在画面 (mx,my)。 */
    private static float[][] threeAtMid(float mx, float my) {
        float[][] p = point(0, 0, true);
        set(p, 9, 0, -150); set(p, 10, 1, -210); set(p, 11, 2, -250); set(p, 12, 2, -276);
        set(p, 13, 35, -142); set(p, 14, 35, -205); set(p, 15, 36, -245); set(p, 16, 36, -270);
        // 三指尖均值 = ((-42)+2+36)/3 = -1.33, ((-270)+(-276)+(-270))/3 = -272
        return shift(p, mx + 1.33f, my + 272f);
    }

    /** 三指手型（可缩放）：三指指尖均值落在画面 (mx,my)，避免贴近画面底部时手腕被裁掉。 */
    private static float[][] threeAtMidScaled(float mx, float my, float s) {
        float[][] base = point(0, 0, true);
        set(base, 9, 0, -150); set(base, 10, 1, -210); set(base, 11, 2, -250); set(base, 12, 2, -276);
        set(base, 13, 35, -142); set(base, 14, 35, -205); set(base, 15, 36, -245); set(base, 16, 36, -270);
        // 手腕在原点时，三指指尖均值为 (-1.333, -272)
        return shift(scaled(base, s), mx + 1.333f * s, my + 272f * s);
    }

    /** 双指手型（可缩放）：靠近画面底部时用小一号的手，避免手腕超出画面被裁掉。 */
    private static float[][] twoAtMidScaled(float mx, float my, float s) {
        float[][] base = point(0, 0, true);
        set(base, 9, 0, -150); set(base, 10, 1, -210); set(base, 11, 2, -250); set(base, 12, 2, -276);
        // 手腕在原点时，食中指指尖中点在 (-20, -273)
        return shift(scaled(base, s), mx + 20f * s, my + 273f * s);
    }

    private static float[][] scaled(float[][] p, float s) {
        float[][] q = new float[21][2];
        for (int i = 0; i < 21; i++) {
            q[i][0] = p[0][0] + (p[i][0] - p[0][0]) * s;
            q[i][1] = p[0][1] + (p[i][1] - p[0][1]) * s;
        }
        return q;
    }


    private static float[][] shift(float[][] p, float dx, float dy) {
        float[][] q = new float[21][2];
        for (int i = 0; i < 21; i++) {
            q[i][0] = p[i][0] + dx;
            q[i][1] = p[i][1] + dy;
        }
        return q;
    }

    private static void set(float[][] p, int i, float x, float y) {
        p[i][0] = x;
        p[i][1] = y;
    }

    static String fmt(float x, float y) {
        return String.format(Locale.US, "(%.1f, %.1f)", x, y);
    }
}