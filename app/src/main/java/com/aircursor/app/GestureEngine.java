package com.aircursor.app;

/**
 * 隔空手势识别引擎（纯 Java，无 Android 依赖，可在 JVM 单元测试中验证）。
 *
 * 输入：MediaPipe Hands 的 21 个手部关键点（归一化坐标，基于已转正的前置摄像头画面，可同时输入多只手）。
 * 输出：光标坐标、点击、滑动、返回等回调。
 *
 * 手势约定：
 *   1 根手指（食指）伸出        -> 光标跟随食指尖移动
 *   拇指食指捏合（指尖接触）  -> 点击（进入光标所在应用）
 *   2 根手指（食指+中指）        -> 上下左右滑动屏幕（四条边滑动区起手）
 *   3 根手指（食+中+无名指）下滑 -> 返回（底部区域内上滑 -> 回主页）
 *   握拳 / 手离开画面            -> 隐藏光标
 *
 * 识别增强：
 *   - 支持同时检测两只手：优先选择“伸出 1~3 根手指”的手作为操控手，
 *     解决一手拿手机、另一手隔空操作时误选拿手机的手导致追踪不上的问题；
 *   - 光标采用 One Euro 自适应低通滤波：手停住时很稳、手快速移动时低延迟跟手；
 *   - 过小的手（太远）、断帧、熄屏都会重置状态。
 *
 * 防误触设计：
 *   1. 帧稳定确认：新手势需要连续多帧成立才切换模式（单指 3 帧，双指/三指 4 帧）；
 *   2. 模式缓冲期：刚切换模式后的 240~300ms 内不触发点击/滑动/返回；
 *   3. 点击要求光标已停稳（≥150ms 内位移小于屏幕宽度的 3%），650ms 冷却，
 *      捏合需连续 2 帧成立，且食指没有蜷进掌心（排除握拳）；
 *   4. 滑动要求主方向明显占优（≥副轴的 1.25 倍），260ms 冷却；
 *   5. 返回要求三指在 1 秒内完成 18% 屏高的下滑，慢慢下移不触发；
 *      回主页要求三指在底部区域内起手并在 1 秒内上滑 18% 屏高，起手点不在底部区域或向下滑都不会触发；
 *   6. 点击坐标限制在安全区域内，不碰状态栏与系统导航条。
 */
public class GestureEngine {

    public interface Listener {
        void onCursorMove(float x, float y);

        void onCursorHide();

        void onModeChanged(int mode);

        void onClick(float x, float y);

        void onSwipe(float x1, float y1, float x2, float y2, int durationMs);

        void onBack();

        void onHome();
    }

    public static final int MODE_NONE = 0;
    public static final int MODE_CURSOR = 1;
    public static final int MODE_SCROLL = 2;
    public static final int MODE_BACK = 3;

    // ---- 防误触参数 ----
    private static final int STABLE_FRAMES_CURSOR = 3;
    private static final int STABLE_FRAMES_OTHER = 4;
    /** 三指（返回 / 回主页）门槛更高：真实三指要求无名指也稳定伸直，避免双指滑动时无名指抖一下被误判成三指 */
    private static final int STABLE_FRAMES_BACK = 6;
    /** 从双指滑动模式切到三指模式需要连续更多帧确认 */
    private static final int STABLE_FRAMES_BACK_FROM_SCROLL = 6;
    /** 双指刚派发过滑动后的保护时间：这段时间内即使数到三指也不切换到返回 / 回主页 */
    private static final long SCROLL_TO_BACK_GUARD_MS = 380L;
    private static final long SETTLE_CURSOR_MS = 300L;
    private static final long SETTLE_SCROLL_MS = 300L;
    private static final long SETTLE_BACK_MS = 240L;
    private static final long CLICK_COOLDOWN_MS = 650L;
    private static final long HAND_LOST_MS = 220L;
    // 捏合点击（唯一点击方式）：拇指尖与食指尖接触
    /** 捏合触发阈值：拇指尖-食指尖距离 / 掌心尺度 小于它算“捏在一起” */
    private static final float PINCH_ON = 0.40f;
    /**
     * 点击后“松开”的快速解锁阈值：指尖距离一旦张开到 0.48 倍掌心尺度以上立刻重新武装。
     * （旧版是 0.72，真实手型自然放松时拇指常常还靠近食指、达不到 0.72，
     *   导致点完一次后要很久才能再点；现在只要离开捏合区 0.40 连续 3 帧即可解锁。）
     */
    private static final float PINCH_OFF = 0.48f;
    /** 点击后，指尖距离维持在捏合区外（≥PINCH_ON）连续多少帧就认为已经松开 */
    private static final int PINCH_REARM_FRAMES = 3;
    /** 手指即将接触时冻结光标（进入 / 退出用不同阈值，避免指姿微动导致光标反复冻结卡住） */
    private static final float PINCH_FREEZE_ON = 0.30f;
    private static final float PINCH_FREEZE_OFF = 0.46f;
    /** 捏合时食指至少要伸出去这么长（指尖到手腕距离 / 掌心尺度），排除握拳时拇指贴着食指的假捏合 */
    private static final float PINCH_INDEX_MIN = 0.90f;
    /** 指尖到食指根部（MCP）的距离下限：握拳时该值极小 */
    private static final float PINCH_INDEX_SEGMENT_MIN = 0.45f;
    /** 拇指与食指贴近到该比例，就认为仍是“单指操控”，不因食指弯曲切走光标 */
    private static final float PINCH_POSE_RATIO = 0.55f;
    private static final int PINCH_FRAMES_NEEDED = 2;
    /** 指姿瞬时掉点（食指弯曲 / 追踪抖动）时，光标模式保持这么久再收起，避免光标忽隐忽现 */
    private static final int ZERO_COUNT_GRACE_FRAMES = 5;
    /** 手机在晃动（陀螺仪 / 加速度计检测到运动）时：掉帧容忍更长，避免光标时隐时现显得卡 */
    private static final int ZERO_COUNT_GRACE_MOVING_FRAMES = 9;
    private static final long HAND_LOST_MOVING_MS = 480L;
    private static final long CURSOR_STABLE_WINDOW_MS = 120L;
    private static final float CURSOR_STABLE_RADIUS_RATIO = 0.03f;
    private static final float SCROLL_AXIS_DOMINANCE = 1.25f;

    // ---- 滑动区（手机屏幕四条边）与滑动间隔 ----
    /** 左 / 右边缘滑动区宽度占屏宽的比例 */
    public static final float ZONE_SIDE_RATIO = 0.22f;
    /** 顶部边缘滑动区高度占屏高的比例 */
    public static final float ZONE_TOP_RATIO = 0.18f;
    /** 底部边缘滑动区高度占屏高的比例 */
    public static final float ZONE_BOTTOM_RATIO = 0.18f;
    /** 两次滑动之间的最小间隔（毫秒） */
    private static final long SCROLL_COOLDOWN_MS = 420L;
    /** 一次滑动后，需要手停稳这么久才允许下一次滑动（毫秒） */
    private static final long SWIPE_QUIET_MS = 260L;
    /** 同方向续滑的最小间隔：手持续朝同一方向划动时，按这个节奏连续发手势（滚动更连贯） */
    private static final long SCROLL_REPEAT_MS = 190L;
    /** 帧间位移低于该比例视为“没在动”（屏宽 / 屏高的比例） */
    private static final float MOTION_NOISE_RATIO = 0.010f;
    /** 手静止多久视为“停稳”，起点跟随光标重新锚定（毫秒） */
    private static final long MOTION_IDLE_MS = 90L;
    /** 单帧位移超过该比例视为跟踪跳变（换手 / 丢帧），不计入滑动位移 */
    private static final float JUMP_RESET_X_RATIO = 0.22f;
    private static final float JUMP_RESET_Y_RATIO = 0.16f;
    /** 触发滑动所需的位移（占屏宽 / 屏高比例） */
    private static final float SWIPE_THRESHOLD_X_RATIO = 0.13f;
    private static final float SWIPE_THRESHOLD_Y_RATIO = 0.095f;

