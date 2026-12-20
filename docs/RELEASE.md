# Android 发布

版本由 `app/build.gradle.kts` 维护。当前测试版是 **1.0.8 / versionCode 22**，更新说明见 [releases/1.0.8.md](releases/1.0.8.md)。在保存原签名密钥的开发机上构建、签名和上传，发布后由 GitHub Actions 将成品分发到 Cloudflare R2 并部署官网。测试版和正式版使用同一更新清单。

## 构建

使用 JDK 17、Android SDK 和项目 Gradle Wrapper。下列命令会在本地检查并暂存测试版。

```sh
python3 -m unittest discover -s tools/tests -v
python3 -m unittest discover -s .github/scripts -p 'test_*.py' -v
node --check website/script.js
./gradlew :app:check :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease \
  :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug :app:lintRelease
./gradlew -PreleaseDistributions=true -PreleaseTag=v1.0.8-beta.1 \
  -PreleaseNotesFile=docs/releases/1.0.8.md :app:stageBetaApk
(cd app/build/outputs/beta-release && shasum -a 256 -c SHA256SUMS)
```

在有日常数据的真机上使用 [隔离测试包](WEBVPN.md#测试与构建)。先生成与该包名匹配的签名测试样本，构建后检查实际包名，再用 `adb -s <设备序列号>` 指定测试设备。避免使用会卸载目标应用的 `connectedDebugAndroidTest`。联网读写测试按授权范围逐项选择。

测试版产物位于 `app/build/outputs/beta-release/`，共七个附件。

- `BUCEA-Library-Seat-v1.0.8.apk`
- `BUCEA-Library-Seat-v1.0.8-arm64-v8a.apk`
- `BUCEA-Library-Seat-v1.0.8-armeabi-v7a.apk`
- `BUCEA-Library-Seat-v1.0.8-x86.apk`
- `BUCEA-Library-Seat-v1.0.8-x86_64.apk`
- `SHA256SUMS`
- `update.json`

正式版使用 `:app:stageReleaseApk`，输出到 `app/build/outputs/release/`。启用 `-PreleaseDistributions=true` 后会同时产生通用包与四个可以独立安装的分架构包。暂存工具核验每个包的架构、版本、签名和非调试状态。发布新包要递增 `versionCode` 并更换标签，不能替换历史资产。

默认压缩原生库，由 Android 在安装时一次性解压当前架构，保留原始 ONNX 推理引擎和离线模型；可用 `-PcompressNativeLibraries=false` 构建未压缩原生库的对照包。体积、安装占用取舍和后续优化评估见 [APK_SIZE.md](APK_SIZE.md)。

两个任务均使用 `assembleRelease`，关闭调试、压缩资源，并保留本机已有 Android Debug 证书，以兼容先前分发的 APK。**不要删除或重新生成 `~/.android/debug.keystore`，不要把密钥复制到 Git、GitHub Actions 或 Cloudflare。** 证书迁移不包含在本次功能中。

用 SDK `apksigner verify --print-certs` 对比旧包和待发布包的证书 SHA-256。当前沿用的证书摘要是 `211ec3718b18fe7bfd4d955be4a035c1ec778cf7728fdfa996f6b476adf14801`，打包任务会拒绝其他证书，防止新机器自动生成的 Debug 密钥破坏覆盖安装兼容。发布 APK 的具体摘要每次以 `SHA256SUMS` 为准。

## 上传

确认工作区干净、测试通过、签名包和发布提交一致后，将该提交推送到 `main`。以下命令会先创建 GitHub 草稿，再上传五个安装包和两份元数据。工具核对全部远端附件的名称、大小和摘要后才会公开发布。

```sh
python3 tools/publish_release.py --directory app/build/outputs/beta-release \
  --tag v1.0.8-beta.1 --target "$(git rev-parse HEAD)" \
  --notes docs/releases/1.0.8.md --prerelease
```

测试版使用 `--prerelease`，正式版省略该参数并使用正式标签。APK 文件名仅含三段 `versionName`，测试标签的 `-beta.N` 不进入文件名。上传失败时先核对草稿与本地包，不要覆盖已发布资产。

本次在 Android 8.0 / API 26 和 Android 15 / API 35 模拟器上验证了从旧版更新、实际公网下载和 ADB 覆盖安装。签名包、真机回归、测试范围和分发结果见 [1.0.8 测试版发布验证](RELEASE_VALIDATION_1.0.8-beta.1.md)。

历史记录包括 [Android 16 设备验收](ADB_ACCEPTANCE_1.0.0.md)、[界面验收](ADB_ACCEPTANCE_UI_2026-10-15.md)、[校园网自动重检](CAMPUS_ACCESS_DIAGNOSIS.md)、[早期公开更新](ADB_ACCEPTANCE_0.3.5.md) 和 [馆内 Wi-Fi 实测](CHECKIN_VALIDATION_2026-10-20.md)。

## 发布到 R2 与官网

GitHub Release 是签名成品的发布来源。发布完成后，[`release.yml`](../.github/workflows/release.yml) 读取并核对该 Release 的全部附件，将通用包和四种分架构包上传 R2，再发布 Android 更新清单和官网使用的下载元数据。无需在 Actions 中构建或签名 Android，也不再部署服务器进程。

R2 bucket、两套 token、`download.miofelix.com` 及仓库 Actions 变量和 secrets 已配置。发布 `v1.0.1` 后由工作流自动同步；需要重试时通过手动 tag 工作流同步同一 Release。公开清单的 `versionCode` 不得回退，已发布附件不覆盖替换。

正常发布顺序为：本地构建与验收 → 完整 GitHub Release → R2 全部 APK → 最后更新清单 → 部署官网。只有前一步完成才执行下一步，上传失败时保留上一份成功清单。官网部署和元数据维护见 [WEBSITE.md](WEBSITE.md)。

Android 更新清单为 `https://download.miofelix.com/bucea-library-seat/updates/latest.json`，通用包及分架构包均使用 `https://download.miofelix.com/bucea-library-seat/releases/<tag>/<name>`。官网 <https://library.miofelix.com/> 共用相同的 R2 APK 下载地址。

`1.0.1 / versionCode 15` 构建包含新的 R2 清单与下载地址。此前同步到 R2 的 `v1.0.0` 只改变分发位置，APK 字节和内置旧地址未改变；使用该旧地址的版本需手动安装新版本。本次不提供旧地址兼容。

R2 bucket 使用 `miofelix-software-releases`，下载域名为 `download.miofelix.com`。Pages 项目为 `bucea-library-seat-website`，采用 Direct Upload，由 Actions 统一部署；部署凭据使用账户级 **Pages → Write** token。2026-10-16 已成功同步 `v1.0.0` 并部署官网，`library.miofelix.com` 已活动且启用 SSL，五个 APK 的公开完整下载与 SHA-256 校验通过。实际配置和上线结果见 [UPDATES.md](UPDATES.md)。

同日正式发布 `v1.0.1`，[自动发布工作流](https://github.com/miofelix/bucea-library-seat/actions/runs/38794715008) 完成 R2 同步与官网部署，五个 APK 的公开完整下载和 SHA-256 均通过。最终成品、设备测试及实际验证范围见 [RELEASE_VALIDATION_1.0.1.md](RELEASE_VALIDATION_1.0.1.md)。

每次发布检查 Actions 结果，并从固定公网地址核对清单版本、所有 APK 的大小与摘要。HEAD、ETag 和抽样 Range 不计为完整下载；GitHub 附件读回或 ADB 安装不计为新 R2 来源的真实 Android 更新事务。

发布后同时核对官网和 GitHub Pages 镜像的首页、`release.json` 与五个下载地址。若构建归档和 R2 都正确，镜像仍显示旧版，可在提交验收记录后从最新的 `main` 运行 [网站部署工作流](../.github/workflows/pages.yml)，再复查两个公开地址。无需重新发布 APK。

[UPDATE_VALIDATION.md](UPDATE_VALIDATION.md) 与各版本 ADB 文档保留当时实际验收，旧服务器部署记录属于已退役架构的历史快照，不再作为当前部署步骤。新架构需记录本次实际执行结果。
