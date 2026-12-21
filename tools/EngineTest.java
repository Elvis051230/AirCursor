package com.aircursor.app;

import java.util.ArrayList;
import java.util.List;

public class EngineTest {
    static final List<String> events = new ArrayList<>();
    static GestureEngine engine;
    static long t = 0;
    static int lastCx = -1, lastCy = -1;

    public static void main(String[] args) {
        engine = new GestureEngine(new GestureEngine.Listener() {
            public void onCursorMove(float x, float y) { lastCx = (int) x; lastCy = (int) y; if (events.isEmpty() || !events.get(events.size()-1).startsWith("MOVE")) ev("MOVE " + (int)x + "," + (int)y); }
            public void onCursorHide() { ev("HIDE"); }
            public void onModeChanged(int mode) { ev("MODE " + mode); }
            public void onClick(float x, float y) { ev("CLICK " + (int)x + "," + (int)y); }
            public void onSwipe(float x1, float y1, float x2, float y2, int d) { ev("SWIPE " + (int)x1 + "," + (int)y1 + "->" + (int)x2 + "," + (int)y2); }
            public void onBack() { ev("BACK"); }
            public void onHome() { ev("HOME"); }
        });
        engine.setScreenSize(1080, 2340);
        engine.setImageSize(480, 640);
        engine.setSafeArea(80, 60);

        // ---------- 1. one finger cursor ----------
        // pointing hand: wrist (240,520), index tip (198,250)
        frameN(pointHand(240, 520), 12);
        check("entered cursor", events.contains("MODE 1"));
        check("cursor near tip (" + lastCx + "," + lastCy + ")", Math.abs(lastCx - 671) <= 2 && Math.abs(lastCy - 814) <= 2);

        // move hand left in camera -> screen cursor right (mirror)
        for (int i = 1; i <= 12; i++) {
            frame(pointHand(240 - i * 8, 520), 1);
        }
        int cx = lastCx;
        check("cursor mirrored to right (" + cx + ")", cx > 800);

        // ---------- 2. 前推不再触发点击（v1.5 起只保留捏合点击） ----------
        for (int i = 0; i < 20; i++) frame(pointHand(144, 520), 1); // settle & stable
        events.clear();
        for (int i = 1; i <= 6; i++) frame(pushHand(144, 520, 1.30f + i * 0.02f), 1);
        check("push toward camera no longer clicks (" + events + ")", !hasPrefix("CLICK"));

        // ---------- 3. pinch click（拇指与食指接触） ----------
        for (int i = 0; i < 24; i++) frame(pointHand(144, 520), 1);
        events.clear();
        float[][] pinch = pointHand(144, 520);
        pinch[4][0] = pinch[8][0] - 6; pinch[4][1] = pinch[8][1] + 8;
        pinch[3][0] = pinch[8][0] + 20; pinch[3][1] = pinch[8][1] + 55;
        frame(pinch, 1);
        check("pinch not yet (needs 2 frames)", !hasPrefix("CLICK"));
        frame(pinch, 1);
        check("pinch click fired", hasPrefix("CLICK"));
        String pc0 = firstPrefix("CLICK");
        check("pinch fires at aim point (" + pc0 + ")", pc0 != null && pc0.startsWith("CLICK 971"));

        // ---------- 3b. 食指略微弯曲的捏合也能点击 ----------
        for (int i = 0; i < 24; i++) frame(pointHand(144, 520), 1);
        events.clear();
        float[][] curlPinch = pointHand(144, 520);
        curlPinch[7][0] = 144 - 44; curlPinch[7][1] = 520 - 240;
        curlPinch[8][0] = 144 - 46; curlPinch[8][1] = 520 - 226;
        curlPinch[4][0] = 144 - 48; curlPinch[4][1] = 520 - 220;
        for (int i = 0; i < 8; i++) frame(curlPinch, 1);
        check("curled-index pinch still clicks (" + events + ")", hasPrefix("CLICK"));

        // ---------- 3c. 捏合时指尖被带动，光标冻结在瞄准位置不变 ----------
        for (int i = 0; i < 24; i++) frame(pointHand(144, 520), 1);
        events.clear();
        for (int i = 1; i <= 4; i++) {
            float[][] drift = pointHand(144 + i * 5f, 520 - i * 6f);
            drift[4][0] = drift[8][0] - 4; drift[4][1] = drift[8][1] + 6;
            frame(drift, 1);
        }
        check("pinch with drifting fingertip clicks (" + events + ")", hasPrefix("CLICK"));
        String pc = firstPrefix("CLICK");
        int pcx = pc == null ? -1 : Integer.parseInt(pc.split(" ")[1].split(",")[0]);
        int pcy = pc == null ? -1 : Integer.parseInt(pc.split(" ")[1].split(",")[1]);
        check("click stays at frozen aim point (" + pcx + "," + pcy + ")", Math.abs(pcx - 971) <= 25 && Math.abs(pcy - 814) <= 25);

        // ---------- 3d. 点击一次后松手到“自然指姿”（拇食指距离≈0.59 倍掌心，低于旧版 0.72 的松开阈值）→ 能马上再点 ----------
        for (int i = 0; i < 24; i++) frame(pointHand(144, 520), 1);
        events.clear();
        frame(pinch, 1); frame(pinch, 1);
        check("3d first click fired", countPrefix("CLICK") == 1);
        // 松手：拇指自然收在食指下方，指尖到食指尖 89px ≈ 0.59 × 掌心(150px)（旧版要 >0.72 才解锁）
        float[][] relaxed = pointHand(144, 520);
        relaxed[4][0] = 114; relaxed[4][1] = 338;
        for (int i = 0; i < 26; i++) frame(relaxed, 1); // 1.04s > 650ms 冷却
        check("3d relaxed pose itself does not click again (" + events + ")", countPrefix("CLICK") == 1);
        frame(pinch, 1); frame(pinch, 1);
        check("3d second click after relaxing to natural pose fires (" + events + ")", countPrefix("CLICK") == 2);

        // ---------- 3e. 一直保持捏合不松手 → 冷却结束后也不会自动连点 ----------
        for (int i = 0; i < 60; i++) frame(pinch, 1); // 2.4s，远超 650ms 冷却
        check("3e holding pinch does not auto-repeat (" + countPrefix("CLICK") + " clicks)", countPrefix("CLICK") == 2);

        // ---------- 3f. 松手幅度较小（拇食指距离≈0.44 倍掌心，处于 0.40~0.48 之间）→ 连续 3 帧离开捏合区后也能解锁 ----------
        float[][] halfRelaxed = pointHand(144, 520);
        halfRelaxed[4][0] = 110; halfRelaxed[4][1] = 315; // 距食指尖 65px ≈ 0.43 × 掌心
        for (int i = 0; i < 26; i++) frame(halfRelaxed, 1);
        frame(pinch, 1); frame(pinch, 1);
        check("3f re-arm works after small release (0.43 palm) (" + events + ")", countPrefix("CLICK") == 3);

        // ---------- 3g. 松开后又快速捏一下（冷却期内）不触发，冷却结束后再捏才触发 ----------
        for (int i = 0; i < 30; i++) frame(relaxed, 1);           // 松手 1.2s，已完成解锁
        events.clear();
        for (int i = 0; i < 20; i++) frame(pointHand(144, 520), 1); // 再空闲一会儿
        frame(pinch, 1); frame(pinch, 1);
        check("3g click after re-arm fires (" + events + ")", countPrefix("CLICK") == 1);

        // ---------- 4. two finger scroll：只允许从屏幕四条边的滑动区起手 ----------
        events.clear();
        frameN(twoHand(240, 520), 7);
        check("entered scroll mode", events.contains("MODE 2"));
        check("no swipe during settle", !hasPrefix("SWIPE"));

        // 4a. 屏幕中部起手：向上 / 向左都不应派发（防误触）
        events.clear();
        for (int i = 1; i <= 8; i++) frame(shift(twoHand(240, 520), 0, -i * 8), 1); // 手上移，但没进顶部滑动区
        check("mid-screen vertical swipe ignored (" + events + ")", !hasPrefix("SWIPE"));
        events.clear();
        for (int i = 1; i <= 10; i++) frame(shift(twoHand(240, 456), i * 10, 0), 1);
        check("mid-screen horizontal swipe ignored (" + events + ")", !hasPrefix("SWIPE"));

        // 4b. 顶部滑动区起手，手向下 -> 派发一次向下滑动
        events.clear();
        frameN(twoHand(240, 380), 8);
        for (int i = 1; i <= 12; i++) frame(shift(twoHand(240, 380), 0, i * 10), 1);
        check("top-zone vertical swipe dispatched (" + events + ")", hasPrefix("SWIPE"));
        String sw = firstPrefix("SWIPE");
        check("swipe direction follows hand down (y2>y1)", sw != null
                && Integer.parseInt(sw.split("->")[0].split(",")[1]) < Integer.parseInt(sw.split("->")[1].split(",")[1]));

        // 4c. 滑完收手：手继续下探到底，然后往回抬（反向移动）不应再反向翻一次
        int swBefore = countPrefix("SWIPE");
        for (int i = 1; i <= 6; i++) frame(shift(twoHand(240, 380), 0, 120 + i * 8), 1);
        for (int i = 1; i <= 14; i++) frame(shift(twoHand(240, 380), 0, 168 - i * 10), 1);
        check("retract does not reverse-swipe (" + events + ")", countPrefix("SWIPE") == swBefore);

        // 4d. 手回到上方滑动区里停稳、越过间隔后，才允许下一次滑动
        events.clear();
        frameN(twoHand(240, 408), 15);
        check("no swipe while re-arming", !hasPrefix("SWIPE"));
        for (int i = 1; i <= 12; i++) frame(shift(twoHand(240, 408), 0, i * 10), 1);
        check("second swipe after pause (" + events + ")", hasPrefix("SWIPE"));

        // 4e. 右侧滑动区起手，手朝画面中线移动 -> 屏幕光标向左滑
        events.clear();
        frameN(twoHand(110, 380), 12);
        for (int i = 1; i <= 10; i++) frame(twoHand(110 + i * 10, 380), 1);
        check("right-zone horizontal swipe dispatched (" + events + ")", hasPrefix("SWIPE"));
        String sw2 = firstPrefix("SWIPE");
        String leftPart = sw2 == null ? "" : sw2.split(" ")[1].split(",")[0];
        String rightPart = sw2 == null ? "" : sw2.split("->")[1].split(",")[0];
        check("horizontal swipe follows hand (x1>x2, swipe left)", sw2 != null
                && Integer.parseInt(leftPart) > Integer.parseInt(rightPart));

        // 4f. 跟踪跳变（手瞬间从中部跳到顶部）不应误触发滑动
        events.clear();
        frameN(twoHand(240, 520), 8);
        frame(twoHand(240, 300), 1);
        check("tracking jump does not swipe (" + events + ")", !hasPrefix("SWIPE"));

        // ---------- 5. three finger back ----------
        events.clear();
        // 刚从双指滑动切过来：双指→三指有保护期（刚滑过的一小段时间内不切三指），所以多喂几帧等保护期过去
        frameN(threeHand(240, 520), 16);
        check("entered back mode", events.contains("MODE 3"));
        check("no back immediately", !hasPrefix("BACK"));
        events.clear();
        // raise hand first (anchor should follow upward, no trigger)
        for (int i = 1; i <= 6; i++) frame(shift(threeHand(240, 520), 0, -i * 27), 1);
        check("raising 3 fingers does not trigger back", !hasPrefix("BACK"));
        // slow drift down: 2px per 40ms frame for 3.2s -> should never trigger
        for (int i = 1; i <= 80; i++) {
            frame(shift(threeHand(240, 520), 0, -162 + i * 2), 1);
        }
        check("slow drift does not trigger back (" + events + ")", !hasPrefix("BACK"));
        // raise again, then fast swipe down: 30px per 40ms frame, 8 frames = 240px cam (~37% img height)
        for (int i = 1; i <= 6; i++) frame(shift(threeHand(240, 520), 0, -i * 25), 1);
        for (int i = 1; i <= 8; i++) {
            frame(shift(threeHand(240, 520), 0, -150 + i * 30), 1);
        }
        check("fast swipe down triggers back (" + events + ")", hasPrefix("BACK"));
        frameN(shift(threeHand(240, 520), 0, 90), 4);
        check("back latched single shot", countPrefix("BACK") == 1);

        // ---------- 5b. 三指在底部区域上滑 -> 回主页 ----------
        float hx = 240f, hs = 0.45f;
        float hy = 486f; // 前置画面 y=486 -> 屏幕高度约 86%，处于底部 18% 滑动区内
        engine.reset(); events.clear();
        frameN(threeAt(hx, hy, hs), 12);
        check("entered back mode from bottom zone", events.contains("MODE 3"));
        check("bottom-zone start flagged as home", engine.isBackHomeZone());
        events.clear();
        for (int i = 1; i <= 9; i++) frame(threeAt(hx, hy - 10f * i, hs), 1);
        check("bottom-zone three-finger up swipe triggers home (" + events + ")", hasPrefix("HOME"));
        check("home swipe does not trigger back", !hasPrefix("BACK"));
        frameN(threeAt(hx, hy - 90f, hs), 4);
        check("home latched single shot", countPrefix("HOME") == 1);

        // 5b-2 反例：底部区域起手，但只上滑约 6.5% 屏高（低于 18% 阈值）-> 不触发
        engine.reset(); events.clear();
        frameN(threeAt(hx, hy, hs), 12);
        check("re-entered bottom zone", engine.isBackHomeZone());
        events.clear();
        for (int i = 1; i <= 6; i++) frame(threeAt(hx, hy - 5f * i, hs), 1);
        check("short upward move in bottom zone not home (" + events + ")", !hasPrefix("HOME") && !hasPrefix("BACK"));

        // 5b-3 反例：底部区域起手横向移动 -> 不触发
        engine.reset(); events.clear();
        frameN(threeAt(hx, hy, hs), 12);
        for (int i = 1; i <= 8; i++) frame(threeAt(hx + 6.25f * i, hy, hs), 1);
        check("sideways in bottom zone not home/back (" + events + ")", !hasPrefix("HOME") && !hasPrefix("BACK"));

        // 5b-4 反例：底部区域起手向下滑 -> 既不是回主页也不当成返回
        engine.reset(); events.clear();
        float hy2 = 476f; // 屏幕高度约 84%
        frameN(threeAt(hx, hy2, hs), 12);
        check("bottom zone (84%) flagged as home", engine.isBackHomeZone());
        for (int i = 1; i <= 9; i++) frame(threeAt(hx, hy2 + 8f * i, hs), 1);
        check("downward in bottom zone not home/back (" + events + ")", !hasPrefix("HOME") && !hasPrefix("BACK"));

        // 5b-5 反例：三指在屏幕中部起手向上滑 -> 不属于主页区域（且不触发）
        engine.reset(); events.clear();
        frameN(threeHand(240, 520), 8);
        check("mid-screen three fingers not flagged as home", events.contains("MODE 3") && !engine.isBackHomeZone());
        for (int i = 1; i <= 9; i++) frame(threeHand(240, 520 - 20f * i), 1);
        check("mid-screen up swipe not home/back (" + events + ")", !hasPrefix("HOME") && !hasPrefix("BACK"));

        // ---------- 6. fist hides ----------
        events.clear();
        frameN(fistHand(240, 520), 16);
        check("fist hides cursor (" + events + ")", hasPrefix("HIDE") && events.contains("MODE 0"));

        // ---------- 7. hand too far ignored ----------
        events.clear();
        frameN(scaleAll(pointHand(240, 520), 0.12f), 8);
        check("tiny hand ignored", events.isEmpty());

        // ---------- 8. quick 1->2 transition should not click ----------
        events.clear();
        frameN(pointHand(240, 520), 10);
        frameN(twoHand(240, 520), 2);
        frameN(pointHand(240, 520), 2);
        check("no click during finger switching", !hasPrefix("CLICK"));

        // ---------- 9. fast hand movement prevents click ----------
        events.clear();
        frameN(pointHand(240, 520), 10);
        for (int i = 1; i <= 6; i++) frame(pointHand(240 - i * 10, 520), 1);
        // now push while cursor still gliding (smoothing lag -> moving) - only 2 frames later
        frame(pushHand(180, 520, 1.40f), 1);
        frame(pushHand(180, 520, 1.40f), 1);
        check("click blocked while cursor still moving", !hasPrefix("CLICK"));

        // ---------- 10. 灵敏度补偿：手只在前置画面内圈活动，光标也能到达屏幕四角 ----------
        events.clear();
        frameN(pointHand(90, 370), 30);   // 食指尖在画面内圈右上角 (48,100)，离画面边缘还有 48px
        check("compensation reaches right-top edge (" + lastCx + "," + lastCy + ")", lastCx >= 1070 && lastCy <= 60);
        for (int i = 1; i <= 24; i++) {   // 平滑移到内圈左下角：手稍远一点（0.5 倍大小），食指尖 (432,500)
            float k = i / 24f;
            frame(scaledPoint(90 + (453 - 90) * k, 370 + (635 - 370) * k, 1f + (0.5f - 1f) * k), 1);
        }
        frameN(scaledPoint(453, 635, 0.5f), 60);
        check("compensation reaches left-bottom edge (" + lastCx + "," + lastCy + ")", lastCx <= 15 && lastCy >= 2070);
        for (int i = 1; i <= 24; i++) {   // 保持同样远近，平滑回到画面正中：食指尖 (240,320)
            float k = i / 24f;
            frame(scaledPoint(453 + (261 - 453) * k, 635 + (455 - 635) * k, 0.5f), 1);
        }
        frameN(scaledPoint(261, 455, 0.5f), 30);
        check("compensation maps frame centre to screen centre (" + lastCx + "," + lastCy + ")", Math.abs(lastCx - 540) <= 15 && Math.abs(lastCy - 1170) <= 30);

        // ---------- 11. 手机转动补偿：手不动、手机转动 → 补偿后光标仍停在指尖处 ----------
        events.clear();
        engine.reset();
        engine.setCameraFocal(380f);
        float[][] base11 = pointHand(240, 520);
        frameN(base11, 20);
        int cx11 = lastCx, cy11 = lastCy;
        // 模拟手机绕竖直轴(y)偏航：每帧 40ms 内转 0.02 rad（≈0.5 rad/s）；画面里手整体向 raw x+ 漂 380*0.02=7.6px/帧
        // （15 帧累计偏 114px，手始终留在画面内；不补偿时光标会偏出约 356px 屏幕像素）
        float ryStep = 0.02f;
        float driftX = 0f;
        for (int i = 1; i <= 15; i++) {
            driftX += 380f * ryStep;
            t += 40;
            engine.setFrameRotation(0f, ryStep, 0f);
            feedHand(shift(base11, driftX, 0), t);
        }
        check("yaw rotation compensated, cursor stays (" + lastCx + "," + lastCy + " vs " + cx11 + "," + cy11 + ")",
                Math.abs(lastCx - cx11) <= 12 && Math.abs(lastCy - cy11) <= 12);
        // 俯仰：每帧 rx=0.02 rad → 画面里手向 raw y− 漂 380*0.02=7.6px/帧（x 保持在上一步偏航累计的位置）
        float rxStep = 0.02f;
        float driftY = 0f;
        for (int i = 1; i <= 10; i++) {
            driftY -= 380f * rxStep;
            t += 40;
            engine.setFrameRotation(rxStep, 0f, 0f);
            feedHand(shift(base11, driftX, driftY), t);
        }
        check("pitch rotation compensated, cursor stays (" + lastCx + "," + lastCy + ")",
                Math.abs(lastCx - cx11) <= 14 && Math.abs(lastCy - cy11) <= 14);

        // ---------- 12. 手机晃动（IMU 检测到运动）：不误点击、光标限速不乱飞；静止后恢复点击 ----------
        events.clear();
        engine.reset();
        engine.setCameraFocal(0f);
        for (int i = 0; i < 24; i++) { t += 40; engine.setDeviceMotion(0f, 0f, t); feedHand(pointHand(144, 520), t); }
        events.clear();
        for (int i = 0; i < 5; i++) { t += 40; engine.setDeviceMotion(2.0f, 4.0f, t); feedHand(pointHand(144, 520), t); }
        for (int i = 0; i < 4; i++) { t += 40; engine.setDeviceMotion(2.0f, 4.0f, t); feedHand(pinch, t); }
        check("no click while phone is moving (" + events + ")", !hasPrefix("CLICK"));
        int prevX12 = lastCx;
        int maxStep12 = 0;
        for (int i = 0; i < 4; i++) {
            t += 40;
            engine.setDeviceMotion(2.0f, 4.0f, t);
            feedHand(pointHand(144 + 90f, 520), t); // 指尖画面里瞬间偏 90px（≈屏幕 280px），应被限速平滑追过去
            maxStep12 = Math.max(maxStep12, Math.abs(lastCx - prevX12));
            prevX12 = lastCx;
        }
        check("cursor slew-limited while phone moving (maxStep=" + maxStep12 + "px <= 52)", maxStep12 <= 52);
        for (int i = 0; i < 12; i++) { t += 40; engine.setDeviceMotion(0f, 0f, t); feedHand(pointHand(144, 520), t); }
        events.clear();
        t += 40; engine.setDeviceMotion(0f, 0f, t); feedHand(pinch, t);
        t += 40; engine.setDeviceMotion(0f, 0f, t); feedHand(pinch, t);
        check("click works again after phone settles (" + events + ")", hasPrefix("CLICK"));

        // ---------- 13. 双指在底部滑动区上滑，无名指指姿抖动（旧版会误数成三指→回主页）不该进三指 ----------
        events.clear();
        engine.reset();
        float s13 = 0.45f;
        float mx13 = 240f, y13 = 486f; // 屏幕高度约 86%，底部 18% 滑动区内
        for (int i = 0; i < 12; i++) frame(twoAt(mx13, y13, s13), 1);
        check("entered scroll mode by two fingers in bottom zone", events.contains("MODE 2"));
        events.clear();
        for (int i = 1; i <= 12; i++) frame(withNoisyRing(twoAt(mx13, y13 - i * 10f, s13), s13), 1);
        check("two-finger bottom swipe with noisy ring still swipes (" + events + ")", hasPrefix("SWIPE"));
        check("noisy ring never switches to 3-finger / home (" + events + ")", !events.contains("MODE 3") && !hasPrefix("HOME") && !hasPrefix("BACK"));

        // ---------- 14. 双指滑动刚结束的余波里，即使看到三指也不马上切（保护期），之后稳定三指仍可正常进入 ----------
        events.clear();
        engine.reset();
        float mx14 = 240f, y14 = 486f;
        for (int i = 0; i < 12; i++) frame(twoAt(mx14, y14, 0.45f), 1);
        for (int i = 1; i <= 9; i++) frame(twoAt(mx14, y14 - i * 10f, 0.45f), 1); // 触发一次滑动
        check("scroll swipe fired before guard test (" + events + ")", hasPrefix("SWIPE"));
        int sw14 = countPrefix("SWIPE");
        events.clear();
        // 紧接着立刻变成三指（模拟滑动余波里误数到三指）：保护期内不应切到 MODE 3
        frameN(threeAt(240f, 486f, 0.45f), 3);
        check("no 3-finger switch right after scroll (" + events + ")", !events.contains("MODE 3") && !hasPrefix("HOME") && countPrefix("SWIPE") == 0);
        // 稳定保持三指足够久（保护期 380ms + 6 帧确认）后，仍可进入三指模式
        frameN(threeAt(240f, 486f, 0.45f), 14);
        check("3-finger mode still reachable after guard (" + events + ")", events.contains("MODE 3"));

        // ---------- 15. 桌面图标磁吸：靠近图标被吸向中心、点击落在图标中心、滞回锁定、离开桌面目标清空后失效 ----------
        events.clear();
        engine.reset();
        engine.setDeviceMotion(0f, 0f, t);
        // 图标 A 中心 (700,814)，未吸附的指尖映射位置在 (671,814)，相差 29px，在磁吸半径内（1080×0.125=135px）
        engine.setSnapTargets(new float[]{700f, 814f, 300f, 500f});
        frameN(pointHand(240, 520), 15);
        check("snap: snapped flag set (" + lastCx + "," + lastCy + ")", engine.isSnapped());
        check("snap: cursor pulled to icon center (" + lastCx + "," + lastCy + ")",
                Math.abs(lastCx - 700) <= 3 && Math.abs(lastCy - 814) <= 3);
        // 捏合点击应落在外层锁定环处（接近图标中心）
        events.clear();
        float[][] pinch15 = pointHand(240, 520);
        pinch15[4][0] = pinch15[8][0] - 6; pinch15[4][1] = pinch15[8][1] + 8;
        pinch15[3][0] = pinch15[8][0] + 20; pinch15[3][1] = pinch15[8][1] + 55;
        t += 40; feedHand(pinch15, t);
        t += 40; feedHand(pinch15, t);
        String c15 = firstPrefix("CLICK");
        int ccx15 = -1, ccy15 = -1;
        if (c15 != null) {
            String[] xy15 = c15.split(" ")[1].split(",");
            ccx15 = Integer.parseInt(xy15[0]);
            ccy15 = Integer.parseInt(xy15[1]);
        }
        check("snap: pinch click lands on icon center (" + c15 + ")",
                c15 != null && Math.abs(ccx15 - 700) <= 3 && Math.abs(ccy15 - 814) <= 3);

        // 指尖移出手腕 +60px（画面）→ 未吸附位置约 (484,814)，离图标 A 中心约 216px > 1.3×135=175px → 脱吸
        frameN(pointHand(300, 520), 16);
        check("snap: releases beyond exit radius, follows finger (" + lastCx + "," + lastCy + ")",
                !engine.isSnapped() && lastCx < 520);
        // 指尖移回原位 → 重新进入磁吸范围并重新吸住
        frameN(pointHand(240, 520), 16);
        check("snap: re-locks when finger returns (" + lastCx + "," + lastCy + ")", engine.isSnapped() && Math.abs(lastCx - 698) <= 4);
        // 指尖正对图标中心（未吸附位置 ≈ 图标中心）→ 光标精确停在图标中心
        frameN(pointHand(230.7f, 520), 18);
        check("snap: dead center (" + lastCx + "," + lastCy + ")", engine.isSnapped() && Math.abs(lastCx - 700) <= 2 && Math.abs(lastCy - 814) <= 2);
        // 切到双指模式：不做磁吸
        frameN(twoHand(240, 520), 10);
        check("snap: disabled outside cursor mode (" + events + ")", !engine.isSnapped() && events.contains("MODE 2"));
        // 回到单指 + 清空目标（进入其它 App）：不做磁吸
        engine.setSnapTargets(null);
        events.clear();
        frameN(pointHand(240, 520), 14);
        check("snap: no snapping when targets cleared (" + lastCx + "," + lastCy + ")",
                !engine.isSnapped() && Math.abs(lastCx - 671) <= 3);

        // ---------- 16. v2.9.6：磁吸更牢（核心区钉在中心 / 三次方过渡）、拿在手里轻度移动时磁吸与点击照常 ----------
        events.clear();
        engine.reset();
        engine.setDeviceMotion(0f, 0f, t);
        engine.setSnapTargets(new float[]{700f, 814f, 300f, 500f});
        // 指尖偏离中心约 33px，仍在核心区（0.32×R=0.32×162≈52px）内 → 光标直接钉在图标正中心
        frameN(pointHand(222, 520), 16);
        check("snap v2.9.6: core zone pins to icon center (" + lastCx + "," + lastCy + ")",
                engine.isSnapped() && Math.abs(lastCx - 700) <= 2 && Math.abs(lastCy - 814) <= 2);
        // 指尖在作用半径内任意位置（未吸附位置约 813，离中心约 0.7R）→ 最终精确吸附到图标中心 700
        frameN(pointHand(194, 520), 16);
        check("snap v2.9.6: transition zone settles exactly on icon center (" + lastCx + "," + lastCy + ")",
                engine.isSnapped() && Math.abs(lastCx - 700) <= 1 && Math.abs(lastCy - 814) <= 1);
        // 吸住后指尖在脱锁半径内游走（未吸附位置约 764，离中心约 64px）→ 光标仍钉在图标正中心不动
        frameN(pointHand(210, 520), 16);
        check("snap v2.9.6: stays pinned at icon center while finger wanders inside release radius (" + lastCx + "," + lastCy + ")",
                engine.isSnapped() && lastCx == 700 && lastCy == 814);
        // 轻度移动（陀螺仪 0.6 rad/s、加速度 1.0 m/s²：moving 但不算明显晃动）→ 磁吸照常生效
        events.clear();
        for (int i = 0; i < 16; i++) {
            t += 40;
            engine.setDeviceMotion(0.6f, 1.0f, t);
            feedHand(pointHand(240, 520), t);
        }
        check("snap v2.9.6: mild motion still snaps (" + lastCx + "," + lastCy + ") moving=" + engine.isDeviceMoving() + " shaking=" + engine.isDeviceShaking(),
                engine.isDeviceMoving() && !engine.isDeviceShaking() && engine.isSnapped()
                        && Math.abs(lastCx - 700) <= 3 && Math.abs(lastCy - 814) <= 3);
        // 轻度移动时捏合点击仍然可用
        events.clear();
        for (int i = 0; i < 4; i++) {
            t += 40;
            engine.setDeviceMotion(0.6f, 1.0f, t);
            feedHand(pinch15, t);
        }
        String c16 = firstPrefix("CLICK");
        check("snap v2.9.6: pinch click works during mild motion (" + c16 + ")", c16 != null);
        // 明显晃动（2.0 rad/s / 4.0 m/s²）时仍有保护：不点击
        events.clear();
        engine.reset();
        engine.setDeviceMotion(0f, 0f, t);
        engine.setSnapTargets(new float[]{700f, 814f});
        frameN(pointHand(240, 520), 14);
        for (int i = 0; i < 6; i++) { t += 40; engine.setDeviceMotion(2.0f, 4.0f, t); feedHand(pointHand(240, 520), t); }
        events.clear();
        for (int i = 0; i < 4; i++) { t += 40; engine.setDeviceMotion(2.0f, 4.0f, t); feedHand(pinch15, t); }
        check("snap v2.9.6: strong shaking still blocks click (" + events + ") shaking=" + engine.isDeviceShaking(),
                engine.isDeviceShaking() && !hasPrefix("CLICK"));

        System.out.println(events);
        if (fail == 0) System.out.println("ALL TESTS PASSED");
        else { System.out.println("FAILURES: " + fail); System.exit(1); }
    }

