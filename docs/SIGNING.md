# 固定签名与发布维护

- 包名：`com.local.meatlight`
- 证书别名：`meatlight`
- 类型：PKCS12 / RSA 3072
- SHA-256：`df084d9b1855c9eb442cb9f6a5cf7f80734309f335cea361c6e3bdee2e96335d`
- 有效期：2026-12-21 至 2059-10-29（UTC）
- 私钥和密码不可提交到仓库、日志或构建产物。维护者应在受保护的离线位置备份。

## 一次性配置

打开仓库 Settings → Secrets and variables → Actions → New repository secret：
1. `MEATLIGHT_KEYSTORE_B64`：PKCS12 文件的 Base64 文本。
2. `MEATLIGHT_KEYSTORE_PASSWORD`：PKCS12 密码。

只使用维护者保管的密钥。证书指纹固定在 `signing/certificate.sha256`，不允许自动更换。不要把签名文件或密码放入 Git。

## 发布

签名配置完成后，确保分支构建产物为 `MeatLight-Android-fixed`，证书指纹正确。为对应源码版本创建 Git 标签（如 `v0.3.1`），推送标签触发 Actions。CI 校验 APK 签名、包权限、标签与版本，并自动创建测试版 Release。任何签名缺失或不匹配将拒绝发布。首次发布仍需检查实际 CI 和真机结果。

本地构建需在仓库外设置 `MEATLIGHT_KEYSTORE`、`MEATLIGHT_KEYSTORE_PASSWORD`，再执行 `bash build-apk.sh`；不设置时仅输出调试 APK。
