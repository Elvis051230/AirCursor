package com.aircursor.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.SizeF;
import android.view.Gravity;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraControl;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ExposureState;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LifecycleService;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 前台服务：前置摄像头 -> MediaPipe 手部关键点（VIDEO 跟踪模式，最多两只手）
 *          -> GestureEngine 手势识别
 *          -> 全屏透明悬浮层上的光标（WindowManager Overlay） + 无障碍手势（点击/滑动/返回）。
 *
 * 稳定性增强：
 *   - 摄像头看门狗：超过 3 秒没有处理到画面（例如切到桌面后被系统暂时回收相机）自动重新绑定前置摄像头；
 *   - 多手识别：同时检测两只手，由 GestureEngine 选出正在做手势的那只，避免一手拿手机时选错手；
 *   - 弱光自适应：直方图自动色阶 + 增益（最高 3 倍）+ 摄像头曝光补偿自动调节。
 */
public class FloatingService extends LifecycleService implements GestureEngine.Listener {

    private static final String TAG = "AirCursor-Service";
    public static final String ACTION_STOP = "com.aircursor.app.action.STOP_SERVICE";
    private static final String CHANNEL_ID = "aircursor_channel";
    private static final int NOTIF_ID = 1001;

    /** 供界面查询服务是否在运行。 */
    public static volatile boolean isRunning = false;

    private Handler mainHandler;
    private WindowManager windowManager;
    private CursorView cursorView;
    private boolean overlayAdded = false;
    private int screenW = 1080;
    private int screenH = 2340;

    private GestureEngine engine;
    private HandLandmarker handLandmarker;
    private ExecutorService analysisExecutor;
    private ProcessCameraProvider cameraProvider;
    private volatile boolean cameraStarted = false;
    private volatile boolean cameraOpening = false;
    // ---- 前置摄像头占用检测（如打开系统相机 / 扫码 / 视频通话时，系统会把摄像头从本服务收回）----
    private CameraManager cameraManager;
    private volatile String frontCameraId = null;
    /** 前置摄像头正被其它应用占用（被系统收回）：暂停重试、屏内提示原因，对方释放后自动重新绑定恢复 */
    private volatile boolean cameraOccupied = false;
    private volatile long cameraOccupiedSince = 0L;
    /** 本服务自己 unbindAll / 重新绑定的时间戳：紧随其后的短暂 unavailable 回调不算“被其它应用占用” */
    private volatile long selfRebindTime = 0L;
    /** 开始尝试绑定摄像头的时刻：用于检测 onCameraAvailable 不回调等异常情况下 bind 卡死 */
    private volatile long cameraOpeningSince = 0L;
    private final Runnable resumeCameraTask = new Runnable() {
        @Override
        public void run() {
            if (!isRunning || simActive || cameraOccupied) {
                return;
            }
            if (cameraOpening) {
                long since = cameraOpeningSince;
                if (since > 0 && SystemClock.uptimeMillis() - since < 1500L) {
                    mainHandler.postDelayed(this, 400L);
                    return;
                }
                // 上一次绑定尝试卡住太久：强制复位后重新绑定
                cameraOpening = false;
                cameraStarted = false;
            }
            Diag.log(FloatingService.this, "CAM resume after occupied");
            if (engine != null) {
                engine.reset();
            }
            restartCamera();
        }
    };
    private final CameraManager.AvailabilityCallback cameraAvailabilityCallback =
            new CameraManager.AvailabilityCallback() {
        @Override
        public void onCameraUnavailable(String cameraId) {
            if (frontCameraId != null && frontCameraId.equals(cameraId)) {
                if (SystemClock.uptimeMillis() - selfRebindTime < 300L) {
                    return; // 本服务自己解绑 / 重绑引起的短暂不可用
                }
                boolean newly = !cameraOccupied;
                cameraOccupied = true;
                cameraOccupiedSince = SystemClock.uptimeMillis();
                if (newly) {
                    Diag.log(FloatingService.this, "CAM occupied by other app");
                    if (engine != null) {
                        engine.reset();
                    }
                }
            }
        }

        @Override
        public void onCameraAvailable(String cameraId) {
            if (frontCameraId != null && frontCameraId.equals(cameraId)) {
                long now = SystemClock.uptimeMillis();
                boolean wasOccupied = cameraOccupied;
                cameraOccupied = false; // 摄像头已可用：无论之前是否误判，都解除暂停状态
                if (wasOccupied) {
                    Diag.log(FloatingService.this, "CAM released by other app");
                    if (now - selfRebindTime >= 300L && isRunning && !simActive && mainHandler != null) {
                        mainHandler.removeCallbacks(resumeCameraTask);
                        mainHandler.postDelayed(resumeCameraTask, 350L);
                    }
                }
            }
        }
    };
    private long lastProcessedTime = 0L;
    /** 上一帧画面平均亮度（0~255），用于判断“光线太暗” */
    private float lastMeanY = 128f;
    /** 当前屏内提示文案，避免每帧重复设置 */
    private String currentHint = null;
    private long lastBindTime = 0L;
    private long lastDetectTs = 0L;
    // 摄像头流水线性能统计（每 3 秒输出一条 AirCursor-Perf 日志）
    private long perfWinStart = 0L;
    private int perfFrames = 0;
    private long perfConvertNs = 0L;
    private long perfDetectNs = 0L;

    private int[] argbBuf;
    private int bufW = 0;
    private int bufH = 0;
    private byte[] yCopy, uCopy, vCopy;
    private int[] cR, cG, cB;
    private final float[][] handX = new float[2][21];
    private final float[][] handY = new float[2][21];