    static int fail = 0;
    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) fail++;
    }
    static boolean hasPrefix(String p) { return countPrefix(p) > 0; }
    static int countPrefix(String p) { int c = 0; for (String e : events) if (e.startsWith(p)) c++; return c; }
    static String firstPrefix(String p) { for (String e : events) if (e.startsWith(p)) return e; return null; }

    static void frame(float[][] h, float dt) {
        float[] nx = new float[21], ny = new float[21];
        for (int i = 0; i < 21; i++) { nx[i] = h[i][0] / 480f; ny[i] = h[i][1] / 640f; }
        t += (long) (dt * 40);
        engine.onHand(nx, ny, t);
    }
    static void frameN(float[][] h, int n) { for (int i = 0; i < n; i++) frame(h, 1); }

    /** 以手腕为中心的“单指点按”手型（食指伸直，其余弯曲）。 */
    static float[][] pointHand(float wx, float wy) {
        float[][] p = new float[21][2];
        set(p, 0, 0, 0);
        // thumb folded
        set(p, 1, -28, -45); set(p, 2, -48, -80); set(p, 3, -55, -115); set(p, 4, -48, -145);
        // index extended
        set(p, 5, -38, -140); set(p, 6, -42, -200); set(p, 7, -42, -238); set(p, 8, -42, -270);
        // middle folded
        set(p, 9, 0, -150); set(p, 10, 0, -134); set(p, 11, 0, -112); set(p, 12, 0, -128);
        // ring folded
        set(p, 13, 35, -142); set(p, 14, 36, -126); set(p, 15, 37, -104); set(p, 16, 38, -120);
        // pinky folded
        set(p, 17, 65, -125); set(p, 18, 66, -110); set(p, 19, 67, -90); set(p, 20, 68, -104);
        return shift(p, wx, wy);
    }

    /** 食指+中指伸出。 */
    static float[][] twoHand(float wx, float wy) {
        float[][] p = pointHand(0, 0);
        set(p, 9, 0, -150); set(p, 10, 1, -210); set(p, 11, 2, -250); set(p, 12, 2, -276);
        return shift(p, wx, wy);
    }

    /** 食指+中指+无名指伸出。 */
    static float[][] threeHand(float wx, float wy) {
        float[][] p = twoHand(0, 0);
        set(p, 13, 35, -142); set(p, 14, 35, -205); set(p, 15, 36, -245); set(p, 16, 36, -270);
        return shift(p, wx, wy);
    }

    /** 握拳：四指全部弯曲。 */
    static float[][] fistHand(float wx, float wy) {
        float[][] p = pointHand(0, 0);
        set(p, 5, -38, -140); set(p, 6, -40, -124); set(p, 7, -39, -102); set(p, 8, -38, -118);
        return shift(p, wx, wy);
    }

    /** 模拟手朝摄像头前推：以食指尖为中心整体放大。 */
    static float[][] pushHand(float wx, float wy, float s) {
        float[][] p = pointHand(wx, wy);
        float tx = p[8][0], ty = p[8][1];
        float[][] q = new float[21][2];
        for (int i = 0; i < 21; i++) {
            q[i][0] = tx + (p[i][0] - tx) * s;
            q[i][1] = ty + (p[i][1] - ty) * s;
        }
        return q;
    }

    /** 三指手型（可缩放，s 相对手腕）：三指指尖均值落在画面 (mx, my)。 */
    static float[][] threeAt(float mx, float my, float s) {
        float[][] base = threeHand(0, 0);
        float[][] q = new float[21][2];
        for (int i = 0; i < 21; i++) {
            q[i][0] = base[i][0] * s + mx + 1.3333f * s;
            q[i][1] = base[i][1] * s + my + 272f * s;
        }
        return q;
    }

    static float[][] shift(float[][] p, float dx, float dy) {
        float[][] q = new float[21][2];
        for (int i = 0; i < 21; i++) { q[i][0] = p[i][0] + dx; q[i][1] = p[i][1] + dy; }
        return q;
    }

    /** 以手腕为原点缩放的手指手势（模拟手离摄像头远近不同导致的成像大小不同）。 */
    static float[][] scaledPoint(float wx, float wy, float s) {
        float[][] p = pointHand(0, 0);
        for (int i = 0; i < 21; i++) { p[i][0] *= s; p[i][1] *= s; }
        return shift(p, wx, wy);
    }

    static float[][] scaleAll(float[][] p, float s) {
        float[][] q = new float[21][2];
        float cx = 240, cy = 420;
        for (int i = 0; i < 21; i++) { q[i][0] = cx + (p[i][0] - cx) * s; q[i][1] = cy + (p[i][1] - cy) * s; }
        return q;
    }

    static void set(float[][] p, int i, float x, float y) { p[i][0] = x; p[i][1] = y; }
    static void ev(String s) { events.add(s); }

    static void feedHand(float[][] h, long now) {
        float[] nx = new float[21], ny = new float[21];
        for (int i = 0; i < 21; i++) { nx[i] = h[i][0] / 480f; ny[i] = h[i][1] / 640f; }
        engine.onHand(nx, ny, now);
    }

    /** 双指手型（可缩放）：食中指指尖中点在画面 (mx, my)。 */
    static float[][] twoAt(float mx, float my, float s) {
        float[][] base = twoHand(0, 0);
        float[][] q = new float[21][2];
        for (int i = 0; i < 21; i++) {
            q[i][0] = base[i][0] * s + mx + 20f * s;
            q[i][1] = base[i][1] * s + my + 273f * s;
        }
        return q;
    }

    /**
     * 在双指手型上把无名指指尖“噪声拉长”：PIP 仍处于折叠位置（比 MCP 低），只把指尖 16 拉到 MCP 上方。
     * 旧规则只看距离比（指尖到手腕 / PIP / MCP），这种噪声会被误判成第三根手指伸直；
     * 新规则还检查 PIP 关节方向（MCP→PIP 与 PIP→指尖应同向），这里方向相反 → 不算伸直。
     */
    static float[][] withNoisyRing(float[][] h, float s) {
        float[][] q = new float[21][2];
        for (int i = 0; i < 21; i++) { q[i][0] = h[i][0]; q[i][1] = h[i][1]; }
        q[16][0] = q[13][0] + 2f * s;
        q[16][1] = q[13][1] - 48f * s;
        return q;
    }
}