    private static final float BACK_DISTANCE_RATIO = 0.18f;
    private static final long BACK_WINDOW_MS = 1000L;
    private static final float MIN_HAND_SCALE_PX = 30f;
    private static final float DISCONTINUITY_MS = 350L;

    // ---- One Euro 滤波参数（屏幕像素 / 秒）----
    private static final double FILTER_MIN_CUTOFF_HZ = 1.9;
    private static final double FILTER_BETA = 0.020;
    private static final double FILTER_D_CUTOFF_HZ = 1.2;
    /** 领先补偿：把滤波造成的滞后补回来一部分，移动更跟手（秒） */
    private static final double FILTER_LEAD_SEC = 0.020;
    private static final double FILTER_LEAD_MOVING_SEC = 0.010;
    /** 手机在晃动时把速度自适应增益压低，避免相机抖动被放大成光标乱飞 */
    private static final double FILTER_BETA_SCALE_MOVING = 0.30;
    /** 光标单帧最大位移（占屏宽比例，按 30fps 一帧计）：防止跳点 / 换手 / 相机猛抖把光标甩飞 */
    private static final float CURSOR_MAX_STEP_RATIO = 0.085f;
    private static final float CURSOR_MAX_STEP_RATIO_MOVING = 0.045f;

    // ---- 手机运动检测（来自陀螺仪 / 线性加速度传感器）----
    /** 角速度超过该值（弧度/秒，≈17°/秒）视为手机在转 */
    private static final float DEVICE_GYRO_ON = 0.30f;
    /** 线性加速度超过该值（米/秒²）视为手机在移动 */
    private static final float DEVICE_ACCEL_ON = 1.8f;
    /** 角速度超过该值（弧度/秒，≈69°/秒）或加速度超过下值，视为手机“明显晃动”：才暂停点击 / 冻结 / 滑动判定 */
    private static final float DEVICE_SHAKE_GYRO = 1.20f;
    private static final float DEVICE_SHAKE_ACCEL = 3.0f;
    /** 都低于阈值并保持这么久才认为手机恢复静止 */
    private static final long DEVICE_STILL_MS = 160L;

    // ---- 手指伸展判定 ----
    /** 食指 / 中指：指尖到手腕距离 > PIP 到手腕距离 × 该值，且 > MCP 到手腕距离 × 下值，才算伸直 */
    private static final float EXT_TIP_VS_PIP = 1.12f;
    private static final float EXT_TIP_VS_MCP = 1.24f;
    private static final float EXT_PIP_COS_MIN = 0.30f;
    /**
     * 无名指 / 小指（决定是否算“三指”的外侧手指）判得更严：阈值更高，且指节必须明显伸直。
     * 双指滑动时无名指常常只是微微翘起，旧版按 1.10/1.25 会被误数成第三根手指 → 滑屏中突然进三指/回主页。
     */
    private static final float EXT_OUTER_TIP_VS_PIP = 1.16f;
    private static final float EXT_OUTER_TIP_VS_MCP = 1.30f;
    private static final float EXT_OUTER_PIP_COS_MIN = 0.45f;

    /** 摄像头光轴焦距（像素，按处理画面宽度计）：用于把陀螺仪测到的手机旋转换算成画面平移 */
    public static final float DEFAULT_FOCAL_RATIO = 0.80f;
    /** 单帧旋转增量低于该值（弧度，约 0.1 rad/s 底噪）不积分，避免陀螺仪零偏让参考视角慢慢漂移 */
    private static final float ROT_DEADBAND_RAD = 0.004f;
    /** 单帧旋转增量超过该值（弧度，约 15°/帧）视为异常跳变，丢弃 */
    private static final float ROT_MAX_FRAME_RAD = 0.26f;
    /** 累计补偿角度上限（弧度，约 43°），防止长时间朝一个方向转动后小角度近似误差放大 */
    private static final float ROT_ACCUM_MAX = 0.75f;

    // ---- 桌面图标磁吸（由 FloatingService 在桌面时喂入图标中心坐标；其它界面目标为空，不生效）----
    /** 磁吸作用半径（占屏宽比例）：指尖进入图标周围这个范围就开始被平滑吸向图标中心 */
    public static final float SNAP_RADIUS_RATIO = 0.15f;
    /** 已吸住后，指尖离开图标中心超过 作用半径 × 该倍数 才放开（滞回：避免在图标边缘反复脱吸 / 重吸） */
    private static final float SNAP_RELEASE_FACTOR = 1.25f;
    /** 吸住后光标向图标正中心收拢的缓动系数（每帧）：约 4~5 帧（0.15 秒左右）稳稳停在正中，不瞬移也不拖沓 */
    private static final float SNAP_EASE = 0.55f;

    private final Listener listener;

    private float screenW = 1080f;
    private float screenH = 2400f;
    private float imgW = 480f;
    private float imgH = 640f;
    private float safeTop = 0f;
    private float safeBottom = 0f;

    private final float[] px = new float[21];
    private final float[] py = new float[21];

    private boolean handPresent = false;
    private long lastHandTime = -100000L;
    private long lastFrameTime = -100000L;

    private int lastRawCount = -1;
    private int rawCountFrames = 0;
    private int stableCount = 0;
    private int rawCount = 0;
    private int mode = MODE_NONE;
    private long modeEnterTime = -100000L;

    private boolean cursorShown = false;
    /** 本帧是否因捏合手势而冻结光标 */
    private boolean cursorFrozen = false;
    // 腕部稳定性（判断“手停稳”用腕部比指尖可靠得多）
    private float wristX = 0f;
    private float wristY = 0f;
    private float wristAnchorX = 0f;
    private float wristAnchorY = 0f;
    private long wristStableSince = 0L;
    private boolean wristInit = false;
    // 指姿瞬时掉点的容忍计数
    private int zeroCountStreak = 0;
    private boolean cursorInit = false;
    private float cursorX = 0f;
    private float cursorY = 0f;
    private final OneEuroFilter filterX = new OneEuroFilter(
            FILTER_MIN_CUTOFF_HZ, FILTER_BETA, FILTER_D_CUTOFF_HZ);
    private final OneEuroFilter filterY = new OneEuroFilter(
            FILTER_MIN_CUTOFF_HZ, FILTER_BETA, FILTER_D_CUTOFF_HZ);
    private float stableAnchorX = 0f;
    private float stableAnchorY = 0f;
    private long cursorStableSince = -100000L;

    // 单指点击（拇指与食指捏合）
    private boolean baselineInit = false;
    private float baselineScale = 0f;
    private boolean pushLatched = false;
    private int pushFrames = 0;
    private boolean pinchLatched = false;
    private int pinchFrames = 0;
    /** 点击后连续“不在捏合区”的帧数：够 PINCH_REARM_FRAMES 帧就把 pinchLatched 解锁 */
    private int pinchRearmFrames = 0;
    private long lastClickTime = -100000L;

