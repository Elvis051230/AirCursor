# 隔空光标 · AirCursor

> 用前置摄像头隔空操控安卓手机：手指全程不碰屏幕，光标跟随指尖移动，捏合点击、边缘滑动、三指返回 / 回主页。

![隔空光标 AirCursor](docs/banner.jpg)

![Platform](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84)
![Language](https://img.shields.io/badge/Language-Java-007396)
![Hand%20Tracking](https://img.shields.io/badge/Hand%20Tracking-MediaPipe%20HandLandmarker-FF6F00)
![Offline](https://img.shields.io/badge/Network-无需联网-success)
![License](https://img.shields.io/badge/License-MIT-blue)

---

## 一、这是什么

**隔空光标（AirCursor）**是一款完全离线运行的安卓应用：它调用手机**前置摄像头**，通过 MediaPipe 实时识别手部 21 个关键点，再由自研手势引擎判断你的意图，投影出一枚跟随食指的悬浮光标，并借助系统无障碍服务代替手指完成点击、滑动、返回和回主页。

- 适合手不方便触碰屏幕、冬天戴手套、吃饭看菜谱、演示时不想弄脏屏幕等场景。
- 不需要网络、不需要 root、不需要连接电脑，也不会上传任何画面。
- 开发者：**麓藜**。

## 二、功能特性

| 特性 | 说明 |
| --- | --- |
| ☝ 单指唤出光标 | 只伸出食指，光标出现在食指尖位置并平滑跟随，手停住时光标自动稳住不抖 |
| 🤏 拇指 + 食指捏合点击 | 唯一的点击方式：指尖对准并停稳后，让拇指尖与食指尖真正接触即刻点击 |
| ✌ 双指边缘滑动 | 双指伸入屏幕四条边的滑动区，沿边滑动即可上下翻页 / 左右滑动 |
| 🤟 三指下滑返回 | 三指快速下滑触发系统返回，一次手势只触发一次 |
| 🏠 三指底部上滑回主页 | 三指从屏幕底部区域向上滑，直接回到桌面 |
| ✊ 握拳 / 移开收起 | 握拳或把手移出画面，光标自动隐藏 |
| 🌙 弱光自适应 | 逐像素自动色阶 + 最多 3 倍增益 + 摄像头曝光联动，暗光下依然可用 |
| 🎯 灵敏度补偿 | 摄像头画面中央 72% 区域映射到整块屏幕，手不用伸到画面边缘也能让光标到达四角 |
| 📳 手机晃动补偿 | 陀螺仪实时补偿手机转动带来的画面漂移，手机和手同时动光标也不乱飞 |
| 🛡 多层防误触 | 多帧确认、区域限定、冷却间隔、晃动保护、手腕锁定等（见下文） |
| 💬 屏内原因提示 | 识别不到手时直接说明原因：太远 / 太近 / 姿势不清 / 光线太暗 / 无画面 |
| 📴 纯离线零上传 | 未申请 `INTERNET` 权限，所有识别均在手机本地完成 |

## 三、隔空手势一览

| 手势 | 动作要点 | 效果 |
| --- | --- | --- |
| ☝ **单指** | 只伸出食指，其余手指弯曲，保持约 0.1 秒 | 唤出光标并跟随食指尖移动 |
| 🤏 **捏合** | 光标先停稳约 0.2 秒，再让**拇指尖和食指尖真正接触**，保持约 0.1 秒后松开 | 在光标位置点击一次；点击时有涟漪反馈 |
| ✌ **双指（上 / 下）** | 双指从上 / 下边的橙色滑动区起手，向上 / 向下滑动 | 页面上滑 / 下滑（翻页） |
| ✌ **双指（左 / 右）** | 双指从左 / 右边的滑动区起手，向左 / 向右滑动 | 页面左滑 / 右滑 |
| 🤟 **三指下滑** | 三指并拢快速向下，超过屏幕高度约 18% | 系统「返回」 |
| 🏠 **三指底部上滑** | 三指从屏幕底部约 18% 的区域内起手快速向上，超过屏幕高度约 18% | 直接回到桌面主页 |
| ✊ **握拳 / 移开** | 四指弯曲成拳保持约 0.2 秒，或直接把手移出画面 | 收起光标 |

> 小提示：捏合只认「拇指尖 + 食指尖接触」，拇指靠近食指根部或握拳都不会触发点击；只有**四条边的滑动区**起手才算滑动，在屏幕中部挥手不会翻页；底部区域双指上下移动是滚动页面，三指上滑才是回主页，两者严格区分、不会混淆。

## 四、安装

### 方式 A：直接安装（推荐）

前往本仓库的 **Releases** 页面，下载最新的 `隔空光标-AirCursor-vX.Y.Z-正式版.apk`，传输到手机后点击安装（需允许「安装未知来源应用」）。

- 系统要求：**Android 8.0（API 26）及以上**，具备前置摄像头。
- 已在 **iQOO Neo9（Android 16）**上完成真机实测，其它机型理论可用，欢迎反馈兼容性。

### 方式 B：自行构建

见下文「八、构建」。

## 五、使用步骤

1. 打开 App，依次完成 5 项准备：
   - **相机权限**：用于前置摄像头识别手部动作；
   - **悬浮窗权限**：用于显示跟随手指的悬浮光标；
   - **无障碍服务**：用于代替手指执行点击、滑动、返回、回主页（系统设置 → 无障碍 →「隔空光标 · 手势操控服务」）；
   - **通知权限**（Android 13+）：显示「服务运行中」常驻通知；
   - **后台运行保护**（关闭电池优化）：防止切到桌面后系统限制相机与识别服务。
2. 点击 **「启动隔空光标」**，把手掌正面朝向前置摄像头，距离约 **40–70 cm**，然后就可以切到桌面或任意 App 使用。
   - 运行后界面按钮变为「停止隔空服务」，随时点击即可关闭。
   - 小米 / 华为 / OPPO / vivo 等机型建议在系统设置中把本应用耗电策略设为「无限制」，并允许自启动 / 后台运行；部分机型可在最近任务里下拉锁定应用。
3. 手势要领：**先瞄准、再捏合**；滑动按「滑一下 → 停一下」的节奏；三指滑动前，光标旁会显示「↓ 下滑返回」或「↑ 上滑回主页」提示当前将触发的动作。

## 六、识别与稳定性设计

### 1. 弱光环境

- 实时统计画面平均亮度，逐像素做**自动色阶拉伸**（暗部最多提亮约 3 倍）；
- 同时逐级**调高摄像头曝光补偿**，环境变亮后自动回落，不会过曝；
- 补偿后画面变亮变糙属正常现象。

### 2. 灵敏度补偿

- 只有摄像头画面中央 **72%** 的区域被映射到整块屏幕（等效放大约 1.4 倍），因此食指不必伸到画面边缘，也能把光标送到屏幕四角；手继续外移时，光标会贴住屏幕边缘等待。
- 画面坐标映射到屏幕坐标时按前置摄像头镜像规则自动翻转，左右方向符合直觉。

### 3. 手机与手同时运动

- **陀螺仪旋转补偿**：按帧时间戳对陀螺仪角速度积分，估计手机相对参考帧的旋转，并按针孔相机模型把指尖坐标掰回原参考系，手机转动时指尖在画面里的整体漂移会被自动扣掉；
- **晃动保护**：检测到明显运动（角速度或线性加速度超阈值）时临时加强滤波、降低滤波跟随速度、给光标加领先补偿，并暂停冻结、点击、滑动和返回判定，停稳约 0.2 秒后自动恢复；
- **单帧位移限速**：光标每帧最大位移约为屏幕宽度的 8.5%，晃动时收紧到 4.5%，偶发跳点只会平滑滑过去而不会瞬移。

### 4. 多手与短时丢帧

- 同时最多跟踪两只手，按**手腕位置连续性**和指尖连续性打分，锁定正在做手势的那只「操控手」；
- 操控手偶尔丢一两帧时，光标原地等待原手回来，不会切换到另一只手上，也不会瞬移。

### 5. 防误触一览

- 手势需**连续多帧一致**才生效：单指 3 帧、双指 4 帧、三指 6 帧；从双指切到三指需连续 6 帧，且双指刚滑动后的 **0.38 秒**内不切换；
- 切换手势后有约 0.3 秒缓冲期；
- 点击要求手停稳约 0.12 秒，两次点击间隔 **650 ms** 冷却；一直捏着不松不会连点，松开（离开捏合状态）即可再次点击；
- 捏合即将接触时**冻结光标**，点击落在瞄准位置不会点偏；
- 滑动限定在四条边的滑动区并带间隔锁（滑完约 0.42 秒内不接受下一次滑动，并要求先停稳约 0.26 秒），手指收回不会把页面又翻回去；
- 三指判定要求无名指 / 小指真正伸直且指节也是直的，双指滑动时无名指的偶尔噪声不会被当成三指；
- 返回与回主页都要求 1 秒内滑够 18% 屏高且只触发一次；三指是否从底部区域起手决定「回主页」还是「返回」；
- 点击坐标自动避开状态栏与导航条；
- 熄屏时自动清空所有手势状态，亮屏后重新开始。

### 6. 异常提示与自恢复

- 识别不到手时，屏幕下方自动弹出提示写明原因（离太远、离太近 / 手出画、姿势看不清、光线太暗、相机没画面），恢复后自动消失；
- 摄像头看门狗：连续 3 秒收不到画面会尝试重启前置摄像头；
- 崩溃现场保护：若上次启动崩溃，再次打开会直接显示崩溃信息并支持一键复制 / 分享，便于反馈。

## 七、技术架构

```
前置摄像头（CameraX ImageAnalysis，480×640）
        │  YUV_420_888 → RGB 位图（带亮度统计 / 自动色阶 / 增益）
        ▼
MediaPipe HandLandmarker（VIDEO 模式，最多 2 只手，21 个关键点）
        │
        ▼
陀螺仪 / 线性加速度（SensorManager）──► 帧间旋转补偿 + 设备运动状态
        │
        ▼
GestureEngine（纯 Java，无 Android 依赖，可 JVM 单测）
   ├─ 单手 / 双手筛选与手腕锁定
   ├─ 指尖轨迹 → One Euro 滤波 + 领先补偿 + 限速 → 光标坐标
   ├─ 姿态判定：单指 / 双指 / 三指 / 握拳、捏合与冻结
   └─ 防误触状态机：帧数门槛、区域判定、冷却与保护期
        │
        ├──► CursorView（WindowManager 全屏透明悬浮层）绘制光标、滑动区、涟漪与提示
        └──► AirAccessibilityService（无障碍服务）dispatchGesture 执行
             点击 / 滑动 / 返回（GLOBAL_ACTION_BACK）/ 回主页（GLOBAL_ACTION_HOME）
```

- **FloatingService**：前台服务（`foregroundServiceType="camera"`），负责相机、传感器、MediaPipe、悬浮层与无障碍手势调度。
- **GestureEngine**：全部手势状态机与滤波算法，纯 Java 实现，不依赖 Android API，因此可以直接用 JVM 跑单元测试。
- **CursorView**：自绘光标（青色 = 移动 / 橙色 = 滑动模式）、四边滑动区虚线、三指动作标签、点击涟漪、屏内原因提示，以及底部提示文字。
- **AirAccessibilityService**：仅执行手势派发，不读取屏幕内容。
- **SimDriver**（仅 debug 包）：内置仿真手势序列，用于无需真手即可回归测试点击 / 滑动 / 返回 / 回主页 / 晃动 / 双指噪声等场景。

## 八、项目结构

```
AirCursor/
├── app/
│   ├── build.gradle                     # 应用模块配置（版本、签名读取、依赖）
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── assets/hand_landmarker.task  # MediaPipe 手部关键点模型
│       ├── java/com/aircursor/app/
│       │   ├── MainActivity.java            # 主界面：权限引导、启动 / 停止、手势说明
│       │   ├── FloatingService.java         # 前台服务：相机 + 传感器 + 识别 + 调度
│       │   ├── GestureEngine.java           # 手势识别与防误触引擎（核心）
│       │   ├── CursorView.java              # 悬浮光标与提示绘制
│       │   ├── AirAccessibilityService.java # 无障碍手势执行
│       │   ├── SimDriver.java               # 仿真手势序列（仅 debug 包启用）
│       │   ├── Diag.java / CrashLog.java / App.java
│       └── res/                             # 图标、颜色、主题、无障碍配置
├── tools/
│   ├── EngineTest.java                  # 手势引擎 JVM 单元测试（64 项）
│   └── MultiHandTest.java               # 双手选择 / 平滑度 JVM 测试
├── docs/banner.jpg
├── build.gradle / settings.gradle / gradle.properties
├── gradlew / gradlew.bat / gradle/wrapper/  # Gradle 8.5 Wrapper
├── keystore.properties.example          # 发布签名配置模板
└── LICENSE (MIT)
```

## 九、构建

环境要求：

- JDK **17**
- Android SDK（Platform **34**、Build-Tools 34），并设置 `ANDROID_HOME` 或在项目根目录创建 `local.properties` 写入 `sdk.dir=你的 SDK 路径`
- Gradle 8.5（仓库自带 Wrapper）与 Android Gradle Plugin 8.3.2（首次构建需联网下载依赖）

```bash
# 1. 构建 Debug 包（含仿真测试入口）
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk

# 2. 配置发布签名（可选）
cp keystore.properties.example keystore.properties
# 用 keytool 生成你自己的密钥后，把路径 / 别名 / 密码填入 keystore.properties
./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

- `keystore.properties`、`keystore/`、`local.properties` 均已在 `.gitignore` 中忽略，不会入库；
- 不配置 `keystore.properties` 时，`assembleRelease` 会输出未签名 APK，不影响源码编译。

## 十、测试

### JVM 单元测试（无需设备）

`GestureEngine` 不依赖 Android，可直接用 JDK 17 编译运行：

```bash
mkdir -p /tmp/et/com/aircursor/app
cp app/src/main/java/com/aircursor/app/GestureEngine.java tools/EngineTest.java tools/MultiHandTest.java /tmp/et/com/aircursor/app/
cd /tmp/et
javac -encoding UTF-8 -d out com/aircursor/app/*.java
java -cp out com.aircursor.app.EngineTest       # 手势引擎测试
java -cp out com.aircursor.app.MultiHandTest    # 多手选择 / 平滑度测试
```

覆盖内容包括：单指 / 双指 / 三指模式切换、点击捏合与冷却、四边滑动区与防回翻、三指返回与底部回主页、陀螺仪旋转补偿、手机晃动时不点击且限速、双指底部滑动叠加无名指噪声不误判三指、滑动后保护期、短时丢帧不换手、滤波抖动抑制等。

### 真机仿真（仅 debug 包）

Debug 包内置 `SimDriver`，可通过 adb 广播驱动仿真手势序列，无需真手即可在手机上回归：

```bash
adb shell am broadcast -a com.aircursor.app.SIM --es seq pinch_retry
adb shell run-as com.aircursor.app cat files/diag.log
```

可用序列：`cursor` `pinch` `pinch_hold` `pinch_retry` `swipe_left` `swipe_right` `swipe_up` `swipe_down` `swipe_mid` `swipe_short` `back` `back_up` `back_hold` `home` `home_short` `home_side` `home_down` `two_bottom_noisy` `shake_pinch` `fist` `far` `near` `hide` `stop` 等。

## 十一、权限与隐私

| 权限 | 用途 |
| --- | --- |
| `CAMERA` | 前置摄像头实时识别手部动作 |
| `SYSTEM_ALERT_WINDOW` | 显示跟随手指的悬浮光标与屏内提示 |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_CAMERA` | 以「相机」类型前台服务运行，切到桌面后持续识别 |
| `POST_NOTIFICATIONS` | 显示服务运行中的常驻通知（Android 13+） |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 引导关闭电池优化，避免后台被系统限制 |

- **本应用未申请 `INTERNET` 权限**，不具备联网能力；
- 相机画面只在内存中用于当帧识别，**不保存、不上传**；
- 无障碍服务只负责派发点击 / 滑动 / 返回 / 回主页手势，**不读取屏幕内容**。

## 十二、已知限制

- 目前仅支持**竖屏**使用，适配的是手机前置摄像头广角视野；平板、折叠屏外屏等未做专门适配；
- 识别效果受光线、背景和手部姿态影响较大，逆光、正对强光源或背景杂乱时会降低准确度；推荐距离 40–70 cm、光线充足、背景简洁；
- 部分国产 ROM 会限制后台相机或清理无障碍服务，需要按「使用步骤」设置电池策略并锁定后台；
- 相机被视频通话、扫码等其他应用占用时无法获取画面；
- 项目仅提供 Android 版本，暂无 iOS 版本。

## 十三、常见问题

**Q：切到桌面后识别不到了？**
确认「后台运行保护」已打开，并把系统耗电策略设为「无限制」、允许自启动；部分机型需在最近任务中锁定本应用。

**Q：光标突然不动？**
多半是手离开了画面或离得太远（手太小会被忽略），把放回画面中部、靠近一些即可；程序带摄像头看门狗，连续 3 秒无画面会自动重启前置相机。

**Q：点击 / 滑动都没反应？**
到 系统设置 → 无障碍 确认「隔空光标 · 手势操控服务」仍处于开启状态（部分机型锁屏或重启后需重新打开）。

**Q：为什么有时点不动？**
点击顺序是「先瞄准、再捏合」：光标停稳后再捏成功率最高；捏合必须是拇指尖与食指尖真正接触；两次点击之间有 650 ms 冷却。

**Q：滑动时页面来回翻？**
滑动限定在四边滑动区，滑完一次后有约 0.42 秒的滑动锁并需先停稳，请按「滑一下 → 停一下」的节奏操作。

**Q：为什么安装包有 50 多 MB？**
内置了 MediaPipe 手部关键点模型和推理库（含多种 CPU 架构），因此体积较大，属正常现象。

## 十四、更新日志

### v2.9.4（开源版）

- 开源发布：新增 README、MIT 协议、Gradle Wrapper；
- 发布签名配置改为从本地 `keystore.properties` 读取，不再写入构建脚本，仓库不包含密钥；
- 应用内页脚更新为「© 2026 麓藜 · 以 MIT 协议开源」。

### v2.9.3

- 新增陀螺仪旋转补偿，缓解手机与手同时运动时光标卡顿、乱飞；
- 晃动期间加强滤波、单帧位移限速、暂停冻结 / 点击 / 滑动 / 返回，并延长丢帧容忍；
- 手腕位置锁定操控手，短时丢帧不再切到另一只手上；
- 三指判定加严（指节伸直度检查、连续 6 帧、双指→三指 6 帧 + 0.38 秒保护期），修复双指底部滑动被误判为三指回主页。

### v2.9.2

- 修复点击一次后长时间无法再次点击的问题：放宽捏合释放阈值，离开捏合区连续 3 帧即可解锁。

## 十五、开源协议

本项目基于 [MIT License](LICENSE) 开源，© 2026 麓藜。欢迎 Issue 反馈问题、PR 改进功能。

## 十六、致谢

- 手部关键点检测：[MediaPipe Tasks Vision · Hand Landmarker](https://developers.google.com/mediapipe/solutions/vision/hand_landmarker)（Google，Apache-2.0）
- 相机与生命周期：[AndroidX CameraX](https://developer.android.com/jetpack/androidx/releases/camera)、[AndroidX Lifecycle](https://developer.android.com/jetpack/androidx/releases/lifecycle)

---

**开发者：麓藜** · 如果这个项目对你有帮助，欢迎点一个 ⭐ Star。