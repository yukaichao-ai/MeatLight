# MeatLight · 原生相机实验版 0.2.0-alpha1

本分支保留 V0.1.1 兼容界面（点击「兼容/导入照片」），默认启动原生 Camera2。全部计算本地进行，没有 INTERNET 权限，不上传照片，不含用户的原始肉摊照片。

## 当前实现
- 查询后置相机 RAW / MANUAL_SENSOR / flash 能力，优先 RAW_SENSOR（16-bit 容器、Bayer CFA）；RAW 流无法启动或元数据不匹配时降级到 YUV_420_888，并标明 ISP 已处理。
- 按传感器时间戳匹配 Image 与 CaptureResult；读取动态或静态黑电平、白电平、有效裁剪区、CFA，处理 row/pixel stride。2×2 Bayer 采样，平均两个绿色像素；最大预览边长 768。未实施全分辨率去马赛克。
- OpenGL ES 3.0 浮点纹理：线性增益、近似 CCM、亮度和 sRGB Gamma。原始/校正/分屏、自动参考估计、手动点击中性参考锁定、RGB 直方图及无效比例。
- 锁定曝光/ISO/可用焦距；手动以 2 倍步进调整快门与 ISO，开启/关闭 torch；支持情况取决于设备。
- RAW + 手动传感器 + flash 时可尝试双帧差分。保持手机和肉品静止，等待环境光/补光采集；确认相同曝光、ISO、焦距（可用时）和补光状态，缩小图上的边缘相关性搜索平移，拒绝低可信配准、过曝、严重负差和弱补光。差分在缩小的线性 Bayer RGB 上进行，不是全分辨率 RAW 差分。紫色像素是无效区，不能解释为肉的真实颜色。
- DngCreator 将下一帧完整 RAW 与同时间戳 CaptureResult 导出 DNG；不修改原始像素。校正 JPEG 是缩小预览的导出，不是全分辨率色彩校正。
- 安卓 6.0+；OpenGL ES 3.0 不可用时进入旧版。不同设备的相机 HAL 和 RAW 吞吐量差异显著，暂不保证实时 30 FPS。

## 使用
1. 授权相机，观察顶部数据类型和实际处理帧率。若相机不支持 RAW，明确显示 YUV。可切换强制 YUV。
2. 点击画面中相同光照下的白色砧板/灰卡，锁定参考；调整校色强度、亮度。CCM 开关使用 CaptureResult 提供的近似矩阵（按行归一保持中性），未做完整 DNG 双光源标定，结果不是标准测色。
3. 在合适距离和稳定姿态下尝试 RAW 补光差分。如果设备不能报告已点亮的补光状态，或曝光不匹配，算法会超时/拒绝，不会把结果伪装成成功。结果冻结，可重新点击参考物、保存校正图；点击恢复实时继续。
4. 导出完整 DNG 可供外部软件分析；导入照片使用旧版。保存由系统文件选择器管理。
5. 肉色不能单独用于判定新鲜或食品安全。光谱缺失、色卡误选、LED 闪烁、移动、通道饱和及手机闪光灯色偏都影响结果。

## 构建与测试
GitHub Actions `Android APK` 在 main / v0.2-camera2 推送或 PR 时运行。JDK 17 / Gradle 8.9 / AGP 8.7.3 / Android SDK 35。修复 V0.1.1 的 sdkmanager 不在 PATH 问题：先用 setup-android 配置 SDK。产物为 `MeatLight-Android-debug`，含调试 APK、SHA256、权限清单。
- 旧版算法测试：`node --test tests/color.test.cjs`
- RAW 算法测试：`mkdir -p /tmp/meatlight-tests && javac -d /tmp/meatlight-tests app/src/main/java/com/local/meatlight/RawMath.java tests/RawMathTest.java && java -cp /tmp/meatlight-tests com.local.meatlight.RawMathTest`
- 本地 Gradle：`gradle :app:assembleDebug`
- 本地 SDK 工具：`bash build-apk.sh`（需要 Android SDK、JDK、zip）
- 调试签名由构建环境生成，升级安装可能需要先卸载旧版本。正式发布应配置长期签名。未添加开源许可证，留待仓库所有者决定。

## 验收边界
本次为实验版源码，CI 编译、算法测试、Camera2 真机采集、OpenGL 驱动、DNG 写入、补光状态和实际色差须分别验证。静态数学测试不能替代真机测试。暂无实际肉品的标准白光对照数据。详见 docs/RAW-VALIDATION.md。