    // ---- 识别状态（供界面提示用） ----
    public static final int STATUS_OK = 0;
    /** 画面里根本没有手 */
    public static final int STATUS_NO_HAND = 1;
    /** 看到了手，但太小（离得太远） */
    public static final int STATUS_TOO_FAR = 2;
    /** 手太靠边／太近，关键点被画面边缘裁掉 */
    public static final int STATUS_TOO_CLOSE = 3;
    /** 手在画面里但手指姿势看不清（例如四指以上或握拳以外的不明确姿势） */
    public static final int STATUS_POSE_UNCLEAR = 4;
    private int status = STATUS_NO_HAND;

    public int getStatus() {
        return status;
    }

    // 双指滑动
    private float anchorX = 0f;
    private float anchorY = 0f;
    private long lastSwipeTime = -100000L;
    /** 是否允许发起新的滑动（一次滑动后需手停稳 + 间隔到才重新武装） */
    private boolean swipeArmed = true;
    /** 上一次滑动方向（0 无，+1 向下/向右，-1 向上/向左），用于同方向续滑 */
    private int lastSwipeDir = 0;
    private long lastMoveTime = -100000L;
    private float prevFrameX = 0f;
    private float prevFrameY = 0f;
    private boolean prevFrameValid = false;

    // 三指返回 / 底部回主页
    private float backStartY = 0f;
    private long backStartTime = -100000L;
    private boolean backLatched = false;
    /** 本次三指手势是否从屏幕底部区域起手（是 -> 上滑回主页；否 -> 下滑返回） */
    private boolean backHomeZone = false;

    // 多手选择：记住上一帧被选中的食指尖位置，优先保持同一只手
    private boolean lastChosenValid = false;
    private float lastChosenTipX = 0f;
    private float lastChosenTipY = 0f;
    /** 上一帧选中的手腕位置（归一化）：手腕比指尖稳，用来判断“还是不是同一只手”，防止换手导致光标乱飞 */
    private float lastWristX = 0f;
    private float lastWristY = 0f;
    private long lastChosenTime = -100000L;

    // ---- 手机运动状态（由 FloatingService 的传感器监听每帧喂进来；单测 / 仿真可直接调用） ----
    private float gyroLP = 0f;
    private boolean deviceMoving = false;
    /** 明显晃动（比 deviceMoving 更严重）：只有这时才暂停点击 / 冻结 / 滑动，轻度移动时一切照常，保证拿在手里也能稳定操作 */
    private boolean deviceShaking = false;
    private long shakeStillSince = -100000L;
    private long deviceStillSince = -100000L;

    // ---- 摄像头旋转补偿（陀螺仪积分得到的弧度，设备坐标系：X 右 / Y 上 / Z 出屏） ----
    private float focalPx = 0f;
    /**
     * 自上次“参考帧”以来手机累计转过的角度（弧度）。每帧把手部关键点按这个总角度扳回参考视角，
     * 手机转动时指尖在画面里的整体漂移被抵消，光标不会跟着手机乱飞。
     */
    private float accRotX = 0f, accRotY = 0f, accRotZ = 0f;

    // ---- 桌面图标磁吸状态 ----
    /** 图标中心坐标数组 [x0,y0,x1,y1,...]（整屏像素坐标）；为 null 时不做磁吸 */
    private volatile float[] snapTargets = null;
    /** 当前吸住的图标中心（滞回锁定，避免在两个图标之间来回跳） */
    private boolean snapLockActive = false;
    private float snapLockX = 0f;
    private float snapLockY = 0f;
    /** 吸附显示位置（平滑收拢到图标中心），与未吸附的指尖位置 cursorX/cursorY 分开保存 */
    private boolean snapDispValid = false;
    private float snapDispX = 0f;
    private float snapDispY = 0f;
    /** 本帧光标是否处于“已吸附到图标中心”状态（供悬浮光标画反馈用） */
    private boolean snapped = false;
    /** 对外输出的光标坐标（经磁吸后的位置；点击也用这个坐标，保证点中图标中心） */
    private float dispX = 0f;
    private float dispY = 0f;

    public GestureEngine(Listener listener) {
        this.listener = listener;
    }

    /** 屏幕尺寸（像素）。 */
    public void setScreenSize(float w, float h) {
        if (w > 0 && h > 0) {
            screenW = w;
            screenH = h;
        }
    }

    /** 摄像头画面尺寸（像素，已按竖屏转正）。 */
    public void setImageSize(float w, float h) {
        if (w > 0 && h > 0) {
            imgW = w;
            imgH = h;
        }
    }

    /** 安全区域：点击不会落入顶部状态栏与底部导航条（像素）。 */
    public void setSafeArea(float topPx, float bottomPx) {
        safeTop = Math.max(0f, topPx);
        safeBottom = Math.max(0f, bottomPx);
    }

    public int getMode() {
        return mode;
    }

    /** 手机当前是否处于运动状态（IMU 检测）。 */
    boolean isDeviceMoving() {
        return deviceMoving;
    }

    /** 手机是否处于明显晃动状态（会暂停点击 / 冻结 / 滑动判定）。 */
    public boolean isDeviceShaking() {
        return deviceShaking;
    }

    /** 摄像头等效焦距（像素，按分析画面宽度计），用于陀螺仪旋转补偿。 */
    public void setCameraFocal(float f) {
        if (f > 1f && !Float.isNaN(f)) {
            focalPx = f;
        }
    }

