# MeatLight · 生鲜灯下的肉色校正

**专门用于菜市场、超市肉摊等使用红紫色生鲜灯的场景。打开手机相机，实时减弱生鲜灯造成的偏色，辅助观察肉品原本的颜色。**

在购买猪肉、牛肉等生鲜肉品时，摊位的红紫灯光可能让肉显得比正常白光下更鲜红，也会让白色脂肪、砧板和其他物体偏红。普通相机的自动白平衡不一定能有效消除这种特殊光源造成的偏色。本项目不是通用美颜滤镜，而是针对这一问题设计的 Android 实时校色工具。

![生鲜灯校色原理：紫红照明、参考点校准、GPU 实时补偿](docs/images/white-balance.svg)

*以上为合成原理示意，不是实测肉品或准确还原的颜色。*

## 在肉摊怎么用？

1. 打开 MeatLight，对准肉摊的白色砧板或中性灰色参考物，确保它和肉处于同一种灯光下。
2. 点击参考物，软件计算并锁定 R/G/B 校准比例，同时尽可能锁定手机相机的自动白平衡。
3. 保持锁定，将镜头移到肉品上；无需拍照，手机屏幕连续显示校正后的实时画面。可切换原图 / 校正 / 分屏对照。
4. 换摊位、换灯光或开启白光补光后，解锁并重新校准。

**用途边界：** 软件能减弱可观测的灯光偏色，帮助观察颜色差异，但不能重建光源中完全缺失的波段，也不能仅凭颜色判断肉是否新鲜或安全。实际购买仍应结合气味、储存条件和来源等信息。

## 下载

[GitHub Releases](https://github.com/yukaichao-ai/MeatLight/releases) · Android 6.0+ · v0.3.1 固定签名测试版（发布成功后下载 APK）。

## 核心功能

- 实时全屏观察，直接在 GPU 上逐帧校色；不是拍照后处理。
- 点击中性色校准，固定 RGB 增益，不随镜头移动或肉品颜色改变；校准参数本地保存。
- 按手机支持能力选择高帧率、高分辨率，显示采集与渲染 FPS。
- 原图、校正、分屏对照，白光补光、亮度及校色强度调整、校正照片保存。
- 完全本地处理，无 INTERNET 权限，不上传照片，无需 Root。

## 技术原理

Camera2 单路 ISP 预览 → SurfaceTexture / OES 纹理 → GPU 线性 RGB 校色 → 全屏连续实时显示。

```mermaid
flowchart TD
  A["肉摊生鲜灯 · 偏红紫画面"] --> B["Camera2 硬件 ISP 预览"]
  B --> C["SurfaceTexture / OES GPU 纹理"]
  C --> D["GPU 线性 RGB + 固定增益 + Gamma"]
  D --> E["全屏连续实时显示"]
  C -. "点击时取样" .-> F["同光照下的白色砧板 / 灰卡"]
  F --> G["锁定 RGB 增益"]
  G --> D
```

- [完整光学与白平衡原理、校准流程图](docs/PRINCIPLE.md)
- [当前 v0.3.1 实时版源码和构建说明](https://github.com/yukaichao-ai/MeatLight/tree/v0.2-camera2)
- [固定签名和发布维护](https://github.com/yukaichao-ai/MeatLight/blob/v0.2-camera2/docs/SIGNING.md)
- [GitHub Releases](https://github.com/yukaichao-ai/MeatLight/releases)

## 源码分支

当前手机端实时版本在 `v0.2-camera2` 分支（v0.3.1）。默认 `main` 保留早期兼容原型的应用源码；此首页描述当前实时版本。下载使用 Releases 中的固定签名 APK。维护者手动发布时，在 Actions → Android APK → Run workflow 选择 **v0.2-camera2**，勾选 publish；不要选择旧版 main。软件许可由仓库所有者决定。
