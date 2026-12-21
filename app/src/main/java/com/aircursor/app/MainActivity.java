package com.aircursor.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 主界面：权限引导（相机 / 悬浮窗 / 无障碍 / 通知）、启动服务、手势说明。
 */
public class MainActivity extends Activity {

    private static final int REQ_CAMERA = 101;
    private static final int REQ_NOTIF = 102;

    private static final int C_BG = 0xFF0B111C;
    private static final int C_CARD = 0xFF141E2F;
    private static final int C_ACCENT = 0xFF38D6FF;
    private static final int C_TEXT = 0xFFF2F6FC;
    private static final int C_SUB = 0xFF8EA2BC;
    private static final int C_OK = 0xFF5BE28B;
    private static final int C_WARN = 0xFFFFB84D;

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private static class PermRow {
        TextView status;
        Button btn;
    }

    private PermRow camRow;
    private PermRow overlayRow;
    private PermRow accRow;
    private PermRow notifRow;
    private PermRow batteryRow;
    private Button startBtn;
    private TextView runStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(C_BG);
        getWindow().setNavigationBarColor(C_BG);
        // 上次启动崩溃时，先展示最小界面的崩溃现场（避免再次崩在复杂布局里看不到原因）
        final String crash = CrashLog.read(this);
        if (crash != null && crash.trim().length() > 0) {
            setContentView(buildCrashView(crash));
            return;
        }
        setContentView(buildContent());
    }

    /** 极简崩溃现场界面：可以直接复制/分享给开发者。 */
    private View buildCrashView(final String crash) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setPadding(dp(18), dp(28), dp(18), dp(18));

        root.addView(makeText("上次启动时崩溃了", 20, 0xFFFF7A7A, true));
        root.addView(makeText("下面是崩溃原因，复制或分享给我即可定位问题。", 13, C_SUB, false),
                lp(MATCH, WRAP, 8, 10));

        ScrollView sv = new ScrollView(this);
        TextView tv = makeText(crash, 11, C_TEXT, false);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        sv.addView(tv);
        GradientDrawable bg = roundRect(C_CARD, 14);
        sv.setBackground(bg);
        sv.setPadding(dp(12), dp(12), dp(12), dp(12));
        root.addView(sv, new LinearLayout.LayoutParams(MATCH, 0, 1f));

        Button copy = new Button(this);
        copy.setText("复制崩溃信息");
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("AirCursor crash", crash));
                Toast.makeText(MainActivity.this, "已复制，粘贴发给我即可", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(copy, lp(MATCH, WRAP, 14, 0));

        Button share = new Button(this);
        share.setText("分享崩溃信息");
        share.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_SUBJECT, "AirCursor 崩溃信息");
                i.putExtra(Intent.EXTRA_TEXT, crash);
                startActivity(Intent.createChooser(i, "分享崩溃信息"));
            }
        });
        root.addView(share, lp(MATCH, WRAP, 8, 0));

        Button retry = new Button(this);
        retry.setText("清除并重新启动");
        retry.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CrashLog.clear(MainActivity.this);
                recreate();
            }
        });
        root.addView(retry, lp(MATCH, WRAP, 8, 0));
        return root;
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    // ------------------------------------------------------------------ 界面构建

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private TextView makeText(String s, float sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (bold) {
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        }
        tv.setLineSpacing(0f, 1.15f);
        return tv;
    }

    private GradientDrawable roundRect(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable gradientRect(int startColor, int endColor, float radiusDp) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{startColor, endColor});
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private LinearLayout.LayoutParams lp(int w, int h, float topDp, float bottomDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = dp(topDp);
        p.bottomMargin = dp(bottomDp);
        return p;
    }

    private TextView addSection(LinearLayout root, String title) {
        TextView tv = makeText(title, 15, C_ACCENT, true);
        root.addView(tv, lp(MATCH, WRAP, 26, 10));
        return tv;
    }

    private View buildContent() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(C_BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(30), dp(20), dp(40));
        sv.addView(root, new ScrollView.LayoutParams(MATCH, WRAP));

        // ---------- 标题 ----------
        TextView title = makeText("隔空光标", 30, C_TEXT, true);
        root.addView(title);
        TextView subtitle = makeText("AirCursor · 用前置摄像头隔空操控手机，全程不碰屏幕", 13, C_SUB, false);
        root.addView(subtitle, lp(MATCH, WRAP, 6, 0));
        TextView author = makeText("开发者：麓藜", 12, C_SUB, false);
        root.addView(author, lp(MATCH, WRAP, 4, 0));

        // 上次运行出现过的异常（不致命），方便反馈问题
        final String lastError = CrashLog.readError(this);
        if (lastError != null && lastError.trim().length() > 0) {
            LinearLayout errCard = new LinearLayout(this);
            errCard.setOrientation(LinearLayout.VERTICAL);
            errCard.setBackground(roundRect(C_CARD, 14));
            errCard.setPadding(dp(14), dp(12), dp(14), dp(12));
            root.addView(errCard, lp(MATCH, WRAP, 14, 0));

            errCard.addView(makeText("上次运行出现异常（可复制反馈）", 13, 0xFFFFB84D, true));
            String first = lastError.split("\n")[0];
            if (first.length() > 60) {
                first = first.substring(0, 60) + "…";
            }
            errCard.addView(makeText(first, 11, C_SUB, false), lp(MATCH, WRAP, 6, 0));

            LinearLayout btns = new LinearLayout(this);
            btns.setOrientation(LinearLayout.HORIZONTAL);
            errCard.addView(btns, lp(MATCH, WRAP, 8, 0));

            Button copyErr = new Button(this);
            copyErr.setText("复制");
            copyErr.setAllCaps(false);
            copyErr.setTextSize(12);
            copyErr.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    android.content.ClipboardManager cm =
                            (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("AirCursor error", lastError));
                    Toast.makeText(MainActivity.this, "已复制，粘贴发给我即可", Toast.LENGTH_SHORT).show();
                }
            });
            btns.addView(copyErr, new LinearLayout.LayoutParams(WRAP, dp(36)));

            Button dismissErr = new Button(this);
            dismissErr.setText("忽略");
            dismissErr.setAllCaps(false);
            dismissErr.setTextSize(12);
            dismissErr.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    CrashLog.clearError(MainActivity.this);
                    recreate();
                }
            });
            btns.addView(dismissErr, new LinearLayout.LayoutParams(WRAP, dp(36)));
        }

        // ---------- 权限 ----------
        addSection(root, "① 开启必要权限");

        camRow = addPermRow(root, "相机权限", "用于前置摄像头识别手部动作");
        camRow.btn.setOnClickListener(v -> requestPermissions(
                new String[]{Manifest.permission.CAMERA}, REQ_CAMERA));

        overlayRow = addPermRow(root, "悬浮窗权限（显示在其他应用上层）", "用于显示跟随手指的悬浮光标");
        overlayRow.btn.setOnClickListener(v -> openOverlaySettings());

        accRow = addPermRow(root, "无障碍服务", "用于代替手指执行点击、滑动、返回与回主页");
        accRow.btn.setOnClickListener(v -> {
            Toast.makeText(this, "请在列表中找到「隔空光标」并开启", Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Exception e) {
                Toast.makeText(this, "请到系统设置 → 无障碍 中手动开启", Toast.LENGTH_LONG).show();
            }
        });

        notifRow = addPermRow(root, "通知权限（Android 13 及以上）", "用于显示服务运行中的常驻通知");
        notifRow.btn.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            }
        });

        batteryRow = addPermRow(root, "后台运行保护（关闭电池优化）", "防止切到桌面后系统限制相机与识别服务");
        batteryRow.btn.setOnClickListener(v -> requestIgnoreBatteryOptimization());

        // ---------- 启动 ----------
        addSection(root, "② 启动隔空操控");
        startBtn = new Button(this);
        startBtn.setAllCaps(false);
        startBtn.setTextSize(18);
        startBtn.setTypeface(Typeface.DEFAULT_BOLD);
        startBtn.setStateListAnimator(null);
        root.addView(startBtn, lp(MATCH, dp(58), 2, 0));
        startBtn.setOnClickListener(v -> onStartStopClicked());

        runStatus = makeText("当前状态：未运行", 13, C_SUB, false);
        runStatus.setGravity(Gravity.CENTER);
        root.addView(runStatus, lp(MATCH, WRAP, 10, 0));

        // ---------- 手势说明 ----------
        addSection(root, "③ 隔空手势说明");
        LinearLayout guide = new LinearLayout(this);
        guide.setOrientation(LinearLayout.VERTICAL);
        guide.setBackground(roundRect(C_CARD, 18));
        guide.setPadding(dp(16), dp(6), dp(16), dp(6));
        root.addView(guide, lp(MATCH, WRAP, 0, 0));

        addGuideRow(guide, "☝", "单指 · 唤出光标",
                "只伸出食指（其余手指弯曲），保持约 0.1 秒，光标出现在食指尖位置并跟随移动。手停住时光标会自动稳住，不抖。");
        addGuideRow(guide, "🧲", "桌面 · 图标磁吸",
                "在手机桌面上移动光标时，只要靠近任意 App 图标，光标就会被平滑吸到图标中心——离中心越近吸得越紧，精确停在图标正中；吸住时光标外会多出一圈「锁定环 + 四个刻度」。此时捏合点击一定落在图标中心，大幅降低点偏的概率。只在系统桌面生效，进入其它应用自动关闭。");
        addGuideRow(guide, "🤏", "拇指 + 食指捏合 · 点击",
                "这是唯一的点击方式。光标对准目标并停稳约 0.2 秒，再让拇指尖与食指尖真正接触（像捏起一颗小豆子），保持约 0.1 秒后松开，即完成一次点击。捏合过程中光标会冻结在瞄准位置，所以不会点偏。");
        addGuideRow(guide, "✌", "双指 · 滑动屏幕",
                "食指与中指同时伸出，光标变橙色并画出屏幕四条边的滑动区：上 / 下两条边用来上下滑动，左 / 右两条边用来左右滑动。手从滑动区内起手、沿该边方向移动，页面才跟着滑；在屏幕中部挥动手不会翻页。双指在底部区域滑动时不会被误判成三指回主页。");
        addGuideRow(guide, "🤟", "三指下滑 · 返回",
                "三根手指同时伸出后快速向下移动（超过屏幕高度约 18%），触发一次返回；慢慢往下漂不会误触，返回只触发一次。");
        addGuideRow(guide, "🏠", "三指底部上滑 · 回主页",
                "三根手指在屏幕底部区域内（底部约 18% 高度，即底部滑动区；光标上方标签变为「↑ 上滑回主页」）起手，快速向上移动超过屏幕高度约 18%，直接回到桌面主页。在屏幕中部三指上滑、或在底部区域横向 / 向下移动都不会触发；慢慢漂移、一次手势只触发一次。");
        addGuideRow(guide, "✊", "握拳 / 移开手 · 收起光标",
                "四指弯曲成拳（保持约 0.2 秒）或直接把手移出画面，光标自动隐藏；再伸出食指即可重新唤出。握拳不会被当成捏合，不会误点。");

        // ---------- 使用提示 ----------
        addSection(root, "使用提示");
        LinearLayout tips = new LinearLayout(this);
        tips.setOrientation(LinearLayout.VERTICAL);
        tips.setBackground(roundRect(0xFF101A2A, 16));
        tips.setPadding(dp(16), dp(14), dp(16), dp(14));
        root.addView(tips, lp(MATCH, WRAP, 0, 0));

        addTipHead(tips, "识别环境");
        addTip(tips, "手掌正面朝向手机前置摄像头，距离约 40–70 cm 最佳；光线充足、背景简洁（别正对强光或杂乱背景）时最稳。");
        addTip(tips, "光线不足会自动补偿：实时分析画面亮度做自动色阶拉伸，暗部最多提亮 3 倍，同时逐级调高摄像头曝光；环境变亮后自动回落，不会过曝。补偿后画面会变亮变糙，属于正常现象。");
        addTip(tips, "灵敏度补偿：只有摄像头画面中间 72% 的区域被映射到整块屏幕（等效放大约 1.4 倍），所以食指不必伸到画面边缘，也能把光标送到屏幕四角；手再往外移，光标会贴住屏幕边缘等待。");
        addTip(tips, "桌面图标磁吸：在手机桌面上，光标进入某个 App 图标周围约 1/7 屏宽的范围后立即被吸住，并平滑收拢、最终精确停在图标正中心；吸住后只要手指还在约 1/5 屏宽的范围内，轻微晃动光标都稳稳钉在图标中心不离开，此时光标外多一圈锁定环，点击一定落在图标正中心。要移开超过约 1/5 屏宽才会脱开，不会在图标边缘反复抖动。手机拿在手里轻度移动 / 转动时磁吸照常生效。仅在系统桌面生效：程序只会在桌面读取图标位置，进入任何其它应用都会立即关闭磁吸、不读取界面内容。");
        addTip(tips, "支持两只手同时出现在画面里：程序会锁定正在伸出 1~3 根手指的「操控手」（按手腕位置锁定同一只手），另一只手握着手机或放在画面边缘都不影响光标；操控手偶尔一两帧没识别到时，光标会原地等它回来，不会跳到另一只手上。");
        addTip(tips, "手机和手同时在动也能用：内置陀螺仪旋转补偿，手机转动时指尖在画面里的整体漂移会被自动扣掉，光标仍贴在指尖上不乱飞；同时做了单帧位移限速，偶发跳点只会平滑滑过去。手机明显晃动时程序会临时加强滤波、暂停冻结与点击判定（防止运动模糊导致误触 / 误冻结），停稳约 0.2 秒后自动恢复。");

        addTipHead(tips, "点击要点");
        addTip(tips, "顺序是「先瞄准、再捏合」：光标停稳约 0.2 秒后再捏，比边移边捏成功率高得多。");
        addTip(tips, "捏合必须是拇指尖与食指尖真正接触；只是拇指靠近食指根部、或握拳，都不会触发点击。");
        addTip(tips, "点击生效时，光标处会闪一圈涟漪。看到涟漪说明手势已被识别，如果目标应用仍没反应，问题在无障碍服务（见下方排查）。");
        addTip(tips, "两次点击之间有 650ms 冷却，连点会慢半拍，属正常防误触设计。");
        addTip(tips, "点完一次后，只要把拇指和食指自然分开一点（离开捏合状态）就能再次点击，不需要刻意张得很大；一直捏着不松不会连点。");

        addTipHead(tips, "滑动要点");
        addTip(tips, "只有在屏幕四条边的滑动区起手才算滑动，双指模式下会用橙色虚线把区域画出来，光标所在的那条边会亮起。上 / 下边对应上下滑动，左 / 右边对应左右滑动。");
        addTip(tips, "底部区域同时有两个含义：双指在里面上下移动 = 页面上下滚动；三指在里面向上滑 = 回主页。三指模式下光标旁会显示「↓ 下滑返回」或「↑ 上滑回主页」标签，滑之前心里有数。");
        addTip(tips, "双指与三指严格区分：无名指 / 小指必须明显伸直、指节也是直的才算进三指；双指滑动刚派发后约 0.38 秒内不会切到三指模式，所以双指在底部区域滑动时，无名指偶尔抖一下也不会再被误判成「回主页」。");
        addTip(tips, "滑完一次后，程序会锁住滑动约 0.42 秒，并要求手先停稳约 0.26 秒，才会接受下一次滑动——这样手指收回时不会把页面又翻回去。连续翻页请按「滑一下 → 停一下」的节奏。");
        addTip(tips, "若当前页面本身不支持滑动（比如桌面），双指滑动不会产生副作用。");

        addTipHead(tips, "识别不到 / 光标卡住怎么查");
        addTip(tips, "识别不到时屏幕下方会自动弹出提示，写清原因：离太远、离太近/手出画、姿势看不清、光线太暗、相机没画面。按提示调整即可，恢复正常后提示自动消失。");
        addTip(tips, "切到桌面或别的应用后识别不到：① 先确认上方「后台运行保护」已打开（关闭电池优化）；② 系统设置 → 应用管理 → 隔空光标，把耗电策略设为「无限制」，并允许「自启动 / 后台运行」；③ 小米、华为、OPPO、vivo 等机型在最近任务里下拉锁定本应用。");
        addTip(tips, "光标突然不动：多半是手离开了画面或离得太远（伸太远会因手太小被忽略）。把手放回画面中部、靠近一些即可恢复；程序还带摄像头看门狗，连续 3 秒收不到画面会自动重启前置相机。");
        addTip(tips, "点击 / 滑动都没反应：系统可能清理了无障碍服务，请到 系统设置 → 无障碍，确认「隔空光标 · 手势操控服务」仍处于开启状态（部分机型锁屏或重启后需要重新打开）。");
        addTip(tips, "相机被其他应用占用（视频通话、扫码等）时本应用拿不到画面，请先关闭那些应用。");

        addTipHead(tips, "内置防误触一览");
        addTip(tips, "手势需连续多帧一致才生效（单指 3 帧、双指 4 帧、三指 6 帧；从双指切到三指需连续 6 帧，且双指刚滑动后的 0.38 秒内不切换），切换手势后有约 0.3 秒缓冲期；点击要求手停稳约 0.12 秒并有 650ms 冷却；捏合即将接触时冻结光标，点击落在瞄准位置；滑动限定在四条边滑动区并带间隔锁；返回与回主页都要求 1 秒内滑够 18% 屏高且只触发一次——三指是否从底部区域起手决定是「回主页」还是「返回」，两者不会混；手机明显晃动期间才加强滤波、不冻结、不点击、不滑动并限速，拿在手里的轻度移动照常可用；摄像头被其它应用（如系统相机）占用时自动暂停并在屏幕提示原因，退出后自动恢复；同一时刻只跟随同一只操控手（按手腕位置锁定），短时丢帧不会换手乱飞；点击坐标自动避开状态栏与导航条；在系统桌面上光标靠近 App 图标时直接吸附并停在图标正中心（带滞回与锁定环反馈，点击一定落在图标正中，离开桌面自动关闭）；熄屏时自动清空所有手势状态，亮屏后重新开始。");

        // ---------- 关于 ----------
        addSection(root, "关于");
        LinearLayout about = new LinearLayout(this);
        about.setOrientation(LinearLayout.VERTICAL);
        about.setGravity(Gravity.CENTER_HORIZONTAL);
        about.setBackground(roundRect(C_CARD, 16));
        about.setPadding(dp(16), dp(14), dp(16), dp(14));
        root.addView(about, lp(MATCH, WRAP, 0, 0));

        TextView aboutName = makeText("隔空光标 · AirCursor", 15, C_TEXT, true);
        aboutName.setGravity(Gravity.CENTER);
        about.addView(aboutName, lp(MATCH, WRAP, 0, 0));

        TextView aboutVer = makeText("版本 v" + appVersionName(), 12, C_SUB, false);
        aboutVer.setGravity(Gravity.CENTER);
        about.addView(aboutVer, lp(MATCH, WRAP, 4, 0));

        TextView aboutDev = makeText("开发者：麓藜", 14, C_ACCENT, true);
        aboutDev.setGravity(Gravity.CENTER);
        about.addView(aboutDev, lp(MATCH, WRAP, 10, 0));

        TextView aboutDesc = makeText("本应用由麓藜独立设计与开发：前置摄像头隔空手势识别、悬浮光标、边缘滑动区与防误触逻辑均为原创实现。", 12, C_SUB, false);
        aboutDesc.setGravity(Gravity.CENTER);
        about.addView(aboutDesc, lp(MATCH, WRAP, 8, 0));

        TextView copyright = makeText("© 2026 麓藜 · 以 MIT 协议开源", 11, C_SUB, false);
        copyright.setGravity(Gravity.CENTER);
        root.addView(copyright, lp(MATCH, WRAP, 14, 0));

        return sv;
    }

    private String appVersionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private PermRow addPermRow(LinearLayout root, String title, String desc) {
        PermRow row = new PermRow();

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(roundRect(C_CARD, 16));
        card.setPadding(dp(16), dp(13), dp(12), dp(13));
        root.addView(card, lp(MATCH, WRAP, 0, 10));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        card.addView(left, new LinearLayout.LayoutParams(0, WRAP, 1f));

        left.addView(makeText(title, 15, C_TEXT, true));
        row.status = makeText(desc, 12, C_SUB, false);
        left.addView(row.status, lp(MATCH, WRAP, 3, 0));

        row.btn = new Button(this);
        row.btn.setAllCaps(false);
        row.btn.setTextSize(13);
        row.btn.setTypeface(Typeface.DEFAULT_BOLD);
        row.btn.setStateListAnimator(null);
        row.btn.setPadding(dp(14), 0, dp(14), 0);
        row.btn.setMinWidth(0);
        row.btn.setMinimumWidth(0);
        row.btn.setMinHeight(0);
        row.btn.setMinimumHeight(0);
        card.addView(row.btn, new LinearLayout.LayoutParams(WRAP, dp(38)));

        return row;
    }

    private void addGuideRow(LinearLayout parent, String icon, String name, String desc) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(11), 0, dp(11));
        parent.addView(row);

        TextView ic = makeText(icon, 22, C_ACCENT, false);
        ic.setGravity(Gravity.CENTER);
        row.addView(ic, new LinearLayout.LayoutParams(dp(42), WRAP));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        row.addView(texts, new LinearLayout.LayoutParams(0, WRAP, 1f));
        texts.addView(makeText(name, 15, C_TEXT, true));
        texts.addView(makeText(desc, 12.5f, C_SUB, false), lp(MATCH, WRAP, 2, 0));
    }

    private void addTipHead(LinearLayout parent, String title) {
        TextView tv = makeText(title, 13, C_ACCENT, true);
        parent.addView(tv, lp(MATCH, WRAP, 14, 2));
    }

    private void addTip(LinearLayout parent, String text) {
        TextView tv = makeText("· " + text, 13, C_SUB, false);
        tv.setLineSpacing(0f, 1.25f);
        parent.addView(tv, lp(MATCH, WRAP, 0, 7));
    }

    // ------------------------------------------------------------------ 权限与状态

    private void openOverlaySettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
            } catch (Exception e2) {
                Toast.makeText(this, "请到系统设置中开启「显示在其他应用上层」", Toast.LENGTH_LONG).show();
            }
        }
    }

    private boolean isIgnoringBatteryOptimizations() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    private void requestIgnoreBatteryOptimization() {
        try {
            Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception e2) {
                Toast.makeText(this, "请到系统设置 → 电池 → 电池优化 中将本应用设为不优化", Toast.LENGTH_LONG).show();
            }
        }
    }

    private boolean isAccessibilityEnabled() {
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null) {
                String full = getPackageName() + "/" + AirAccessibilityService.class.getName();
                String shortName = getPackageName() + "/.AirAccessibilityService";
                for (String s : enabled.split(":")) {
                    if (s.equalsIgnoreCase(full) || s.equalsIgnoreCase(shortName)) {
                        return true;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return AirAccessibilityService.isReady();
    }

    private void refresh() {
        boolean cam = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        boolean overlay = Settings.canDrawOverlays(this);
        boolean acc = isAccessibilityEnabled();
        boolean notif = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        boolean battery = isIgnoringBatteryOptimizations();

        styleRow(camRow, cam, "已授权 · 相机可用", "未授权 · 点击右侧开启", "已授权", "开启");
        styleRow(overlayRow, overlay, "已授权 · 可显示悬浮光标", "未授权 · 点击右侧开启", "已授权", "开启");
        styleRow(accRow, acc, "已开启 · 点击 / 滑动 / 返回 / 回主页可用", "未开启 · 点击右侧去设置", "已开启", "去开启");
        styleRow(notifRow, notif, "已授权", "未授权 · 点击右侧开启", "已授权", "开启");
        styleRow(batteryRow, battery, "已关闭电池优化 · 后台更稳定", "建议关闭 · 点击右侧设置", "已完成", "去设置");

        boolean running = FloatingService.isRunning;
        if (running) {
            startBtn.setText("停止隔空服务");
            startBtn.setTextColor(Color.WHITE);
            startBtn.setBackground(roundRect(0xFF24344D, 29));
            runStatus.setText("当前状态：运行中 · 前置摄像头识别中，可切到桌面体验");
            runStatus.setTextColor(C_OK);
        } else {
            startBtn.setText("启动隔空光标");
            startBtn.setTextColor(0xFF04121C);
            startBtn.setBackground(gradientRect(C_ACCENT, 0xFF64E3FF, 29));
            runStatus.setText("当前状态：未运行");
            runStatus.setTextColor(C_SUB);
        }
    }

    private void styleRow(PermRow row, boolean ok, String okText, String noText, String okBtn, String noBtn) {
        if (row == null) {
            return;
        }
        if (ok) {
            row.status.setText(okText);
            row.status.setTextColor(C_OK);
            row.btn.setText(okBtn);
            row.btn.setTextColor(C_OK);
            row.btn.setBackground(roundRect(0xFF17362B, 19));
            row.btn.setEnabled(false);
            row.btn.setAlpha(0.95f);
        } else {
            row.status.setText(noText);
            row.status.setTextColor(C_WARN);
            row.btn.setText(noBtn);
            row.btn.setTextColor(0xFF04121C);
            row.btn.setBackground(roundRect(C_ACCENT, 19));
            row.btn.setEnabled(true);
            row.btn.setAlpha(1f);
        }
    }

    private void onStartStopClicked() {
        if (FloatingService.isRunning) {
            stopService(new Intent(this, FloatingService.class));
            startBtn.postDelayed(this::refresh, 450);
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "请先授予相机权限", Toast.LENGTH_SHORT).show();
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先开启悬浮窗权限（显示在其他应用上层）", Toast.LENGTH_LONG).show();
            openOverlaySettings();
            return;
        }
        if (!isAccessibilityEnabled()) {
            Toast.makeText(this, "请先开启无障碍服务：「隔空光标 · 手势操控服务」", Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Exception ignored) {
            }
            return;
        }
        try {
            Intent intent = new Intent(this, FloatingService.class);
            startForegroundService(intent);
            Toast.makeText(this, "已启动，正在打开前置摄像头…", Toast.LENGTH_SHORT).show();
            startBtn.postDelayed(this::refresh, 800);
        } catch (Exception e) {
            Toast.makeText(this, "启动失败：" + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refresh();
    }
}