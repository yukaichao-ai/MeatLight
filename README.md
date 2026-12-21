# MeatLight · 肉色校正 V0.1.1

Android 原型：本地 WebView + Canvas 像素处理。无需网络权限、账号或外部模型；仅使用相机权限和系统文件选择器。内置程序生成的合成色卡，模拟紫红灯光；不包含私人照片或真实肉品照片。

## 使用

1. 点击「开启相机」；若浏览器或 WebView 不允许相机，则导入刚拍的照片。
2. 点击画面上同一光照下的白色砧板或中性灰色参考物，自动锁定参考 RGB。不要点击肉、过曝反光或阴影。
3. 使用「原图对照」切换分屏、原图、校正画面。调节校色强度和亮度。
4. 可用时开启补光，重新校准。关闭实时相机会保留最后一帧。
5. 保存校正 JPEG；原文件不被覆盖。最大处理边长：相机 960 像素、导入 1800 像素。

## GitHub Actions 构建与发布

- 将本目录的全部内容（含隐藏目录 `.github`）提交到 `main`，自动运行算法回归测试，使用 JDK 17、Gradle 8.9、AGP 8.7.3 与 SDK 35 构建调试 APK。
- 在仓库 Actions → Android APK → 成功的运行 → Artifacts 下载 `MeatLight-Android-debug`，解压后安装 `MeatLight-debug.apk`。也可手动运行 workflow。
- 需要发布测试版时，在源码版本与标签一致的前提下推送 `v0.1.1` 标签；构建成功后自动创建 GitHub prerelease，并附 APK 和 SHA256。常规提交不会创建 Release。
- 流水线验证签名并检查 APK 不含 INTERNET 权限。调试签名由 CI 临时生成，后续构建的签名可能不同；安装升级失败时需卸载旧版。正式发布前应由维护者配置持久签名密钥（勿提交私钥）。
- 本地快速测试：`node --test tests/color.test.cjs`。

开源许可证由仓库所有者决定；本包未擅自添加许可证。当前为公开仓库，仅提交脱敏源码。

## Android 构建

要求 Android Studio（支持 AGP 8.7.3）、JDK 17、Gradle 8.9，Android SDK Platform 35。最低 Android 6.0（API 23），targetSdk 34。兼容性依赖系统 WebView 实现，旧系统或旧 WebView 可能不支持实时摄像头。

- Android Studio：打开本目录，完成 Gradle Sync，Build > Build Bundle(s) / APK(s) > Build APK(s)，输出 `app/build/outputs/apk/debug/app-debug.apk`。
- Linux/macOS 如已安装 Android SDK、Java、zip：`bash build-apk.sh`。脚本使用 aapt2、javac、d8、zipalign、apksigner，输出 `build/MeatLight-v0.1.1.apk`；使用项目目录下单独生成的调试签名，不需 sudo，不安装依赖。
- 可配置 `ANDROID_HOME`（或 `ANDROID_SDK_ROOT`）、`ANDROID_PLATFORM`、`BUILD_TOOLS`。
- 安装：`adb install -r build/MeatLight-v0.1.1.apk`，或在手机上打开 APK。
- 网页版即 `app/src/main/assets/index.html`，可单独用浏览器打开。实时相机需要浏览器允许相机且页面处于安全上下文。若本地 HTML 被限制，照片导入仍可使用；在可信 HTTPS 或本地 localhost 环境下可以验证实时相机。

## 算法

- 由 sRGB 查表转线性 RGB；在亮度较高、局部纹理变化小的区域，通过色度投票估计参考光源；自动估计并不保证选中白色物体。
- 点击校准取参考区域各通道中位数，按参考线性 RGB 计算通道增益（限制为 0.2–12）；在线性空间应用增益与亮度补偿，再转回 sRGB。校色强度 0% 时，在亮度补偿为 0 EV 的条件下像素恒等。
- 实时画面目标约 15 FPS（设备相关，非实测手机帧率），相机接口支持时可开关 torch。
- 本版仅对已有 RGB 信号进行估算，并不恢复缺失光谱。补光是打开相机灯，不是闪光/环境光双帧差分；后续如需提高精度，应实现 Camera2 RAW、固定 AE/AWB/曝光、同步双帧和标定。
- 色彩不是食品安全检测，不应根据校正结果单独判断肉是否新鲜。

## 本次验收与限制

V0.1 曾在桌面 Chromium 中用内置图及原图完成测试：自动估算、点击校准、原图/校正/分屏切换、强度为 0% 时像素恒等、导入照片、保存 JPEG。用合成 Canvas 视频流验证实时处理和冻结最后一帧；这不等同于真机摄像头测试。测试过程中无 JS 异常。原图手动校准样点约从 RGB (231,97,244) 变为 (234,236,236)。

V0.1.1 已将真实示例图替换为合成色卡，新增 GitHub Actions 构建及 7 项 Node.js 算法回归测试（全部通过）。当前环境没有 Android SDK，尚未编译 APK，尚无安卓真机验收。
