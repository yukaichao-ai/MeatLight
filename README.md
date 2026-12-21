# MeatLight · 全屏实时色彩校正 0.3.1

Android 原生相机工具，不联网，不使用 RAW，不上传照片。实时取景优先：Camera2 单路 ISP 预览 SurfaceTexture → OpenGL 外部纹理（OES）→ GPU 片元着色器 → 全屏实时显示；每一帧都应用线性 RGB 增益，不进行常态 CPU 像素回读、YUV 软件转换或固定帧率节流。旧 0.2 RAW 版本保留于 Git 历史。

## 原理

![生鲜灯校色原理](docs/images/white-balance.svg)

```mermaid
flowchart TD
  A["Camera2 硬件 ISP 预览"] --> B["SurfaceTexture / OES GPU 纹理"]
  B --> C["统一方向与等比例裁切"]
  C --> D["GPU 线性 RGB + 固定增益 + Gamma"]
  D --> E["全屏连续实时显示"]
  B -. "点击时取样" .-> F["中性参考物 / AWB 锁定"]
  F --> G["锁定 RGB 增益"]
  G --> D
```

详细的光学原理、白平衡公式、校准锁定图以及历史 RAW 方案区别见 [原理说明](docs/PRINCIPLE.md)。

## 下载

[GitHub Releases](https://github.com/yukaichao-ai/MeatLight/releases) · 固定签名 APK（发布后可下载）。

## 使用
- 打开应用并授权相机。画面默认全屏填充（裁切边缘），可改为完整画面，也可隐藏浮层。
- 点击白色砧板或中性灰色物体：尝试锁定相机 ISP 的 AWB，读取小块未校色像素，估计并锁定 R/G/B 比例。若设备不支持 AWB 锁，提示系统白平衡可能漂移。过曝、过暗、严重缺色样点拒绝校准。
- 锁定之后每一帧沿用相同增益，点击画面不会修改比例；点击锁图标解锁后可重新校准。比例及强度、亮度保存在本地，重启/改变分辨率不自动重算；重新打开相机可能改变 ISP 的白平衡基线，换灯或重启后请核对参考物。
- 补光、校正/原图/分屏、保存当前完整预览分辨率的 JPEG；保存不是系统相机的独立全分辨率静态拍照。仅保存时读回全幅像素，可能短暂影响帧率。
- 设置：自动均衡（优先高帧率档，再选高分辨率）、帧率优先、分辨率优先、手动选择设备公开的预览分辨率。相机以普通预览会话单输出运行，尝试失败会换下一档；未实现受限高速会话。
- 顶部显示实际采集回调 FPS、GPU 接收并渲染的不同帧 FPS，以及 HAL 公布的估计上限。后者不是实际测量，不保证 4K60 或 120 FPS。屏幕刷新、光照、ISP、GPU、温控会限制实际速度。
- 不同光谱可能缺失颜色信息，校正结果不是标准测色或食品安全判定。无需 Root。兼容照片模式保留旧版。

## 界面
原生沉浸式全屏、可隐藏的半透明操作浮层、校准锁定状态、应用启动器矢量/自适应图标、Android 深色主题。

## 构建
JDK 17 / Gradle 8.9 / AGP 8.7.3 / Android SDK 35，Android 6.0+。GitHub Actions 在 main 或 v0.2-camera2 分支推送时构建，Artifacts 提供固定签名 APK（签名未配置时仅调试 APK）和 SHA256；发布维护者可手动运行 Actions 并勾选 publish。
- `gradle :app:assembleDebug`
- `bash build-apk.sh`（已有 Android SDK 的 Linux/macOS）
- `node --test tests/color.test.cjs`（兼容模式）
- `javac -encoding UTF-8 -d /tmp/meatlight-live-tests app/src/main/java/com/local/meatlight/FastColor.java tests/FastColorTest.java && java -cp /tmp/meatlight-live-tests com.local.meatlight.FastColorTest`

发布版使用独立固定证书；首次从旧临时调试签名迁移可能需要卸载旧版，后续同签名且版本号递增可覆盖升级。只有证书指纹一致才允许发布。签名配置见 [维护文档](docs/SIGNING.md)。软件许可仍由仓库所有者决定。

## 验收
静态测试检查增益锁定、异常样点、Gamma、预览性能选择、取景裁切和旋转坐标。APK 编译与签名由 CI 检查，实际 60/90/120 FPS、不同设备取景方向、AWB 锁和补光效果必须真机验证。详见 docs/LIVE-VALIDATION.md。

## 0.3.1 方向修复
SurfaceTexture 已含相机旋转时，仅补偿剩余角度。统一 UV、裁切、取景比例、触摸取样与保存；按变换后有效像素尺寸计算比例。设置 → 画面方向修正 可选择额外 0/90/180/270°，参数本地保存，不影响锁定校准增益。关于页面显示纹理角度、剩余补偿及输出尺寸。64 组旋转组合回归验证。个别 HAL 真机方向仍需验证。