    // ---- 手机运动检测（陀螺仪 / 线性加速度）+ 陀螺仪旋转补偿 ----
    private SensorManager sensorManager;
    private boolean gyroAvailable = false;
    /** 陀螺仪采样环形缓冲区（按时间戳积分出两帧之间手机转过的角度） */
    private static final int GYRO_RING = 160;
    private final Object gyroLock = new Object();
    private final long[] gyroTs = new long[GYRO_RING];
    private final float[] gyroVx = new float[GYRO_RING];
    private final float[] gyroVy = new float[GYRO_RING];
    private final float[] gyroVz = new float[GYRO_RING];
    private int gyroHead = 0;
    private int gyroSize = 0;
    private volatile float lastGyroSpeed = 0f;
    private volatile float lastLinAccel = 0f;
    /** 静止时缓慢学习的陀螺仪零偏（弧度/秒），积分前扣掉 */
    private float gyroBiasX = 0f, gyroBiasY = 0f, gyroBiasZ = 0f;
    private long prevFrameTsNs = 0L;
    private final float[] rotTmp = new float[3];
    /** 前摄像头等效焦距（毫米）与传感器物理短边（毫米）：用于陀螺仪角度 → 画面像素位移的换算 */
    private float focalMm = 0f;
    private float sensorShortMm = 0f;
    private boolean focalResolved = false;
    private boolean lastLoggedMoving = false;
    private boolean lastLoggedShaking = false;

