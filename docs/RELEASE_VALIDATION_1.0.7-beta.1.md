# 1.0.7-beta.1 发布验证

记录日期：2026-12-10。测试版 **1.0.7 / versionCode 21**，标签 `v1.0.7-beta.1`，包名 `cn.edu.bucea.library`，最低 Android 8.0 / API 26。发行说明见 [releases/1.0.7.md](releases/1.0.7.md)。

本次测试版包含 [PR #1](https://github.com/miofelix/bucea-library-seat/pull/1)（合并提交 `eb1521e`）：改用图书馆官网入口 `https://library.bucea.edu.cn/seat`，适配新版座位地图、结束时间、预约提交和签到接口。

## 本地构建与验证

- 使用 Homebrew OpenJDK 17.0.21。
- 发布工具测试 44 项、官网构建测试 14 项通过。
- Debug / Release JVM 测试各 155 项通过，0 失败；`assembleDebug`、`assembleDebugAndroidTest` 成功；Debug / Release Lint 均为 0 Error。
- 使用 `-PreleaseDistributions=true -PreleaseTag=v1.0.7-beta.1 -PreleaseNotesFile=docs/releases/1.0.7.md :app:stageBetaApk` 构建并暂存通用包与四种架构包，暂存工具校验了全部 APK 的包名、版本、最低 SDK、关闭调试和签名。
- 签名证书 SHA-256：`211ec3718b18fe7bfd4d955be4a035c1ec778cf7728fdfa996f6b476adf14801`，与历史版本一致。

## 未完成的验证

- 本机未连接 Android 设备，未运行 ADB 设备测试，也未做覆盖安装验收。
- 新的签到接口 `/checkInFilter/myCheckIn`、结束时间接口 `/apiExtend/getEndTime` 和新版座位地图尚未由维护者在馆内实测；此前 [CHECKIN_VALIDATION_2026-10-20.md](CHECKIN_VALIDATION_2026-10-20.md) 实测的是旧入口和旧签到接口。
- 本机无法访问 `library.bucea.edu.cn`，未做真实服务只读查询。

## 签名产物

| 文件 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `BUCEA-Library-Seat-v1.0.7.apk` | 55643030 | `e891b07dd718e7e6ff8186935b64e7fca1bd5396dcf2c60d0842e80c44ef44b4` |
| `BUCEA-Library-Seat-v1.0.7-arm64-v8a.apk` | 33926551 | `087435b58e954c5977166a922c001f71daee04c4cbc44b79b0c59c25d70a93fe` |
| `BUCEA-Library-Seat-v1.0.7-armeabi-v7a.apk` | 33361357 | `9749b81799b7510e799ff656817435ac1a6d268adee60d446b611432bd72d0fc` |
| `BUCEA-Library-Seat-v1.0.7-x86.apk` | 35181489 | `889b02d36e15d97f5b133643c757775fd8946ffd667407e42ad20535a47e6af2` |
| `BUCEA-Library-Seat-v1.0.7-x86_64.apk` | 35169402 | `8bb331fc8d2b7bf07a4ca92e12a7672cb8a1d3db2154d2bc0eb217b99ac50a5a` |

构建、暂存日志保存在忽略的 `.private/release-1.0.7-beta.1/`。

## 发布与分发

- 发布提交：`38fe7140cf4cfa5505eebfb4284cc9fae6d27d5c`，`v1.0.7-beta.1` 标签指向同一提交。
- GitHub Release `v1.0.7-beta.1` 以 Pre-release 发布，Release ID 为 `476012393`，通用包、四种架构包、`SHA256SUMS`、`update.json` 共七个附件齐全。
- 发布工作流 [`48442334038`](https://github.com/miofelix/bucea-library-seat/actions/runs/48442334038) 的 `publish` 与 `website` 两个 job 均成功。
- 正式版与测试版共用同一更新流，本测试版已成为 Android 更新清单和官网的当前版本，1.0.6 用户会收到带测试版标记的更新提示。

## 公网最终核对

- Android 更新清单和官网下载元数据均为 **1.0.7 / versionCode 21 / v1.0.7-beta.1 / Release ID 476012393**，`prerelease` 为 `true`。
- 从 R2 完整下载五个 APK，大小和 SHA-256 全部匹配本地签名产物。
- 官网与 GitHub Pages 均显示 v1.0.7 测试版，五种下载入口均指向 `releases/v1.0.7-beta.1/` 下的对应 APK。
- 未执行真实手机上的应用内更新下载安装；完整公网下载不计作该安装事务。