    /**
     * 喂入上一帧到这一帧之间手机的旋转增量（弧度，设备坐标轴：x 右、y 上、z 朝用户）。
     * 引擎会把这一帧的手部关键点按相机旋转反推回上一帧视角，手机转动时手指在画面里“漂”的位移被扣掉，
     * 光标不会跟着手机一起乱飞。没有手 / 仿真时传 0 即可。
     */
    public void setFrameRotation(float rx, float ry, float rz) {
        float mag = (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
        if (mag < ROT_DEADBAND_RAD || mag > ROT_MAX_FRAME_RAD) {
            return;
        }
        accRotX = clamp(accRotX + rx, -ROT_ACCUM_MAX, ROT_ACCUM_MAX);
        accRotY = clamp(accRotY + ry, -ROT_ACCUM_MAX, ROT_ACCUM_MAX);
        accRotZ = clamp(accRotZ + rz, -ROT_ACCUM_MAX, ROT_ACCUM_MAX);
    }

    /**
     * 喂入手机运动状态：陀螺仪角速度大小（弧度/秒）与线性加速度大小（米/秒²）。
     * 带滞回：超过阈值立刻置为“运动中”，低于阈值保持 DEVICE_STILL_MS 才恢复“静止”。
     */
    public void setDeviceMotion(float gyroRadPerSec, float linAccel, long now) {
        float g = Float.isNaN(gyroRadPerSec) ? 0f : Math.abs(gyroRadPerSec);
        float a = Float.isNaN(linAccel) ? 0f : Math.abs(linAccel);
        gyroLP += (g - gyroLP) * 0.35f;
        if (gyroLP > DEVICE_GYRO_ON || a > DEVICE_ACCEL_ON) {
            deviceMoving = true;
            deviceStillSince = now;
        } else if (deviceMoving && now - deviceStillSince > DEVICE_STILL_MS) {
            deviceMoving = false;
        }
        if (gyroLP > DEVICE_SHAKE_GYRO || a > DEVICE_SHAKE_ACCEL) {
            deviceShaking = true;
            shakeStillSince = now;
        } else if (deviceShaking && now - shakeStillSince > DEVICE_STILL_MS) {
            deviceShaking = false;
        }
    }

    /** 三指模式下：本次手势是否判定为“底部区域回主页”。 */
    boolean isBackHomeZone() {
        return backHomeZone;
    }

    /**
     * 设置当前可用于磁吸的图标中心（整屏像素坐标，[x0,y0,x1,y1,...]）。
     * 仅在桌面（Launcher）时由 FloatingService 通过无障碍节点拿到图标位置后传入；其它界面传 null 即可关闭磁吸。
     */
    public void setSnapTargets(float[] xy) {
        snapTargets = (xy != null && xy.length >= 2) ? xy : null;
    }

    /** 光标当前是否已吸附到某个图标中心（悬浮层据此画“已吸附”反馈）。 */
    public boolean isSnapped() {
        return snapped;
    }

    /** 仅调试自检用：内部状态摘要。 */
    String debugState() {
        return "mode=" + mode + " raw=" + rawCount + " rawFrames=" + rawCountFrames
                + " stable=" + stableCount + " status=" + status + " present=" + handPresent
                + " img=" + (int) imgW + "x" + (int) imgH + " screen=" + (int) screenW + "x" + (int) screenH;
    }

    public void reset() {
        handPresent = false;
        // 复位时状态也要回到“没有检测到手”，否则熄屏/关闭服务后会残留上一次的提示（如“离得太近”）
        status = STATUS_NO_HAND;
        lastRawCount = -1;
        rawCountFrames = 0;
        stableCount = 0;
        rawCount = 0;
        baselineInit = false;
        pushLatched = false;
        pinchLatched = false;
        pinchFrames = 0;
        pinchRearmFrames = 0;
        pushFrames = 0;
        backLatched = false;
        backHomeZone = false;
        lastChosenValid = false;
        lastChosenTime = -100000L;
        swipeArmed = true;
        prevFrameValid = false;
        lastMoveTime = -100000L;
        gyroLP = 0f;
        deviceMoving = false;
        deviceShaking = false;
        deviceStillSince = -100000L;
        accRotX = accRotY = accRotZ = 0f;
        snapTargets = null;
        snapLockActive = false;
        snapDispValid = false;
        snapped = false;
        if (mode != MODE_NONE) {
            mode = MODE_NONE;
            listener.onModeChanged(MODE_NONE);
        }
        if (cursorShown) {
            cursorShown = false;
            listener.onCursorHide();
        }
    }

    /** 单只手的入口（便于测试与兼容）。 */
    public void onHand(float[] nx, float[] ny, long now) {
        if (nx == null || ny == null || nx.length < 21 || ny.length < 21) {
            onNoHand(now);
            return;
        }
        loadHand(nx, ny);
        lastChosenValid = true;
        lastChosenTipX = clamp01(nx[8]);
        lastChosenTipY = clamp01(ny[8]);
        lastWristX = clamp01(nx[0]);
        lastWristY = clamp01(ny[0]);
        lastChosenTime = now;
        processHand(now);
    }

    /**
     * 多只手入口：选出最合适的“操控手”后处理。
     * 优先选择伸出 1~3 根手指的手（正在做手势的手），并保持上一帧选中的手，避免光标在两手之间跳。
     */
    public void onHands(float[][] nxs, float[][] nys, int count, long now) {
        if (nxs == null || nys == null || count <= 0) {
            onNoHand(now);
            return;
        }
        int n = Math.min(count, Math.min(nxs.length, nys.length));
        int best = -1;
        float bestScore = -1e9f;
        boolean recentAnchor = lastChosenValid && (now - lastChosenTime < 380L);
        boolean anchorMatch = false;
        for (int i = 0; i < n; i++) {
            float[] nx = nxs[i];
            float[] ny = nys[i];
            if (nx == null || ny == null || nx.length < 21 || ny.length < 21) {
                continue;
            }
            loadHand(nx, ny);
            float scale = palmScale();
            if (scale < MIN_HAND_SCALE_PX) {
                continue; // 太小的手（离镜头太远）不可靠，忽略
            }
            int cnt = countExtendedFingers();
            boolean usable = cnt >= 1 && cnt <= 3;
            float score = usable ? 100f : 0f;
            if (lastChosenValid) {
                // 手腕位置比指尖稳定得多：做手势时手指动、手腕不动，用腕部连续性锁定同一只手
                float wx = clamp01(nx[0]) - lastWristX;
                float wy = clamp01(ny[0]) - lastWristY;
                float dWrist = (float) Math.hypot(wx, wy);
                if (dWrist < 0.30f) {
                    score += 30f * (1f - dWrist / 0.30f);
                    anchorMatch = true;
                }
                float dx = clamp01(nx[8]) - lastChosenTipX;
                float dy = clamp01(ny[8]) - lastChosenTipY;
                float d = (float) Math.hypot(dx, dy);
                if (d < 0.35f) {
                    score += 14f * (1f - d / 0.35f);
                }
            }
            score += Math.min(10f, scale / 20f);
            if (score > bestScore) {
                bestScore = score;
                best = i;
            }
        }
        if (best < 0) {
            onNoHand(now);
            return;
        }
        // 防“换手乱飞”：刚才还在的那只手这一帧暂时丢了（运动模糊等），候选的手却是画面里另一只很远的手
        // （比如握手机的手）→ 宁可这一帧当作没检测到、光标原地等它回来，也不要把光标瞬移到另一只手上。
        float bwX = clamp01(nxs[best][0]) - lastWristX;
        float bwY = clamp01(nys[best][0]) - lastWristY;
        if (recentAnchor && !anchorMatch && Math.hypot(bwX, bwY) > 0.30f) {
            onNoHand(now);
            return;
        }
        loadHand(nxs[best], nys[best]);
        lastChosenValid = true;
        lastChosenTipX = clamp01(nxs[best][8]);
        lastChosenTipY = clamp01(nys[best][8]);
        lastWristX = clamp01(nxs[best][0]);
        lastWristY = clamp01(nys[best][0]);
        lastChosenTime = now;
        processHand(now);
    }

    /** 当前帧没有检测到手。 */
    public void onNoHand(long now) {
        lastFrameTime = now;
        if (!handPresent) {
            // 长时间没有手：丢弃累积的旋转，下次检测到手时按当前画面重新定位
            accRotX = accRotY = accRotZ = 0f;
            return;
        }
        // 手短暂丢失（一两帧运动模糊）期间 accRot 照常累积（setFrameRotation 每帧都调用），
        // 下一帧检测到手时按总旋转一起补偿，光标不漂。
        if (now - lastHandTime > (deviceShaking ? HAND_LOST_MOVING_MS : HAND_LOST_MS)) {
            if (status != STATUS_TOO_FAR) {
                status = STATUS_NO_HAND;
            }
            handPresent = false;
            lastRawCount = -1;
            rawCountFrames = 0;
            stableCount = 0;
            rawCount = 0;
            lastChosenValid = false;
            accRotX = accRotY = accRotZ = 0f;
            if (mode != MODE_NONE) {
                enterMode(MODE_NONE, now);
            }
        }
    }

    // ------------------------------------------------------------------ 内部实现

    private static float clamp01(float v) {
        if (v < 0f) return 0f;
        if (v > 1f) return 1f;
        return v;
    }

    private void loadHand(float[] nx, float[] ny) {
        float rx = accRotX;
        float ry = accRotY;
        float rz = accRotZ;
        boolean comp = focalPx > 1f && (rx != 0f || ry != 0f || rz != 0f);
        float cx = imgW * 0.5f;
        float cy = imgH * 0.5f;
        for (int i = 0; i < 21; i++) {
            float x = clamp01(nx[i]) * imgW;
            float y = clamp01(ny[i]) * imgH;
            if (comp) {
                // 前置画面未镜像（x 向右），按小角度针孔相机模型把这一帧扳回上一帧视角：
                //   Δx_n =  ry + rz·y_n      （绕设备 Y 轴偏航 → 画面水平平移）
                //   Δy_n = −rx − rz·x_n      （绕设备 X 轴俯仰 → 画面竖直平移）
                // 其中 x_n、y_n 是以光轴中心为原点、除以焦距后的归一化坐标。
                float xn = (x - cx) / focalPx;
                float yn = (y - cy) / focalPx;
                float xs = x - focalPx * (ry + rz * yn);
                float ys = y + focalPx * (rx + rz * xn);
                x = clamp(xs, 0f, imgW);
                y = clamp(ys, 0f, imgH);
            }
            px[i] = x;
            py[i] = y;
        }
    }

    private void processHand(long now) {
        boolean discontinuity = (now - lastFrameTime) > DISCONTINUITY_MS;
        lastFrameTime = now;

        // 手离摄像头太远时像素太小，关键点抖动大、不可靠 -> 当作没有手
        if (palmScale() < MIN_HAND_SCALE_PX) {
            status = STATUS_TOO_FAR;
            onNoHand(now);
            return;
        }
        // 关键点被画面边缘裁掉（手太靠边或太近），识别会不稳
        status = clippedLandmarks() >= 3 ? STATUS_TOO_CLOSE : STATUS_OK;

        if (discontinuity) {
            lastRawCount = -1;
            rawCountFrames = 0;
            baselineInit = false;
            cursorInit = false;
            filterX.reset();
            filterY.reset();
            accRotX = accRotY = accRotZ = 0f;
        }
        lastHandTime = now;
        handPresent = true;

        rawCount = countExtendedFingers();
        // 捏合时食指会略微弯曲，纯几何伸展判定可能把手指数算成 0；只要拇指-食指仍贴着，就仍按“单指操控”处理
        if (rawCount <= 1 && isPinchPose()) {
            rawCount = 1;
        }
        // 正处在光标模式时，指姿偶尔掉一帧（食指弯曲、追踪抖动）不应立刻把光标收掉，
        // 否则会出现“光标突然卡住/消失又出现”的观感；短暂容忍后再收起（握拳仍会收起光标）
        if (rawCount == 0 && mode == MODE_CURSOR) {
            zeroCountStreak++;
            if (zeroCountStreak <= (deviceShaking ? ZERO_COUNT_GRACE_MOVING_FRAMES : ZERO_COUNT_GRACE_FRAMES)) {
                rawCount = 1;
            }
        } else {
            zeroCountStreak = 0;
        }
        if (status == STATUS_OK && rawCount < 1 && !isPinchPose()) {
            status = STATUS_POSE_UNCLEAR;
        }
        if (rawCount == lastRawCount) {
            rawCountFrames++;
        } else {
            lastRawCount = rawCount;
            rawCountFrames = 1;
        }

        int desired = desiredMode(rawCount);
        int needed = (desired == MODE_CURSOR) ? STABLE_FRAMES_CURSOR : STABLE_FRAMES_OTHER;
        boolean blockSwitch = false;
        if (desired == MODE_BACK && mode != MODE_BACK) {
            if (mode == MODE_SCROLL) {
                // 双指滑动中途：需要连续 6 帧都稳定数到三指才切到返回 / 回主页。
                // 而且双指刚派发过一次滑动后的 380ms 内，直接不切换、并重新开始计数——
                // 双指在底部滑动时，无名指在运动模糊下偶尔看起来像伸直了，防的就是这种误判把“滑屏”变成“回主页”。
                needed = STABLE_FRAMES_BACK_FROM_SCROLL;
                if (now - lastSwipeTime < SCROLL_TO_BACK_GUARD_MS) {
                    rawCountFrames = Math.min(rawCountFrames, 1);
                    blockSwitch = true;
                }
            } else {
                needed = STABLE_FRAMES_BACK;
            }
        }
        if (!blockSwitch && rawCountFrames >= needed) {
            stableCount = rawCount;
            if (desired != mode) {
                enterMode(desired, now);
            }
        }

        switch (mode) {
            case MODE_CURSOR:
                updateCursor(now);
                break;
            case MODE_SCROLL:
                updateScroll(now);
                break;
            case MODE_BACK:
                updateBack(now);
                break;
            default:
                if (cursorShown) {
                    cursorShown = false;
                    listener.onCursorHide();
                }
                break;
        }
    }

    private static int desiredMode(int count) {
        switch (count) {
            case 1:
                return MODE_CURSOR;
            case 2:
                return MODE_SCROLL;
            case 3:
                return MODE_BACK;
            default:
                return MODE_NONE;
        }
    }

    private void enterMode(int newMode, long now) {
        mode = newMode;
        modeEnterTime = now;
        snapped = false;
        if (newMode == MODE_BACK) {
            // 三指起手位置决定语义：在底部滑动区内起手 -> 上滑回主页；其余区域 -> 下滑返回
            float enterCy = mapY((py[8] + py[12] + py[16]) / 3f);
            backHomeZone = enterCy >= screenH * (1f - ZONE_BOTTOM_RATIO);
        } else {
            backHomeZone = false;
        }
        listener.onModeChanged(mode);
        switch (newMode) {
            case MODE_CURSOR:
                cursorInit = false;
                baselineInit = false;
                pushLatched = false;
                pushFrames = 0;
                pinchLatched = false;
                pinchFrames = 0;
                pinchRearmFrames = 0;
                cursorStableSince = now;
                wristInit = false;
                cursorFrozen = false;
                zeroCountStreak = 0;
                filterX.reset();
                filterY.reset();
                break;
            case MODE_SCROLL: {
                float cx = mapX((px[8] + px[12]) * 0.5f);
                float cy = mapY((py[8] + py[12]) * 0.5f);
                anchorX = cx;
                anchorY = cy;
                lastSwipeTime = now;
                lastMoveTime = now;
                swipeArmed = true;
                prevFrameValid = false;
                cursorX = cx;
                cursorY = cy;
                dispX = cx;
                dispY = cy;
                cursorShown = true;
                listener.onCursorMove(cx, cy);
                break;
            }
            case MODE_BACK: {
                float cx = mapX((px[8] + px[12] + px[16]) / 3f);
                float cy = mapY((py[8] + py[12] + py[16]) / 3f);
                backStartY = cy;
                backStartTime = now;
                backLatched = false;
                cursorX = cx;
                cursorY = cy;
                dispX = cx;
                dispY = cy;
                cursorShown = true;
                listener.onCursorMove(cx, cy);
                break;
            }
            case MODE_NONE:
            default:
                if (cursorShown) {
                    cursorShown = false;
                    listener.onCursorHide();
                }
                break;
        }
    }

    private void updateCursor(long now) {
        float scale = Math.max(palmScale(), 1f);
        float tx = mapX(px[8]);
        float ty = mapY(py[8]);
        double tSec = now / 1000.0;

        // 拇指尖-食指尖的相对距离：只有真正贴近（即将接触）时才冻结光标，
        // 且进入 / 退出用不同阈值（滞回），避免指姿轻微变化导致光标反复冻结。
        float pinchD = dist(4, 8) / scale;
        boolean freeze = cursorFrozen ? (pinchD < PINCH_FREEZE_OFF) : (pinchD < PINCH_FREEZE_ON);
        // 手机正在晃动时，关键点几何会临时变形（拇食指比例忽大忽小）：既不冻结光标，也不判点击
        if (deviceShaking) {
            freeze = false;
        }

        // 手部是否停稳：用腕部位置判断（指尖本身会随手指动作晃，腕部才是“手整体有没有在动”）
        if (!wristInit) {
            wristX = px[0];
            wristY = py[0];
            wristAnchorX = wristX;
            wristAnchorY = wristY;
            wristStableSince = now;
            wristInit = true;
        } else {
            wristX += (px[0] - wristX) * 0.22f;
            wristY += (py[0] - wristY) * 0.22f;
            float wm = (float) Math.hypot(wristX - wristAnchorX, wristY - wristAnchorY);
            if (wm > imgW * 0.022f) {
                wristAnchorX = wristX;
                wristAnchorY = wristY;
                wristStableSince = now;
            }
        }

        double betaScale = deviceShaking ? FILTER_BETA_SCALE_MOVING : 1.0;
        double leadSec = deviceShaking ? FILTER_LEAD_MOVING_SEC : FILTER_LEAD_SEC;
        if (!cursorInit) {
            filterX.reset();
            filterY.reset();
            filterX.filter(tx, tSec, betaScale, 0.0);
            filterY.filter(ty, tSec, betaScale, 0.0);
            cursorX = tx;
            cursorY = ty;
            cursorStableSince = now;
            cursorInit = true;
            cursorFrozen = freeze;
        } else {
            if (!freeze) {
                if (cursorFrozen) {
                    // 捏合结束：滤波重置，光标立刻回到指尖当前位置，避免拖尾“缓一下”
                    filterX.reset();
                    filterY.reset();
                }
                float fx = (float) filterX.filter(tx, tSec, betaScale, leadSec);
                float fy = (float) filterY.filter(ty, tSec, betaScale, leadSec);
                // 限速：单帧最大位移封顶，防止偶发跳点 / 关键点错位 / 相机猛抖一下把光标甩到大半个屏幕外；
                // 手真的快速移动时目标持续存在，下一帧继续追，只是变成平滑滑过去而不是“瞬移”。
                float maxStep = screenW * (deviceShaking ? CURSOR_MAX_STEP_RATIO_MOVING : CURSOR_MAX_STEP_RATIO);
                float ddx = fx - cursorX;
                float ddy = fy - cursorY;
                float dd = (float) Math.hypot(ddx, ddy);
                if (dd > maxStep && dd > 1e-3f) {
                    float k = maxStep / dd;
                    fx = cursorX + ddx * k;
                    fy = cursorY + ddy * k;
                }
                cursorX = clamp(fx, 0f, screenW);
                cursorY = clamp(fy, 0f, screenH);
            }
            // 冻结期间保持 cursorX / cursorY 不变（点击就落在接触前瞄准的位置）
            cursorFrozen = freeze;
        }
        cursorShown = true;
        // ---- 桌面图标磁吸：把光标平滑吸向最近的桌面图标中心，点击也落在吸附后的位置 ----
        dispX = cursorX;
        dispY = cursorY;
        snapped = false;
        float[] st = snapTargets;
        if (st != null && st.length >= 2) {
            updateSnap(st);
        }
        listener.onCursorMove(dispX, dispY);

        long inMode = now - modeEnterTime;
        if (inMode < SETTLE_CURSOR_MS) {
            return;
        }
        boolean handStable = (now - wristStableSince) >= CURSOR_STABLE_WINDOW_MS;
        boolean clickCooledDown = (now - lastClickTime) > CLICK_COOLDOWN_MS;
        boolean indexLooksOut = indexOut(scale);

        if (deviceShaking) {
            // 手机明显晃动：这一帧不累计捏合、不触发点击（运动模糊下几何不可靠，容易误点）
            pinchFrames = 0;
            pinchRearmFrames = 0;
            return;
        }

        // ---- 捏合点击：拇指尖与食指尖接触（唯一保留的点击方式） ----
        // 手离太近 / 太靠边被画面裁掉时，贴边的关键点会挤在一起，容易把边缘抖动误判成“捏合”，
        // 这时关键点不可靠，不累计捏合帧、不触发点击（只保留光标跟随）。
        boolean reliable = (status == STATUS_OK);
        boolean inPinchZone = pinchD < PINCH_ON;
        if (pinchLatched) {
            // 点击后必须确认手已经“松开”才重新允许下一次点击：
            // 只要指尖距离离开捏合区（≥0.40 倍掌心尺度）连续 3 帧，或一次张开到 0.48 以上，就解锁；
            // 一直捏着不松（距离仍 <0.40）则保持锁定，不会在冷却结束后自动连点。
            if (pinchD > PINCH_OFF) {
                pinchRearmFrames = PINCH_REARM_FRAMES;
            } else if (!inPinchZone) {
                pinchRearmFrames++;
            } else {
                pinchRearmFrames = 0;
            }
            if (pinchRearmFrames >= PINCH_REARM_FRAMES) {
                pinchLatched = false;
                pinchRearmFrames = 0;
            }
        }
        if (!inPinchZone) {
            pinchFrames = 0;
        } else if (reliable && indexLooksOut) {
            pinchFrames++;
        } else {
            pinchFrames = 0;
        }
        // 指尖已经完全贴合（几乎重叠）时，不再要求“手停稳”，只要连续 3 帧即可点击，
        // 避免手在微动时捏合始终点不出来
        boolean deadOn = pinchD < 0.22f;
        if (!pinchLatched && clickCooledDown
                && (pinchFrames >= PINCH_FRAMES_NEEDED)
                && (handStable || (deadOn && pinchFrames >= 3))) {
            pinchLatched = true;
            pinchFrames = 0;
            lastClickTime = now;
            emitClick();
        }
    }

    /**
     * 桌面图标磁吸：光标（未吸附的指尖映射位置 cursorX/cursorY）进入某个图标中心周围 R 范围后，
     * 立即“咬住”这个图标，显示位置平滑收拢并**最终精确停在图标正中心**（不再按距离只拉近一部分）；
     * 之后只要指尖还在 1.25R 脱锁半径内，无论怎么轻微晃动 / 游走，光标都钉在图标中心不动，手感牢、点得准。
     * 超过 1.25R 才脱开、恢复跟随手指；脱开后在 R 内再次进入会重新吸住。
     * 手机在手里轻度移动 / 转动时磁吸照常生效（陀螺仪已做旋转补偿）。
     */
    private void updateSnap(float[] st) {
        float r = screenW * SNAP_RADIUS_RATIO;
        if (r <= 1f) {
            return;
        }
        int n = st.length / 2;
        if (snapLockActive) {
            // 桌面翻页 / 图标刷新后，原来吸住的图标可能已经不在了
            boolean exists = false;
            for (int i = 0; i < n; i++) {
                if (Math.abs(st[i * 2] - snapLockX) < 2f && Math.abs(st[i * 2 + 1] - snapLockY) < 2f) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                snapLockActive = false;
                snapDispValid = false;
            }
        }
        if (!snapLockActive) {
            float bestD = Float.MAX_VALUE;
            float bx = 0f, by = 0f;
            for (int i = 0; i < n; i++) {
                float tx = st[i * 2], ty = st[i * 2 + 1];
                float d = (float) Math.hypot(cursorX - tx, cursorY - ty);
                if (d < bestD) {
                    bestD = d;
                    bx = tx;
                    by = ty;
                }
            }
            if (bestD <= r) {
                snapLockActive = true;
                snapLockX = bx;
                snapLockY = by;
                snapDispX = cursorX;
                snapDispY = cursorY;
                snapDispValid = true;
            }
        }
        if (!snapLockActive) {
            return;
        }
        float d = (float) Math.hypot(cursorX - snapLockX, cursorY - snapLockY);
        if (d > r * SNAP_RELEASE_FACTOR) {
            snapLockActive = false;
            snapDispValid = false;
            return;
        }
        if (!snapDispValid) {
            snapDispX = cursorX;
            snapDispY = cursorY;
            snapDispValid = true;
        }
        // 平滑收拢到图标正中心，最后精确落在中心（不抖动、不停在偏心的位置）
        snapDispX += (snapLockX - snapDispX) * SNAP_EASE;
        snapDispY += (snapLockY - snapDispY) * SNAP_EASE;
        if (Math.abs(snapLockX - snapDispX) < 0.6f) {
            snapDispX = snapLockX;
        }
        if (Math.abs(snapLockY - snapDispY) < 0.6f) {
            snapDispY = snapLockY;
        }
        dispX = clamp(snapDispX, 0f, screenW);
        dispY = clamp(snapDispY, 0f, screenH);
        snapped = true;
    }

    private void emitClick() {
        // 已吸附时点击一定落在图标正中心（即使收拢动画还没走完）
        float px = (snapLockActive && snapped) ? snapLockX : dispX;
        float py = (snapLockActive && snapped) ? snapLockY : dispY;
        float cx = clamp(px, 2f, screenW - 2f);
        float cy = clamp(py, safeTop, screenH - safeBottom);
        listener.onClick(cx, cy);
    }

    private void updateScroll(long now) {
        float cx = mapX((px[8] + px[12]) * 0.5f);
        float cy = mapY((py[8] + py[12]) * 0.5f);

        if (deviceShaking) {
            // 手机明显晃动：画面里的位移大多是相机在动，不可靠。起点跟随光标、原地等待，不派发任何滑动
            prevFrameX = cx;
            prevFrameY = cy;
            prevFrameValid = true;
            anchorX = cx;
            anchorY = cy;
            lastMoveTime = now;
            swipeArmed = true;
            lastSwipeDir = 0;
            cursorX = cx;
            cursorY = cy;
            dispX = cx;
            dispY = cy;
            snapped = false;
            cursorShown = true;
            listener.onCursorMove(cx, cy);
            return;
        }

        // 逐帧位移：判断手是否正在移动（用于“静止后才重新允许滑动”）；同时拦截跳变
        boolean jumped = false;
        if (prevFrameValid) {
            float fdx = Math.abs(cx - prevFrameX);
            float fdy = Math.abs(cy - prevFrameY);
            if (fdx > screenW * MOTION_NOISE_RATIO || fdy > screenH * MOTION_NOISE_RATIO) {
                lastMoveTime = now;
            }
            // 单帧位移过大 = 跟踪跳变或换了只手，不算真实滑动，直接丢弃并重新锚定
            if (fdx > screenW * JUMP_RESET_X_RATIO || fdy > screenH * JUMP_RESET_Y_RATIO) {
                jumped = true;
            }
        }
        prevFrameX = cx;
        prevFrameY = cy;
        prevFrameValid = true;

        cursorX = cx;
        cursorY = cy;
        dispX = cx;
        dispY = cy;
        snapped = false;
        cursorShown = true;
        listener.onCursorMove(cx, cy);

        if (jumped) {
            anchorX = cx;
            anchorY = cy;
            return;
        }

        // 进入双指模式后的缓冲期：只跟踪，不滑动
        if (now - modeEnterTime < SETTLE_SCROLL_MS) {
            anchorX = cx;
            anchorY = cy;
            return;
        }

        // ---------------- 只允许从四条边的滑动区起手 ----------------
        boolean anchorInVerticalZone = inVerticalZone(anchorY);
        boolean anchorInHorizontalZone = inHorizontalZone(anchorX);
        boolean stillThisFrame = (now - lastMoveTime) >= MOTION_IDLE_MS;
        // 起点无效（在屏幕中部）或手刚静止时，起点跟随光标，保证从滑动区内起手才计数
        if (stillThisFrame || !(anchorInVerticalZone || anchorInHorizontalZone)) {
            anchorX = cx;
            anchorY = cy;
            anchorInVerticalZone = inVerticalZone(anchorY);
            anchorInHorizontalZone = inHorizontalZone(anchorX);
        }

        float dx = cx - anchorX;
        float dy = cy - anchorY;
        float adx = Math.abs(dx);
        float ady = Math.abs(dy);
        boolean horizontal = anchorInHorizontalZone && adx > screenW * SWIPE_THRESHOLD_X_RATIO
                && adx >= ady * SCROLL_AXIS_DOMINANCE;
        boolean vertical = anchorInVerticalZone && ady > screenH * SWIPE_THRESHOLD_Y_RATIO
                && ady >= adx * SCROLL_AXIS_DOMINANCE;
        if (!horizontal && !vertical) {
            // 没到触发条件：如果处在“锁定状态”且已经停稳 + 间隔够，就解锁
            if (!swipeArmed && now - lastMoveTime >= SWIPE_QUIET_MS
                    && now - lastSwipeTime >= SCROLL_COOLDOWN_MS) {
                swipeArmed = true;
                lastSwipeDir = 0;
                anchorX = cx;
                anchorY = cy;
            }
            return;
        }

        int dir = horizontal ? (dx > 0 ? 1 : -1) : (dy > 0 ? 1 : -1);
        boolean sameDir = (dir == lastSwipeDir) && (now - lastSwipeTime >= SCROLL_REPEAT_MS);
        boolean fresh = swipeArmed && (now - lastSwipeTime >= SCROLL_COOLDOWN_MS);

        if (sameDir || fresh) {
            dispatchSwipe(horizontal, dir);
            anchorX = cx;
            anchorY = cy;
            lastSwipeTime = now;
            lastSwipeDir = dir;
            // 同方向续滑保持“已武装”，划得连贯；新的一次滑动则先锁住，防手指收回反向再翻
            swipeArmed = sameDir;
            if (!sameDir) {
                lastMoveTime = now;
            }
        } else {
            // 反向或过快：忽略这次位移，并重置起点，避免把收回的位移攒成一次反向滑动
            anchorX = cx;
            anchorY = cy;
        }
    }

    /** 发出一次标准滑动手势：行程拉长、时间缩短，形成“快划”更容易被系统识别为翻页/滚动。 */
    private void dispatchSwipe(boolean horizontal, int dir) {
        if (horizontal) {
            float travel = screenW * 0.62f;
            float y = screenH * 0.5f;
            listener.onSwipe(screenW * 0.5f - dir * travel * 0.5f, y,
                    screenW * 0.5f + dir * travel * 0.5f, y, 150);
        } else {
            float travel = screenH * 0.52f;
            float x = screenW * 0.5f;
            listener.onSwipe(x, screenH * 0.5f - dir * travel * 0.5f,
                    x, screenH * 0.5f + dir * travel * 0.5f, 150);
        }
    }

    /** 顶部 / 底部边缘滑动区（纵向滑动）。 */
    private boolean inVerticalZone(float y) {
        return y <= screenH * ZONE_TOP_RATIO || y >= screenH * (1f - ZONE_BOTTOM_RATIO);
    }

    /** 左侧 / 右侧边缘滑动区（横向滑动）。 */
    private boolean inHorizontalZone(float x) {
        return x <= screenW * ZONE_SIDE_RATIO || x >= screenW * (1f - ZONE_SIDE_RATIO);
    }

    private void updateBack(long now) {
        float cx = mapX((px[8] + px[12] + px[16]) / 3f);
        float cy = mapY((py[8] + py[12] + py[16]) / 3f);
        cursorX = cx;
        cursorY = cy;
        dispX = cx;
        dispY = cy;
        snapped = false;
        cursorShown = true;
        listener.onCursorMove(cx, cy);

        if (deviceShaking) {
            // 手机明显晃动：重新锚定，不判定返回 / 回主页
            backStartY = cy;
            backStartTime = now;
            return;
        }
        if (backLatched || now - modeEnterTime < SETTLE_BACK_MS) {
            return;
        }
        if (backHomeZone) {
            // 底部区域起手：向上滑回主页（与系统“底部上滑回桌面”的直觉一致）。
            // 往下掉 / 往回拉时把锚点跟到最低点，避免先下后上的抖动被累计成一次上滑。
            if (cy > backStartY) {
                backStartY = cy;
                backStartTime = now;
                return;
            }
            if (now - backStartTime > BACK_WINDOW_MS) {
                backStartY = cy;
                backStartTime = now;
                return;
            }
            float up = backStartY - cy;
            if (up > screenH * BACK_DISTANCE_RATIO) {
                backLatched = true;
                listener.onHome();
            }
            return;
        }
        if (cy < backStartY) {
            backStartY = cy;
            backStartTime = now;
            return;
        }
        if (now - backStartTime > BACK_WINDOW_MS) {
            backStartY = cy;
            backStartTime = now;
            return;
        }
        float dy = cy - backStartY;
        if (dy > screenH * BACK_DISTANCE_RATIO) {
            backLatched = true;
            listener.onBack();
        }
    }

    private int countExtendedFingers() {
        int c = 0;
        if (isExtended(8, 6, 5, false)) c++;
        if (isExtended(12, 10, 9, false)) c++;
        if (isExtended(16, 14, 13, true)) c++;
        if (isExtended(20, 18, 17, true)) c++;
        return c;
    }

    /**
     * 手指是否伸直：
     *  1) 指尖到手腕的距离要同时明显大于 PIP、MCP 到手腕的距离（蜷起的指尖离手腕近）；
     *  2) PIP 关节要基本伸直：MCP→PIP 与 PIP→指尖两段方向一致（夹角余弦 > 阈值）。
     * 无名指 / 小指（outer=true）决定“是不是三指”，要求更严，避免双指滑动时被误数成三指。
     */
    private boolean isExtended(int tip, int pip, int mcp, boolean outer) {
        float dt = dist(tip, 0);
        float dp = dist(pip, 0);
        float dm = dist(mcp, 0);
        float minPip = outer ? EXT_OUTER_TIP_VS_PIP : EXT_TIP_VS_PIP;
        float minMcp = outer ? EXT_OUTER_TIP_VS_MCP : EXT_TIP_VS_MCP;
        if (!(dt > dp * minPip && dt > dm * minMcp)) {
            return false;
        }
        float ax = px[pip] - px[mcp];
        float ay = py[pip] - py[mcp];
        float bx = px[tip] - px[pip];
        float by = py[tip] - py[pip];
        float la = (float) Math.hypot(ax, ay);
        float lb = (float) Math.hypot(bx, by);
        if (la < 1f || lb < 1f) {
            return false;
        }
        float cos = (ax * bx + ay * by) / (la * lb);
        return cos > (outer ? EXT_OUTER_PIP_COS_MIN : EXT_PIP_COS_MIN);
    }

    private float palmScale() {
        return dist(0, 9);
    }

    /** 关键点贴住画面边缘的数量：贴边的点越多，说明手离镜头太近或太靠边被裁掉了。 */
    private int clippedLandmarks() {
        int n = 0;
        int[] key = {5, 9, 13, 17, 4, 8, 12, 16, 20};
        float marginX = imgW * 0.035f;
        float marginY = imgH * 0.035f;
        for (int i : key) {
            if (px[i] <= marginX || px[i] >= imgW - marginX
                    || py[i] <= marginY || py[i] >= imgH - marginY) {
                n++;
            }
        }
        return n;
    }

    /**
     * 食指是否“伸在外面”（没有被蜷进掌心）。
     * 用指尖到食指根部的距离判断：握拳时指尖贴着手掌根部（很小），
     * 捏合 / 微弯的食指指尖仍远离根部，据此排除握拳造成的假捏合。
     */
    private boolean indexOut(float scale) {
        return dist(8, 5) > scale * PINCH_INDEX_SEGMENT_MIN || dist(8, 0) > scale * PINCH_INDEX_MIN;
    }

    /** 拇指尖与食指尖贴在一起、且食指没有蜷进掌心（用于握拳与捏合的区分）。 */
    private boolean isPinchPose() {
        float s = palmScale();
        if (s <= 0f) {
            return false;
        }
        return dist(4, 8) < s * PINCH_POSE_RATIO && indexOut(s);
    }

    private float dist(int a, int b) {
        float dx = px[a] - px[b];
        float dy = py[a] - py[b];
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private static float clamp(float v, float lo, float hi) {
        if (hi < lo) {
            return lo;
        }
        return Math.max(lo, Math.min(v, hi));
    }

    /**
     * 灵敏度补偿：只把摄像头画面中央 ACTIVE_SPAN 这一块“活动区”映射到整个屏幕。
     * 手指不必移到画面边缘（那里容易被裁掉、识别不稳），在画面中间 72% 范围内
     * 就能把光标送到屏幕四角；等效灵敏度放大 1 / ACTIVE_SPAN ≈ 1.39 倍，
     * 超出活动区后光标贴住屏幕边缘（clamp），不会跑飞。
     */
    public static final float ACTIVE_SPAN = 0.72f;
    private static final float ACTIVE_MARGIN = (1f - ACTIVE_SPAN) * 0.5f;

    /** 前置摄像头画面做水平镜像，使手的移动方向与屏幕光标方向一致；再按活动区放大并限制在屏幕内。 */
    private float mapX(float cameraPx) {
        float u = 1f - cameraPx / imgW;
        u = (u - ACTIVE_MARGIN) / ACTIVE_SPAN;
        return clamp01(u) * screenW;
    }

    private float mapY(float cameraPy) {
        float v = cameraPy / imgH;
        v = (v - ACTIVE_MARGIN) / ACTIVE_SPAN;
        return clamp01(v) * screenH;
    }

    /**
     * One Euro Filter：一阶自适应低通滤波器。
     * 速度慢时截止频率低 -> 抑制手抖；速度快时截止频率提高 -> 跟手不拖尾。
     */
    private static final class OneEuroFilter {
        private final double minCutoff;
        private final double beta;
        private final double dCutoff;
        private boolean inited = false;
        private double lastRaw = 0;
        private double lastTime = -1;
        private double xHat = 0;
        private double dxHat = 0;

        OneEuroFilter(double minCutoff, double beta, double dCutoff) {
            this.minCutoff = minCutoff;
            this.beta = beta;
            this.dCutoff = dCutoff;
        }

        void reset() {
            inited = false;
            lastTime = -1;
            lastRaw = 0;
            xHat = 0;
            dxHat = 0;
        }

        double filter(double x, double tSec, double betaScale, double leadSec) {
            double dt = lastTime < 0 ? (1.0 / 30.0) : (tSec - lastTime);
            if (dt <= 1e-4) {
                dt = 1.0 / 30.0;
            }
            if (dt > 0.25) {
                dt = 0.25;
            }
            double dx = inited ? (x - lastRaw) / dt : 0;
            double aD = alpha(dCutoff, dt);
            dxHat = inited ? (dxHat + aD * (dx - dxHat)) : dx;
            double cutoff = minCutoff + beta * betaScale * Math.abs(dxHat);
            double a = alpha(cutoff, dt);
            xHat = inited ? (xHat + a * (x - xHat)) : x;
            lastRaw = x;
            lastTime = tSec;
            inited = true;
            // 领先补偿：按当前估计速度往前推一小段，把低通滤波引入的滞后补回来一部分
            return xHat + dxHat * leadSec;
        }

        private static double alpha(double cutoff, double dt) {
            double tau = 1.0 / (2.0 * Math.PI * cutoff);
            return 1.0 / (1.0 + tau / dt);
        }
    }
}