    private final SensorEventListener motionListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent e) {
            if (e == null || e.values == null || e.sensor == null) {
                return;
            }
            if (e.sensor.getType() == Sensor.TYPE_GYROSCOPE) {
                float gx = e.values[0], gy = e.values[1], gz = e.values[2];
                float sp = (float) Math.sqrt(gx * gx + gy * gy + gz * gz);
                lastGyroSpeed = sp;
                if (sp < 0.08f) {
                    // 手机基本静止：缓慢估计零偏
                    gyroBiasX += (gx - gyroBiasX) * 0.02f;
                    gyroBiasY += (gy - gyroBiasY) * 0.02f;
                    gyroBiasZ += (gz - gyroBiasZ) * 0.02f;
                }
                synchronized (gyroLock) {
                    gyroTs[gyroHead] = e.timestamp;
                    gyroVx[gyroHead] = gx - gyroBiasX;
                    gyroVy[gyroHead] = gy - gyroBiasY;
                    gyroVz[gyroHead] = gz - gyroBiasZ;
                    gyroHead = (gyroHead + 1) % GYRO_RING;
                    if (gyroSize < GYRO_RING) {
                        gyroSize++;
                    }
                }
            } else if (e.sensor.getType() == Sensor.TYPE_LINEAR_ACCELERATION) {
                float ax = e.values[0], ay = e.values[1], az = e.values[2];
                lastLinAccel = (float) Math.sqrt(ax * ax + ay * ay + az * az);
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {
        }
    };

    // ---- 弱光增强 ----
    private CameraControl cameraControl;
    private boolean exposureSupported = false;
    private int expMin = 0;
    private int expMax = 0;
    private int currentExposureTarget = Integer.MIN_VALUE;
    private long lastExposureAdjustTime = -100000L;
    private float lutGain = 1f;
    private float lutOffset = 0f;
    private final int[] lumaLut = new int[256];
    private final int[] histBuf = new int[256];

    // ---- 自检仿真（仅调试包；通过 adb broadcast 触发） ----
    public static final String ACTION_SIM = "com.aircursor.app.SIM";
    private SimDriver simDriver;
    private BroadcastReceiver simReceiver;
    private volatile boolean simActive = false;

    /** 防误触：熄屏时立即清空手势状态，避免亮屏后沿用旧状态误触发。 */
    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent != null && Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                if (engine != null) {
                    engine.reset();
                }
            }
        }
    };

    /** 看门狗：定期检查是否还有画面在流动，卡住就重启前置摄像头。 */
    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!isRunning) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (simActive) {
                mainHandler.postDelayed(this, 2000L);
                return;
            }
            if (cameraOpening && cameraOpeningSince > 0 && now - cameraOpeningSince > 4000L) {
                // 绑定调用迟迟没有完成（个别机型在摄像头被抢占时 bind 不返回也不抛错）：强制复位
                Log.w(TAG, "Watchdog: camera open timeout, reset");
                Diag.log(FloatingService.this, "CAM open timeout reset");
                cameraOpening = false;
                cameraStarted = false;
                selfRebindTime = 0L;
            }
            if (cameraOccupied) {
                // 摄像头被其它应用（相机 / 扫码 / 视频通话等）占用：不要反复抢绑，等对方释放后由可用性回调恢复。
                // 但若画面实际已经恢复流动，以真实画面为准解除暂停。
                if (now - lastProcessedTime < 1500L) {
                    cameraOccupied = false;
                    Diag.log(FloatingService.this, "CAM flowing in watchdog, clear occupied");
                }
            } else if (!cameraOpening && now - lastBindTime > 3000L && now - lastProcessedTime > 3000L) {
                Log.w(TAG, "Watchdog: camera frames stalled, restarting front camera");
                restartCamera();
            }
            // 没有新画面时（如摄像头被占用）analyze 不会被调用，这里定期刷新屏内原因提示
            refreshHint(now);
            mainHandler.postDelayed(this, 2000L);
        }
    };

    // ---- 桌面图标磁吸：每隔约 0.6 秒在“单指光标模式 + 前台是桌面”时刷新一次桌面图标中心 ----
    private static final long SNAP_POLL_MS = 600L;
    /** 仅调试版：SIM 广播带 snap=true 时，仿真期间也保留磁吸（用于真机验证吸附/落点）。 */
    private volatile boolean simSnap = false;
    private float[] lastSnapTargets = null;
    private int snapTargetCount = 0;
    private long lastSnapLogTime = 0L;
    /** 桌面节点枚举放到独立低优先级线程，避免主线程被无障碍 IPC 拖慢导致光标掉帧。 */
    private ExecutorService snapExecutor = null;
    private volatile boolean snapBusy = false;

    private final Runnable snapPoller = new Runnable() {
        @Override
        public void run() {
            if (!isRunning) {
                return;
            }
            final ExecutorService ex = snapExecutor;
            if (ex != null && !snapBusy) {
                snapBusy = true;
                try {
                    ex.execute(() -> {
                        try {
                            if (isRunning) {
                                pollSnapTargets();
                            }
                        } catch (Throwable t) {
                            Log.w(TAG, "pollSnapTargets error", t);
                        } finally {
                            snapBusy = false;
                        }
                    });
                } catch (Throwable t) {
                    snapBusy = false;
                }
            }
            mainHandler.postDelayed(this, SNAP_POLL_MS);
        }
    };

    private static boolean sameTargets(float[] a, float[] b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null || a.length != b.length) {
            return false;
        }
        for (int i = 0; i < a.length; i++) {
            if (a[i] != b[i]) {
                return false;
            }
        }
        return true;
    }

    /** 连续几次采集失败才清空磁吸目标（容忍无障碍节点偶发返回 null / 手势切换瞬间的抖动，避免磁吸忽有忽无） */
    private int snapNullStreak = 0;

    /** 刷新桌面图标中心并交给引擎做磁吸；离开桌面 / 非光标模式时清空，磁吸自动失效。 */
    private void pollSnapTargets() {
        GestureEngine eng = engine;
        if (eng == null) {
            return;
        }
        boolean active = !(simActive && !simSnap) && eng.getMode() == GestureEngine.MODE_CURSOR && AirAccessibilityService.isReady();
        float[] targets = active ? AirAccessibilityService.collectHomeSnapTargets(this) : null;
        if (targets == null || targets.length < 2) {
            snapNullStreak++;
            // 容忍一次瞬时失败：保留上一轮目标，磁吸不中断
            if (snapNullStreak < 2 && lastSnapTargets != null) {
                return;
            }
            targets = null;
            if (!active) {
                if (snapTargetCount != 0 || lastSnapTargets != null) {
                    lastSnapTargets = null;
                    snapTargetCount = 0;
                    eng.setSnapTargets(null);
                    Diag.log(this, "SNAP off");
                }
                return;
            }
        } else {
            snapNullStreak = 0;
        }
        if (!sameTargets(targets, lastSnapTargets)) {
            lastSnapTargets = targets;
            snapTargetCount = targets == null ? 0 : targets.length / 2;
            eng.setSnapTargets(targets);
            long now = SystemClock.uptimeMillis();
            if (now - lastSnapLogTime > 1000L) {
                lastSnapLogTime = now;
                Diag.log(this, "SNAP targets=" + snapTargetCount);
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        isRunning = true;
        mainHandler = new Handler(Looper.getMainLooper());
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        engine = new GestureEngine(this);

        createNotificationChannel();
        measureScreen();
        engine.setScreenSize(screenW, screenH);
        setupOverlay();
        try {
            ContextCompat.registerReceiver(this, screenReceiver,
                    new IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED);
        } catch (Exception e) {
            Log.w(TAG, "register screen receiver failed", e);
        }

        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            simDriver = new SimDriver(this, mainHandler, engine, cursorView);
            simReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null) {
                        return;
                    }
                    String seq = intent.getStringExtra("seq");
                    float u = intent.getFloatExtra("u", 0.5f);
                    float v = intent.getFloatExtra("v", 0.5f);
                    if ("snapchk".equals(seq)) {
                        // 仅调试版：输出桌面图标采集诊断信息（不启动仿真、不动光标）
                        Diag.log(context.getApplicationContext(), AirAccessibilityService.debugSnapDump(context.getApplicationContext()));
                        return;
                    }
                    boolean stop = seq == null || "stop".equals(seq);
                    simActive = !stop;
                    simSnap = !stop && intent.getBooleanExtra("snap", false);
                    if (stop) {
                        simDriver.stop();
                        engine.reset();
                    } else {
                        simDriver.start(seq, u, v);
                    }
                }
            };
            try {
                ContextCompat.registerReceiver(this, simReceiver,
                        new IntentFilter(ACTION_SIM), ContextCompat.RECEIVER_EXPORTED);
            } catch (Exception e) {
                Log.w(TAG, "register sim receiver failed", e);
            }
        }

        analysisExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "AirCursor-Analyzer");
            t.setPriority(Thread.MAX_PRIORITY);
            return t;
        });
        initHandLandmarker();
        rebuildLut(1f, 0f);
        setupMotionSensors();
        snapExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "AirCursor-Snap");
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });
        mainHandler.postDelayed(watchdog, 3000L);
        mainHandler.postDelayed(snapPoller, 800L);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        super.onStartCommand(intent, flags, startId);
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(),
                    Build.VERSION.SDK_INT >= 29 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA : 0);
        } catch (Exception e) {
            Log.e(TAG, "startForeground failed", e);
        }
        if (!cameraStarted && !cameraOpening) {
            startCamera();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        isRunning = false;
        try {
            mainHandler.removeCallbacksAndMessages(null);
            if (engine != null) {
                engine.reset();
            }
            cameraStarted = false;
            cameraOpening = false;
            if (cameraProvider != null) {
                cameraProvider.unbindAll();
                cameraProvider = null;
            }
            if (analysisExecutor != null) {
                analysisExecutor.shutdownNow();
            }
            if (snapExecutor != null) {
                snapExecutor.shutdownNow();
                snapExecutor = null;
            }
            if (handLandmarker != null) {
                handLandmarker.close();
                handLandmarker = null;
            }
            if (overlayAdded && cursorView != null) {
                windowManager.removeView(cursorView);
                overlayAdded = false;
            }
            try {
                unregisterReceiver(screenReceiver);
            } catch (Exception ignored) {
            }
            if (sensorManager != null) {
                try {
                    sensorManager.unregisterListener(motionListener);
                } catch (Exception ignored) {
                }
                sensorManager = null;
            }
            if (cameraManager != null) {
                try {
                    cameraManager.unregisterAvailabilityCallback(cameraAvailabilityCallback);
                } catch (Exception ignored) {
                }
                cameraManager = null;
            }
            if (simDriver != null) {
                simDriver.stop();
            }
            if (simReceiver != null) {
                try {
                    unregisterReceiver(simReceiver);
                } catch (Exception ignored) {
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "cleanup error", e);
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ 初始化

    /** 注册陀螺仪 / 线性加速度传感器，并读取前摄像头焦距参数（用于旋转补偿）。 */
    private void setupMotionSensors() {
        try {
            sensorManager = (SensorManager) getSystemService(SENSOR_SERVICE);
            if (sensorManager != null) {
                Sensor gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
                if (gyro != null) {
                    sensorManager.registerListener(motionListener, gyro, SensorManager.SENSOR_DELAY_GAME, mainHandler);
                    gyroAvailable = true;
                }
                Sensor lin = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION);
                if (lin != null) {
                    sensorManager.registerListener(motionListener, lin, SensorManager.SENSOR_DELAY_UI, mainHandler);
                }
                Log.i(TAG, "motion sensors: gyro=" + (gyro != null) + " linAcc=" + (lin != null));
            }
        } catch (Throwable t) {
            Log.w(TAG, "setup motion sensors failed", t);
        }
        readCameraFocalInfo();
        setupCameraAvailability();
    }

    /** 监听前置摄像头的可用性：被其它应用占用 / 释放时及时暂停与恢复。 */
    private void setupCameraAvailability() {
        try {
            cameraManager = (CameraManager) getSystemService(CAMERA_SERVICE);
            if (cameraManager != null) {
                cameraManager.registerAvailabilityCallback(
                        ContextCompat.getMainExecutor(this), cameraAvailabilityCallback);
            }
        } catch (Throwable t) {
            Log.w(TAG, "register camera availability failed", t);
        }
    }

    private void readCameraFocalInfo() {
        try {
            CameraManager cm = (CameraManager) getSystemService(CAMERA_SERVICE);
            if (cm == null) {
                return;
            }
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics cc = cm.getCameraCharacteristics(id);
                Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                if (facing == null || facing != CameraCharacteristics.LENS_FACING_FRONT) {
                    continue;
                }
                frontCameraId = id;
                float[] fl = cc.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
                SizeF ps = cc.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
                if (fl != null && fl.length > 0 && ps != null) {
                    float shortSide = Math.min(ps.getWidth(), ps.getHeight());
                    if (fl[0] > 0.1f && shortSide > 0.1f) {
                        focalMm = fl[0];
                        sensorShortMm = shortSide;
                    }
                }
                break;
            }
        } catch (Throwable t) {
            Log.w(TAG, "readCameraFocalInfo failed", t);
        }
    }

    /** 把 [fromNs, toNs] 时间段内陀螺仪采样积分成绕设备 x / y / z 轴转过的角度（弧度）。 */
    private void integrateGyro(long fromNs, long toNs, float[] out) {
        out[0] = 0f;
        out[1] = 0f;
        out[2] = 0f;
        if (toNs <= fromNs || gyroSize < 2) {
            return;
        }
        double ax = 0, ay = 0, az = 0;
        synchronized (gyroLock) {
            int start = (gyroHead - gyroSize + GYRO_RING) % GYRO_RING;
            boolean have = false;
            long prevT = fromNs;
            float px = 0f, py = 0f, pz = 0f;
            for (int k = 0; k < gyroSize; k++) {
                int idx = (start + k) % GYRO_RING;
                long ts = gyroTs[idx];
                if (ts <= fromNs) {
                    px = gyroVx[idx];
                    py = gyroVy[idx];
                    pz = gyroVz[idx];
                    prevT = fromNs;
                    have = true;
                    continue;
                }
                if (ts >= toNs) {
                    break;
                }
                if (have && ts > prevT) {
                    long dt = ts - prevT;
                    ax += px * dt;
                    ay += py * dt;
                    az += pz * dt;
                }
                px = gyroVx[idx];
                py = gyroVy[idx];
                pz = gyroVz[idx];
                prevT = ts;
                have = true;
            }
            if (have && toNs > prevT) {
                long dt = toNs - prevT;
                ax += px * dt;
                ay += py * dt;
                az += pz * dt;
            }
        }
        out[0] = (float) (ax * 1e-9);
        out[1] = (float) (ay * 1e-9);
        out[2] = (float) (az * 1e-9);
    }

    /** 计算上一帧到本帧之间手机转过的角度并交给 GestureEngine 做画面补偿。 */
    private void applyFrameRotation(ImageProxy image) {
        long nowNs = SystemClock.elapsedRealtimeNanos();
        long frameTs = 0L;
        try {
            frameTs = image.getImageInfo().getTimestamp();
        } catch (Throwable ignored) {
        }
        // 相机时间戳异常（比如与系统时钟不走同一时基）时退回处理时刻
        if (frameTs <= 0L || Math.abs(nowNs - frameTs) > 3_000_000_000L) {
            frameTs = nowNs;
        }
        long gap = frameTs - prevFrameTsNs;
        float rx = 0f, ry = 0f, rz = 0f;
        if (gyroAvailable && prevFrameTsNs > 0L && gap > 0L && gap < 250_000_000L) {
            integrateGyro(prevFrameTsNs, frameTs, rotTmp);
            rx = rotTmp[0];
            ry = rotTmp[1];
            rz = rotTmp[2];
        }
        prevFrameTsNs = frameTs;
        engine.setFrameRotation(rx, ry, rz);
    }

    private void measureScreen() {
        float density = getResources().getDisplayMetrics().density;
        int safeTop = Math.round(30 * density);
        int safeBottom = Math.round(24 * density);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            android.view.WindowMetrics metrics = wm.getCurrentWindowMetrics();
            android.graphics.Rect bounds = metrics.getBounds();
            screenW = bounds.width();
            screenH = bounds.height();
            android.graphics.Insets insets = metrics.getWindowInsets().getInsets(
                    android.view.WindowInsets.Type.statusBars()
                            | android.view.WindowInsets.Type.navigationBars());
            safeTop = insets.top + Math.round(8 * density);
            safeBottom = insets.bottom + Math.round(8 * density);
        } else {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            screenW = dm.widthPixels;
            screenH = dm.heightPixels;
        }
        engine.setSafeArea(safeTop, safeBottom);
    }

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "隔空光标",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("隔空手势识别服务的运行状态");
        nm.createNotificationChannel(channel);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_cursor)
                .setContentTitle("隔空光标正在运行")
                .setContentText("单指唤出光标 · 拇指食指捏合点击 · 双指四边滑动 · 三指下滑返回")
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(pi)
                .build();
    }

    private void setupOverlay() {
        cursorView = new CursorView(this);
        cursorView.setScreenSize(screenW, screenH);
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = 0;
        params.y = 0;
        if (Build.VERSION.SDK_INT >= 28) {
            params.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        }
        try {
            windowManager.addView(cursorView, params);
            overlayAdded = true;
        } catch (Exception e) {
            Log.e(TAG, "add overlay failed (no permission?)", e);
            overlayAdded = false;
        }
    }

    private void initHandLandmarker() {
        // 优先尝试 GPU 推理（Adreno/Mali 上通常比 CPU 快一倍以上，识别帧率更高、光标更跟手）；
        // 若机型不支持/初始化失败，再自动回退到 CPU。
        handLandmarker = null;
        try {
            initHandLandmarkerWith(com.google.mediapipe.tasks.core.Delegate.GPU);
            Diag.log(this, "LM delegate=GPU");
            Log.i(TAG, "HandLandmarker initialized on GPU (VIDEO mode, up to 2 hands)");
        } catch (Throwable t) {
            Log.w(TAG, "GPU HandLandmarker unavailable, fallback to CPU", t);
            Diag.log(this, "LM GPU failed: " + t);
            handLandmarker = null;
            try {
                initHandLandmarkerWith(com.google.mediapipe.tasks.core.Delegate.CPU);
                Diag.log(this, "LM delegate=CPU");
                Log.i(TAG, "HandLandmarker initialized on CPU (VIDEO mode, up to 2 hands)");
            } catch (Throwable t2) {
                Log.e(TAG, "init HandLandmarker failed", t2);
                CrashLog.record(this, "initHandLandmarker", t2);
                Diag.log(this, "LM CPU failed: " + t2);
                handLandmarker = null;
            }
        }
    }

    private void initHandLandmarkerWith(com.google.mediapipe.tasks.core.Delegate delegate) {
        BaseOptions baseOptions = BaseOptions.builder()
                .setModelAssetPath("hand_landmarker.task")
                .setDelegate(delegate)
                .build();
        HandLandmarker.HandLandmarkerOptions options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.VIDEO)
                .setNumHands(2)
                // 稍低的阈值 + 帧间跟踪，在暗光/远距离/背景杂乱时更容易持续锁住手
                .setMinHandDetectionConfidence(0.40f)
                .setMinHandPresenceConfidence(0.40f)
                .setMinTrackingConfidence(0.40f)
                .build();
        HandLandmarker lm = HandLandmarker.createFromOptions(this, options);
        if (lm == null) {
            throw new IllegalStateException("createFromOptions returned null");
        }
        handLandmarker = lm;
        lastDetectTs = 0L;
    }

    private void startCamera() {
        if (cameraOpening || cameraProvider == null && cameraStarted) {
            return;
        }
        if (cameraOccupied) {
            return; // 前置摄像头正被其它应用占用，等释放回调再恢复
        }
        cameraOpening = true;
        cameraOpeningSince = SystemClock.uptimeMillis();
        final ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            if (!isRunning) {
                cameraOpening = false;
                return;
            }
            try {
                cameraProvider = future.get();
                ResolutionSelector resolutionSelector = new ResolutionSelector.Builder()
                        .setResolutionStrategy(new ResolutionStrategy(
                                new android.util.Size(640, 480),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build();
                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setResolutionSelector(resolutionSelector)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageRotationEnabled(true)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                        .build();
                analysis.setAnalyzer(analysisExecutor, this::analyze);
                cameraProvider.unbindAll();
                Camera camera = cameraProvider.bindToLifecycle(
                        this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis);
                setupLowLightControl(camera);
                cameraStarted = true;
                cameraOpening = false;
                prevFrameTsNs = 0L;
                lastBindTime = SystemClock.uptimeMillis();
                lastProcessedTime = lastBindTime;
                Log.i(TAG, "Front camera bound (attempt ok)");
            } catch (Exception e) {
                cameraOpening = false;
                cameraStarted = false;
                cameraOpeningSince = 0L;
                Log.e(TAG, "start camera failed, retry in 1.5s", e);
                if (isRunning && !cameraOccupied) {
                    mainHandler.postDelayed(this::startCamera, 1500L);
                }
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void restartCamera() {
        if (cameraOpening) {
            return;
        }
        selfRebindTime = SystemClock.uptimeMillis();
        cameraStarted = false;
        try {
            if (cameraProvider != null) {
                cameraProvider.unbindAll();
            }
        } catch (Exception e) {
            Log.w(TAG, "unbindAll failed", e);
        }
        startCamera();
    }

    // ------------------------------------------------------------------ 弱光增强

    /** 读取摄像头支持的曝光补偿范围，并接管自动曝光补偿调节。 */
    private void setupLowLightControl(Camera camera) {
        try {
            cameraControl = camera.getCameraControl();
            ExposureState state = camera.getCameraInfo().getExposureState();
            exposureSupported = state.isExposureCompensationSupported();
            if (exposureSupported) {
                expMin = state.getExposureCompensationRange().getLower();
                expMax = state.getExposureCompensationRange().getUpper();
                Log.i(TAG, "Exposure compensation supported: [" + expMin + ", " + expMax + "]");
            }
            currentExposureTarget = Integer.MIN_VALUE;
        } catch (Exception e) {
            cameraControl = null;
            exposureSupported = false;
            Log.w(TAG, "exposure control unavailable", e);
        }
    }

    /**
     * 抽样统计 Y 平面亮度直方图，返回 {平均亮度, 2% 分位, 98% 分位}。
     */
    private float[] sampleLumaStats(ImageProxy image) {
        try {
            ImageProxy.PlaneProxy yP = image.getPlanes()[0];
            ByteBuffer yB = yP.getBuffer();
            int w = image.getWidth();
            int h = image.getHeight();
            int rowStride = yP.getRowStride();
            int pixStride = yP.getPixelStride();
            for (int i = 0; i < 256; i++) {
                histBuf[i] = 0;
            }
            long sum = 0;
            int count = 0;
            for (int row = 0; row < h; row += 4) {
                int off = row * rowStride;
                for (int col = 0; col < w; col += 4) {
                    int y = yB.get(off + col * pixStride) & 0xFF;
                    histBuf[y]++;
                    sum += y;
                    count++;
                }
            }
            if (count == 0) {
                return new float[]{128f, 0f, 255f};
            }
            float mean = sum / (float) count;
            int lowTarget = Math.max(1, (int) (count * 0.02f));
            int highTarget = Math.max(1, (int) (count * 0.02f));
            int acc = 0;
            int p2 = 0;
            for (int i = 0; i < 256; i++) {
                acc += histBuf[i];
                if (acc >= lowTarget) {
                    p2 = i;
                    break;
                }
            }
            acc = 0;
            int p98 = 255;
            for (int i = 255; i >= 0; i--) {
                acc += histBuf[i];
                if (acc >= highTarget) {
                    p98 = i;
                    break;
                }
            }
            return new float[]{mean, p2, p98};
        } catch (Exception e) {
            return new float[]{128f, 0f, 255f};
        }
    }

    /**
     * 弱光自适应：
     *  1) 对送给 MediaPipe 的帧做“自动色阶 + 亮度增益”（最高 3 倍，带 Gamma 提亮暗部），
     *     相当于软件夜视，直方图拉伸后手部轮廓更清晰；
     *  2) 环境偏暗时逐级调高摄像头硬件曝光补偿，变亮后自动回落，避免过曝。
     */
    private void updateLowLight(float meanY, float p2, float p98, long now) {
        // ---- 1) 自动色阶 + 增益 LUT ----
        float span = Math.max(p98 - p2, 20f);
        float desiredGain = 235f / span;
        if (desiredGain < 1.0f) desiredGain = 1.0f;
        if (desiredGain > 3.0f) desiredGain = 3.0f;
        float desiredOffset = -p2 * desiredGain;
        // 平滑过渡，避免画面亮度一帧一跳
        lutGain += (desiredGain - lutGain) * 0.25f;
        lutOffset += (desiredOffset - lutOffset) * 0.25f;
        rebuildLut(lutGain, lutOffset);

        // ---- 2) 摄像头曝光补偿 ----
        if (cameraControl == null || !exposureSupported) {
            return;
        }
        int target;
        int spanExp = expMax - expMin;
        if (meanY < 42f) {
            target = expMax;
        } else if (meanY < 62f) {
            target = expMin + Math.round(spanExp * 0.78f);
        } else if (meanY < 82f) {
            target = expMin + Math.round(spanExp * 0.50f);
        } else if (meanY < 100f) {
            target = expMin + Math.round(spanExp * 0.25f);
        } else {
            target = 0;
        }
        target = Math.max(expMin, Math.min(expMax, target));
        if (target != currentExposureTarget && now - lastExposureAdjustTime > 650L) {
            currentExposureTarget = target;
            lastExposureAdjustTime = now;
            try {
                cameraControl.setExposureCompensationIndex(target);
                Log.d(TAG, "exposure compensation -> " + target + " (meanY=" + meanY + ")");
            } catch (Exception e) {
                Log.w(TAG, "setExposureCompensationIndex failed", e);
            }
        }
    }

    private void rebuildLut(float gain, float offset) {
        for (int i = 0; i < 256; i++) {
            float v = i * gain + offset;
            if (v < 0f) v = 0f;
            if (v > 255f) v = 255f;
            // 暗光时加入轻微 gamma 提亮暗部细节（约 1/1.12）
            if (gain > 1.35f) {
                v = 255f * (float) Math.pow(v / 255f, 0.89f);
            }
            lumaLut[i] = Math.round(v);
        }
    }

    // ------------------------------------------------------------------ 图像分析线程

    private volatile boolean loggedFrameDims = false;

    private void analyze(@NonNull ImageProxy image) {
        HandLandmarker landmarker = handLandmarker;
        long now = SystemClock.uptimeMillis();
        try {
            if (landmarker == null) {
                return;
            }
            float[] stats = sampleLumaStats(image);
            lastMeanY = stats[0];
            updateLowLight(stats[0], stats[1], stats[2], now);
            if (simActive) {
                // 自检仿真期间由 SimDriver 直接喂合成手部关键点，真实画面不参与识别
                return;
            }
            if (cameraOccupied) {
                // 画面已经在流动 = 相机实际可用：以真实画面为准解除“被占用”状态（部分机型不回调 onCameraAvailable）
                cameraOccupied = false;
                Diag.log(this, "CAM frames flowing, clear occupied");
            }
            // 每帧喂入手机运动状态（陀螺仪角速度 + 线性加速度），引擎据此在手机晃动时稳住光标、抑制误点击
            engine.setDeviceMotion(lastGyroSpeed, lastLinAccel, now);

            long t0 = System.nanoTime();
            Bitmap bmp = yuvToBitmap(image);
            long t1 = System.nanoTime();
            if (bmp == null) {
                engine.onNoHand(now);
                return;
            }
            engine.setImageSize(bmp.getWidth(), bmp.getHeight());
            if (!loggedFrameDims) {
                loggedFrameDims = true;
                Diag.log(this, "FRAME dims=" + bmp.getWidth() + "x" + bmp.getHeight());
            }
            if (!focalResolved) {
                focalResolved = true;
                int bw = bmp.getWidth();
                float fpx = (focalMm > 0f && sensorShortMm > 0f)
                        ? (bw * focalMm / sensorShortMm)
                        : (bw * GestureEngine.DEFAULT_FOCAL_RATIO);
                fpx = Math.max(bw * 0.45f, Math.min(bw * 2.2f, fpx));
                engine.setCameraFocal(fpx);
                Diag.log(this, String.format(Locale.US, "CAM focalPx=%.1f f=%.2fmm sensorShort=%.2fmm gyro=%s",
                        fpx, focalMm, sensorShortMm, gyroAvailable));
            }
            // 陀螺仪旋转补偿：手机转动时指尖在画面里的整体漂移会被扣掉
            applyFrameRotation(image);
            MPImage mpImage = new BitmapImageBuilder(bmp).build();
            HandLandmarkerResult result;
            long ts = Math.max(now, lastDetectTs + 1);
            lastDetectTs = ts;
            try {
                result = landmarker.detectForVideo(mpImage, ts);
            } finally {
                mpImage.close();
            }
            long t2 = System.nanoTime();
            perfFrames++;
            perfConvertNs += (t1 - t0);
            perfDetectNs += (t2 - t1);
            if (perfWinStart == 0L) {
                perfWinStart = now;
            } else if (now - perfWinStart >= 3000L) {
                float sec = (now - perfWinStart) / 1000f;
                String line = String.format(java.util.Locale.US,
                        "camera frames=%d fps=%.1f convert=%.1fms detect=%.1fms total=%.1fms",
                        perfFrames, perfFrames / sec,
                        perfConvertNs / 1e6 / perfFrames,
                        perfDetectNs / 1e6 / perfFrames,
                        (perfConvertNs + perfDetectNs) / 1e6 / perfFrames);
                Log.i("AirCursor-Perf", line);
                Diag.log(this, "PERF " + line);
                perfWinStart = now;
                perfFrames = 0;
                perfConvertNs = 0L;
                perfDetectNs = 0L;
            }

            int handCount = 0;
            if (result != null && result.landmarks() != null) {
                List<List<NormalizedLandmark>> hands = result.landmarks();
                int n = Math.min(2, hands.size());
                for (int h = 0; h < n; h++) {
                    List<NormalizedLandmark> lms = hands.get(h);
                    if (lms == null || lms.size() < 21) {
                        continue;
                    }
                    for (int i = 0; i < 21; i++) {
                        NormalizedLandmark lm = lms.get(i);
                        handX[handCount][i] = lm.x();
                        handY[handCount][i] = lm.y();
                    }
                    handCount++;
                }
            }
            if (handCount == 0) {
                engine.onNoHand(now);
            } else {
                engine.onHands(handX, handY, handCount, now);
            }
            boolean mv = engine.isDeviceMoving();
            if (mv != lastLoggedMoving) {
                lastLoggedMoving = mv;
                Diag.log(this, String.format(Locale.US, "MOTION moving=%s gyro=%.2f acc=%.2f",
                        mv, lastGyroSpeed, lastLinAccel));
            }
            boolean sk = engine.isDeviceShaking();
            if (sk != lastLoggedShaking) {
                lastLoggedShaking = sk;
                Diag.log(this, String.format(Locale.US, "SHAKE on=%s gyro=%.2f acc=%.2f",
                        sk, lastGyroSpeed, lastLinAccel));
            }
        } catch (Throwable t) {
            Log.w(TAG, "analyze frame error", t);
        } finally {
            // 自检仿真时也刷新提示气泡，方便验证“太远 / 太近 / 没检测到手”等提示文案
            refreshHint(now);
            lastProcessedTime = SystemClock.uptimeMillis();
            image.close();
        }
    }

    /**
     * 识别不到 / 识别困难时，在屏幕上弹一条提示说明原因。
     * 判断顺序：相机没画面 > 看不到手 > 太远 > 太近/出画 > 手指姿势不清 > 光线太暗。
     */
    private void refreshHint(long now) {
        try {
            refreshHintInner(now);
        } catch (Throwable t) {
            Log.w(TAG, "refreshHint error", t);
        }
    }

    private void refreshHintInner(long now) {
        CursorView view = cursorView;
        if (view == null) {
            return;
        }
        String hint = null;
        if (cameraOccupied) {
            hint = "相机正被其他应用占用（如相机 / 扫码 / 视频通话），隔空操控已暂停；退出该应用后自动恢复";
        } else if (now - lastProcessedTime > 1600L) {
            hint = "相机没有画面：可能正被相机 / 扫码 / 视频通话占用；退出该应用后会自动恢复";
        }
        if (hint == null) {
            switch (engine.getStatus()) {
                case GestureEngine.STATUS_TOO_FAR:
                    hint = "手离得太远了：请靠近前置摄像头，约 40~60 厘米，让手掌占画面高度的 1/4 以上";
                    break;
                case GestureEngine.STATUS_TOO_CLOSE:
                    hint = "手离得太近或太靠边：请把手往后挪一点，让整只手（含手腕）完整进画面";
                    break;
                case GestureEngine.STATUS_POSE_UNCLEAR:
                    hint = "看不清手指：请只伸出食指当光标，其余手指自然弯起（别同时伸多指）";
                    break;
                case GestureEngine.STATUS_NO_HAND:
                    hint = "没有检测到手：请把手放进画面中央，距离约 40~70 厘米，手心朝屏幕";
                    break;
                default:
                    break;
            }
        }
        if (hint == null && lastMeanY < 46f) {
            hint = "光线太暗：已自动提亮画面，若仍飘忽请开灯或面向光源";
        }
        if (hint == null && lastMeanY > 238f && engine.getStatus() != GestureEngine.STATUS_OK) {
            hint = "画面过曝：手指轮廓看不清，请避开强光直射镜头";
        }
        if (hint == null ? currentHint == null : hint.equals(currentHint)) {
            return;
        }
        currentHint = hint;
        view.setHint(hint);
        Diag.log(this, "HINT " + (hint == null ? "(clear)" : hint));
    }

    /** YUV_420_888 -> ARGB_8888 Bitmap（CameraX 已把画面旋转到竖屏正向），并套用弱光增强 LUT。 */
    private Bitmap yuvToBitmap(ImageProxy image) {
        int w = image.getWidth();
        int h = image.getHeight();
        if (w <= 0 || h <= 0) {
            return null;
        }
        ImageProxy.PlaneProxy[] planes = image.getPlanes();
        if (planes == null || planes.length < 3) {
            return null;
        }
        ByteBuffer yB = planes[0].getBuffer();
        ByteBuffer uB = planes[1].getBuffer();
        ByteBuffer vB = planes[2].getBuffer();
        int yRow = planes[0].getRowStride();
        int yPix = planes[0].getPixelStride();
        int uRow = planes[1].getRowStride();
        int uPix = planes[1].getPixelStride();
        int vRow = planes[2].getRowStride();
        int vPix = planes[2].getPixelStride();

        // 整块拷进 byte[]（一次 native memcpy），后续用数组下标访问，比逐像素 ByteBuffer.get 快很多
        int halfW = (w + 1) >> 1;
        yB.position(0);
        uB.position(0);
        vB.position(0);
        int yLen = yB.remaining();
        int uLen = uB.remaining();
        int vLen = vB.remaining();
        if (yLen <= (h - 1) * yRow + (w - 1) * yPix) return null;
        if (uLen <= ((h - 1) >> 1) * uRow + (halfW - 1) * uPix) return null;
        if (vLen <= ((h - 1) >> 1) * vRow + (halfW - 1) * vPix) return null;
        if (yCopy == null || yCopy.length < yLen) yCopy = new byte[yLen];
        if (uCopy == null || uCopy.length < uLen) uCopy = new byte[uLen];
        if (vCopy == null || vCopy.length < vLen) vCopy = new byte[vLen];
        yB.get(yCopy, 0, yLen);
        uB.get(uCopy, 0, uLen);
        vB.get(vCopy, 0, vLen);

        if (argbBuf == null || bufW != w || bufH != h) {
            argbBuf = new int[w * h];
            bufW = w;
            bufH = h;
        }
        if (cR == null || cR.length < halfW) {
            cR = new int[halfW];
            cG = new int[halfW];
            cB = new int[halfW];
        }
        final int[] lut = lumaLut;
        final int[] cR = this.cR, cG = this.cG, cB = this.cB;
        final byte[] yA = yCopy, uA = uCopy, vA = vCopy;
        final int[] dst = argbBuf;
        int idx = 0;
        for (int row = 0; row < h; row++) {
            int yOff = row * yRow;
            // 每两行共用同一行色度：先把这一行色度换算成 R/G/B 增量（200~300 个点），逐像素只做加法 + 限幅
            if ((row & 1) == 0) {
                int cRow = row >> 1;
                int uOff = cRow * uRow;
                int vOff = cRow * vRow;
                for (int k = 0; k < halfW; k++) {
                    int u = (uA[uOff + k * uPix] & 0xFF) - 128;
                    int v = (vA[vOff + k * vPix] & 0xFF) - 128;
                    cR[k] = (91881 * v) >> 16;
                    cG[k] = -((22554 * u + 46802 * v) >> 16);
                    cB[k] = (116130 * u) >> 16;
                }
            }
            for (int col = 0; col < w; col++) {
                int y = lut[yA[yOff + col * yPix] & 0xFF];
                int k = col >> 1;
                int r = y + cR[k];
                int g = y + cG[k];
                int b = y + cB[k];
                if (r < 0) r = 0; else if (r > 255) r = 255;
                if (g < 0) g = 0; else if (g > 255) g = 255;
                if (b < 0) b = 0; else if (b > 255) b = 255;
                dst[idx++] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        // 重要：绝对不要复用同一张 Bitmap 交给 MediaPipe。
        // MediaPipe 的 BitmapImageContainer 在释放时会调用 bitmap.recycle()（可能异步发生），
        // 复用会导致“上一帧的 MediaPipe 还持有指针、这一帧已被回收”，原生层
        // nativeCreateRgbaImage 空指针崩溃（SIGSEGV）。每帧新建一张交给它回收，
        // 我们这边只复用 int[] 中间缓冲，内存开销可接受。
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(argbBuf, 0, w, 0, 0, w, h);
        return out;
    }

    // ------------------------------------------------------------------ GestureEngine.Listener（分析线程回调 -> 主线程执行）

    private void post(Runnable r) {
        mainHandler.post(r);
    }

    @Override
    public void onCursorMove(final float x, final float y) {
        final boolean isSnapped = engine != null && engine.isSnapped();
        post(() -> {
            if (overlayAdded && cursorView != null) {
                cursorView.setSnapped(isSnapped);
                cursorView.setTarget(x, y);
            }
        });
    }

    @Override
    public void onCursorHide() {
        post(() -> {
            if (overlayAdded && cursorView != null) {
                cursorView.setSnapped(false);
                cursorView.hideCursor();
            }
        });
    }

    @Override
    public void onModeChanged(final int mode) {
        Log.i("AirCursor-Events", "mode=" + mode + (simActive ? " (sim)" : ""));
        Diag.log(this, "EVENT mode=" + mode + (simActive ? " (sim)" : ""));
        post(() -> {
            if (cursorView != null) {
                cursorView.setSnapped(false);
                cursorView.setMode(mode);
                cursorView.setBackHome(engine.isBackHomeZone());
            }
        });
    }

    @Override
    public void onClick(final float x, final float y) {
        Log.i("AirCursor-Events", "CLICK " + Math.round(x) + "," + Math.round(y) + (simActive ? " (sim)" : ""));
        Diag.log(this, "EVENT CLICK " + Math.round(x) + "," + Math.round(y) + (simActive ? " (sim)" : ""));
        post(() -> {
            if (cursorView != null) {
                cursorView.pulse();
            }
            AirAccessibilityService.click(x, y);
        });
    }

    @Override
    public void onSwipe(final float x1, final float y1, final float x2, final float y2,
                        final int durationMs) {
        Log.i("AirCursor-Events", "SWIPE " + Math.round(x1) + "," + Math.round(y1) + " -> "
                + Math.round(x2) + "," + Math.round(y2) + " " + durationMs + "ms" + (simActive ? " (sim)" : ""));
        Diag.log(this, "EVENT SWIPE " + Math.round(x1) + "," + Math.round(y1) + " -> "
                + Math.round(x2) + "," + Math.round(y2) + " " + durationMs + "ms" + (simActive ? " (sim)" : ""));
        post(() -> {
            if (cursorView != null) {
                cursorView.pulse();
            }
            AirAccessibilityService.swipe(x1, y1, x2, y2, durationMs);
        });
    }

    @Override
    public void onBack() {
        Log.i("AirCursor-Events", "BACK" + (simActive ? " (sim)" : ""));
        Diag.log(this, "EVENT BACK" + (simActive ? " (sim)" : ""));
        post(() -> {
            if (cursorView != null) {
                cursorView.pulse();
            }
            AirAccessibilityService.back();
        });
    }

    @Override
    public void onHome() {
        Log.i("AirCursor-Events", "HOME" + (simActive ? " (sim)" : ""));
        Diag.log(this, "EVENT HOME" + (simActive ? " (sim)" : ""));
        post(() -> {
            if (cursorView != null) {
                cursorView.pulse();
            }
            AirAccessibilityService.home();
        });
    }
}