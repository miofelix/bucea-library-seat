# 1.0.8-beta.1 发布验证

2026 年 12 月 20 日，[1.0.8 测试版](https://github.com/miofelix/bucea-library-seat/releases/tag/v1.0.8-beta.1)已发布。包名 `cn.edu.bucea.library`，版本号 `22`，最低 Android 8.0（API 26），目标 API 35。用户说明见 [1.0.8 更新说明](releases/1.0.8.md) 和 [WebVPN 使用与验收记录](WEBVPN.md)。

## 预约功能

- 在一加 13T（PKX110，API 37）上以隔离包完成 3 项 WebVPN 联网只读检查。覆盖学校认证、图书馆学号核对、会话恢复、原生地图、时段、表单、首页七个区域和「我的」查询。
- 从一条真实待签到预约打开地图，确认预约座位高亮。校方记录包含重复的楼层描述。修复后两种连接使用相同的位置匹配逻辑，并在多个区域或座位符合时提示无法唯一定位。
- 实测学校提供了取消表单。签到受网络限制时，「取消预约」仍可用。没有在真实账号上确认取消。模拟响应验证了正常取消、重复编号、身份或座位变化、无效表单、超时和回读结果。请求结果不明时禁止自动重发。
- 当前网络无法直连学校图书馆服务。直连的区域、座位和预约操作使用测试数据验证。本轮未向学校提交预约、取消、签到、暂离、返回、续约、结束使用或密码更改。馆内网络行为仍需在馆内验证。

## 构建与回归

| 检查 | 最终结果 |
| --- | --- |
| Debug / Release 构建和 `:app:check` | 132 个任务重新执行成功，含两个版本的单元测试和 Lint |
| JVM 单元测试 | Debug 193 项，Release 193 项，均通过 |
| Android 真机自动化 | 144 项功能及应用更新测试和 47 项界面测试通过，合计 191 项 |
| Python 与 JavaScript | 44 项发布工具测试、14 项网站测试通过，`node --check website/script.js` 通过 |
| Lint | Debug 0 错误、39 警告，Release 0 错误、40 警告 |

测试过程中修正了大字体下滚动前后坐标混用的问题。收藏预约测试曾在时间弹窗退出时提前点击，改为等待窗口空闲后再操作。联网只读测试遇到后台连接中断，切到前台执行后通过。最终重新运行完整的离线测试集。真机的日常安装包保持原版本，临时测试包已移除。

## 签名与升级

使用 OpenJDK 17 和 `:app:stageBetaApk` 构建通用包及四个独立架构包。逐个核对应用 ID、版本、SDK、架构、非调试状态和签名。签名证书 SHA-256 为 `211ec3718b18fe7bfd4d955be4a035c1ec778cf7728fdfa996f6b476adf14801`，与旧版一致。

| 文件 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `BUCEA-Library-Seat-v1.0.8.apk` | 55776338 | `0d85b869ae77ef07a1f32fbd8bb74b91438a895c24f406b80f580835f614331d` |
| `BUCEA-Library-Seat-v1.0.8-arm64-v8a.apk` | 34059859 | `c158165ec5707e18a8a8fbfa5341896dc053b5cafb132a624730bbdebc3097d9` |
| `BUCEA-Library-Seat-v1.0.8-armeabi-v7a.apk` | 33494665 | `79f14126fc96c4f84bc0d7c51c4539d7484ce5ae7884d12f0bf74b7c8d18956d` |
| `BUCEA-Library-Seat-v1.0.8-x86.apk` | 35314797 | `5bcb10b661f1cc00eff57fd48442fd35d49d974f7a7fefb2e2af3e2e41376856` |
| `BUCEA-Library-Seat-v1.0.8-x86_64.apk` | 35302710 | `cc0b862c7cdf6aeab7c5a8357b7ee10510bc80a0aae5ad7d87efb43f7117e232` |

| 隔离模拟器 | 初始签名版本 | 首轮覆盖安装 | 发布后从旧版 App 实际下载 |
| --- | --- | --- | --- |
| Android 8.0 / API 26 | 1.0.6 正式版，20 | 1.0.8 ARM64 包 | 1.0.8 ARM64 包 |
| Android 15 / API 35 | 1.0.7 测试版，21 | 1.0.8 通用包 | 1.0.8 ARM64 包 |

1. 首轮验证覆盖安装前后首次安装时间、主题、启动图标、登录偏好及测试数据摘要一致。两个系统均能启动、切换访问方式并打开仅含一个学号输入框的 WebVPN 登录页。在 API 26 上还验证了终止进程后重启保留访问方式。模拟器中未录入真实账号。
2. 发布后重新安装两个旧版，手动检查更新，均显示「发现新版本 1.0.8（测试版）」和 32.5 MB。使用系统下载管理器完成公网下载。验收程序确认任务为 `READY`，应用内安装文件的大小和摘要匹配 ARM64 成品。
3. 在两个模拟器上使用 ADB 覆盖安装独立从公网下载的同一 ARM64 包。确认安装文件与 App 下载的文件摘要一致，旧偏好保留，应用启动后清除了更新记录、下载文件和安装临时文件。再次检查均显示「已是最新版本」。本轮没有在个人手机上覆盖安装，也没有通过系统安装确认页执行安装。

## 发布与公网下载

- 合并提交 `6f35872`，发布标签 `v1.0.8-beta.1` 指向 [`c4127ee`](https://github.com/miofelix/bucea-library-seat/commit/c4127ee0906edbfe70bc50d88645c7409a59c264)。GitHub Release ID 为 `489922702`，类型为 Pre-release，最新正式版仍为 1.0.6。
- [发布工作流](https://github.com/miofelix/bucea-library-seat/actions/runs/50614571458)的 `publish` 和 `website` 均成功。GitHub 七个附件的 SHA-256 与本地一致，下载的 `update.json` 和 `SHA256SUMS` 逐字节一致。
- [Android 更新清单](https://download.miofelix.com/bucea-library-seat/updates/latest.json)与[官网元数据](https://download.miofelix.com/bucea-library-seat/releases/latest.json)的版本、发布 ID、测试版标记和五个文件的链接、大小、摘要及资产 ID 均匹配。测试版与正式版共用更新清单，旧版用户可以在「设置 → 应用更新」手动检查。
- 五个公网 APK 均支持 HEAD 和首段 Range 请求。完整 GET 均返回 200，无重定向，逐一按本地 `SHA256SUMS` 校验通过。
- [官网](https://library.miofelix.com/)、[Cloudflare Pages](https://bucea-library-seat-website.pages.dev/) 和 [GitHub Pages 镜像](https://miofelix.github.io/bucea-library-seat/) 均显示 1.0.8 测试版。三站首页和 `release.json` 分别逐字节一致，五个下载链接均与 R2 元数据相符，开源许可页可以打开。
- 首轮部署后，GitHub Pages 的归档已经是 1.0.8，公网仍显示 1.0.7。推送代码与发布测试版的两次部署使用了同一提交。提交验收记录后，从 `7705d35` [重新部署网站](https://github.com/miofelix/bucea-library-seat/actions/runs/50615106403)，直接访问镜像首页和下载元数据复核通过。期间没有修改发布标签、安装包或更新清单。
