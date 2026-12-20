# WebVPN 使用与验收记录

1.0.8 测试版支持 WebVPN。2026 年 12 月 20 日在一加 13T（PKX110，Android API 37）上验证。使用独立的自动化测试包运行真机测试，日常使用的账号和预约保持原样。

**已实测到预约提交前。** 真机完成了学校统一认证、图书馆身份核验、首页区域汇总、自选查询、地图和时段选择、预约表单读取、查看「我的」四个栏目及重开应用恢复会话。预约写入、超时和重试保护使用模拟响应测试。尚未向学校提交真实预约，也没有取消预约、签到或修改密码。

## 第一次使用

1. 点登录卡片或「账号」页头的连接菜单，选择「WebVPN」。已登录时也可点「我的」右上角的双向箭头。初次安装默认校园网直连，以后记住上次选择。直连失败时可点「使用 WebVPN」，提交中无法切换。
2. 新用户只输入一次学号，已有账号直接沿用对应学号。应用用同一个学号登录统一认证并核对图书馆身份。首次使用 WebVPN 无需预先填写图书馆密码。
3. 输入统一认证密码，选择「同意并登录」以便下次自动登录。取消勾选「在本机加密保存统一认证密码」可仅用一次。密码留空则选择「去学校网页登录」。编辑旧绑定时，留空并成功重新绑定会移除之前保存的统一认证密码。
4. 应用在设备上用 ddddocr 识别登录验证码。每次进入认证流程最多自动提交一次。学校需要额外验证、图片识别失败或登录表单发生变化时，在学校页面继续。若图书馆单独要求登录，可在该页选择统一平台或手动输入对应的图书馆凭据。
5. 首次核对学号成功后，应用直接打开原生「布局选座」。也可切到「自选座位」按条件查询，或从「我的」选择收藏和常用座位。选好日期、座位和时段，点「下一步」进入确认页。请在确实打算预约时核对账号、日期、区域、座位和时段，再点「确认预约」。
6. 学校返回成功或结果不确定时，应用打开「我的预约」。请以学校记录为准。开始时间选了「现在」、多条记录同时匹配或缺少记录时，需要人工核对。若提示「待核对」，先刷新记录，核实清楚后再点「我已核对记录」。该按钮只解除本机的待核对状态。

## 共用界面

| 页面 | 两条线路的共同操作 |
| --- | --- |
| 首页 | 查看馆内概况、当前预约和各区域座位。点区域可打开原生地图。 |
| 选座 | 使用「自选座位」或「布局选座」，长按座位可收藏。选择时段后由本人确认预约。 |
| 我的 | 查看我的预约、收藏座位、常用座位、违约记录。收藏随学号保存在本机。常用座位由学校提供。 |
| 账号与设置 | 切换账号、修改备注、管理登录凭据与偏好。两条线路分别保存会话。 |

首页优先显示学校发布的概况。实测 WebVPN 地图和自选页没有返回这三项公开指标。应用在当天全部区域均读取完整、各类座位数相符且状态明确时，汇总空闲、使用中和已预约座位，并注明数据来源。仅限现场的座位单独列在各区域中。数据缺失时显示「—」，实际为零时显示「0」。

切换时如缺少目标线路的密码，可直接补填。取消填写会保留当前已登录的会话和页面。切换成功且学号一致时，会重新读取当前页面的数据。暂离、返回、结束使用和续约仍需校园网直连。签到需到馆并连接图书馆内部 Wi-Fi。

## 查看位置和取消预约

在「我的预约」点当前预约的「查看座位位置」、时间线上的定位图标，或打开详情点「查看座位位置」。地图会高亮预约座位。学校有时把同一楼层写两次，两种连接现在都能识别这种写法。历史日期的地图已下线时，应用会注明正在使用今天的布局。区域或座位无法唯一确定时会提示原因。

WebVPN 下，学校提供有效取消表单的待签到预约会显示「取消预约」。即使签到受网络限制，仍可打开取消确认框。点「保留预约」只会关闭弹窗。点「确认取消预约」后，应用重新核对学号、预约编号、日期、时段、座位和表单，最多发送一次请求。只有同一条学校记录变为已取消，应用才会确认取消成功。遇到结果待核对，请先刷新记录，不要重复提交。

## 登录、退出和异常恢复

- 每个学号单独绑定统一认证身份。图书馆密码和统一认证密码分别存储，账号、会话及待核对的预约信息通过 Android Keystore 管理的密钥在本机加密保存。
- 两条线路各自保留会话。启动和切换时先验证会话。会话过期且开启「设置 → 自动恢复登录」并保存了密码时，应用尝试重新认证。若刚恢复又失效，应用提示手动登录。WebVPN 下即使直连开启了失败换号，也不会自动切换账号。
- 学校网页仅在认证阶段使用。原生客户端从 443 地图地址取得适用的会话，再次请求地图并核对学号后才保存绑定。学号不符时停止操作。再次认证会清理临时网页的登录状态。
- 「退出登录」清除本机该学号两条线路的会话并暂停自动登录，保留已保存的凭据。删除账号时同时删除绑定、凭据和待核对记录。若有结果未明的预约，请先完成核对。
- **提交前过期**时，本次运行中保留选择。重新认证后复查原学号、日期、区域、座位编号、可用状态和时段。自选和收藏即使尚未打开地图，也会尝试匹配唯一的区域。区域重名或原选项失效时需要重新选择，仍然有效也需要再次确认。
- **提交前检查**包括重新读取起止时段、「我的预约」和预约表单。遇到已有匹配记录、无法解析的记录、身份不符、校验字段缺失或不支持的表单地址，应用停止提交，仍可使用可读的查询功能。
- **发出请求后**不自动重发。发出前加密记录日期、区域、座位和时段，保留待核对状态，但不保存可重发的表单或验证码凭证。遇到超时、网关错误或跳回登录页面，下次进入同一 WebVPN 账号先查预约记录。只有唯一匹配的待签到记录才显示「已在我的预约中核对成功」。学校明确拒绝时显示原因。

## 校外入口的只读对照

本次测试先打开 [学校 WebVPN](https://door.bucea.edu.cn/)，通过 `sso.bucea.edu.cn` 统一认证后回到学校门户，再进入 [443 布局选座](https://https-library-bucea-edu-cn-443.door.bucea.edu.cn/seat/map)。若图书馆显示登录页，选择「从统一平台登录」后可进入地图。本次测试账号无需再输入图书馆密码。其他账号是否需要额外认证取决于学校。

在已登录的浏览器中，[80 入口](https://http-library-bucea-edu-cn-80.door.bucea.edu.cn/seat/) 经重定向到达同一个 443 地图。应用只使用 443 入口，不会自动在两个入口之间切换。网页外观存在差异，所测地图、时段、表单和记录可复用原生解析逻辑。登录跳转、会话交接以及身份检查需要单独处理。

下表路径均以 443 代理的 `/seat` 为前缀。样本数量随日期、区域和剩余时段而变化。

| 步骤 | 只读请求 | 实测重点 |
| --- | --- | --- |
| 核对身份和日期 | `GET /map` | 使用 `#sysUsername` 和退出链接核对登录，样本有 2 个日期 |
| 区域 | `GET /mapBook/mapSummary?date=…` | 读取区域编号和名称，样本有 7 个区域 |
| 布局 | `GET /mapBook/getSeatsByRoom?room=…&date=…` | 一个样本区域包含 292 个座位，区分可用、占用和仅限现场 |
| 首页 | `GET /map`、`GET /mapBook/mapSummary`、`GET /mapBook/getSeatsByRoom` | 一次真机回归完整读取当天 7 个区域，未知状态 0，界面显示区域汇总 |
| 自选座位 | `GET /self`、`GET /freeBook/ajaxGetRooms`、`GET /freeBook/ajaxSearch` | 在原生界面从布局切到自选，按馆舍和区域查询并核对结果加载完成 |
| 常用座位和违约 | `GET /freeBook/fav`、`GET /user/violations` | 读取列表并检查页面结构。收藏座位来自按学号隔离的本地存储 |
| 开始时间 | `GET /freeBook/ajaxGetTime?id=…&date=…` | 读取指定座位和日期的选项，样本有 30 项 |
| 结束时间 | `GET /apiExtend/getEndTime?start=…&seat=…&date=…` | 按选择的开始时间读取，样本有 16 项 |
| 预约准备 | `GET /self` | 核对学号及唯一的 `reserveForm`，确认存在 `SYNCHRONIZER_TOKEN` 及 `SYNCHRONIZER_URI=/seat/self`。观察到表单指向 `POST /seat/apiExtend/resSpecial`，未执行 |
| 我的预约 | `GET /history?type=SEAT` | 此页没有 `#sysUsername`，沿用已验证会话，检查 `.myReserveList` 结构。实测已有预约可打开正确地图并高亮座位 |
| 取消准备 | `GET /self`、`GET /history?type=SEAT` | 观察到学校提供 `POST /seat/reservation/cancel` 表单，包含预约编号及两个校验字段。实测按钮可用，未提交 |

## 测试与构建

在项目根目录运行以下命令，即可构建应用并复核两种构建类型的单元测试和静态检查。

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease \
  :app:testDebugUnitTest :app:testReleaseUnitTest :app:lintDebug :app:lintRelease
```

体验版和自动化测试包使用不同的应用 ID。常规、体验和测试用的 Debug 构建共用 APK 输出路径，每次构建后先确认实际包名再安装。供日常体验的「选座调试版」使用 `cn.edu.bucea.library.sandbox`。

```sh
./gradlew -PisolatedDebug=true :app:assembleDebug
```

运行自动化测试时使用 `-PisolatedDebug=qa` 构建无桌面入口的 `.sandbox.instrumented` 包及其测试包，避免打断日常使用的登录会话。下例使用默认 ADB 服务。若使用独立服务，请在 `adb` 后加对应的 `-P` 端口参数。

```sh
./gradlew -PisolatedDebug=qa :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w \
  -e class cn.edu.bucea.library.AccountSessionInstrumentedTest \
  cn.edu.bucea.library.sandbox.instrumented.test/androidx.test.runner.AndroidJUnitRunner
```

运行隔离包的更新校验和下载测试前，先执行 `python3 tools/create_update_test_fixtures.py --sdk "$ANDROID_HOME" --isolated-qa`，再构建测试 APK。测试样本按包名分别生成。

### 1.0.8 验证结果

最终构建和设备结果见 [1.0.8 测试版发布验证](RELEASE_VALIDATION_1.0.8-beta.1.md)。

- 真机功能回归覆盖账号、地图、预约、更新下载、签名校验和界面交互。另行运行 3 项学校联网检查。界面测试包括已登录首页内容一致、两种选座模式切换、四个栏目和连接菜单，在 320dp 宽、1.6 倍字体下复核布局。
- [WebVpnCancellationTest](../app/src/test/java/cn/edu/bucea/library/data/WebVpnCancellationTest.kt) 覆盖取消表单、身份和预约变化、并发点击、回读结果、网络中断与明确拒绝。[ReservationMapTargetTest](../app/src/test/java/cn/edu/bucea/library/data/ReservationMapTargetTest.kt) 覆盖两种连接下的新版区域列表、重复楼层、同名区域和历史布局。
- [WebVpnReservationTest](../app/src/test/java/cn/edu/bucea/library/data/WebVpnReservationTest.kt) 和 [AccountSessionInstrumentedTest](../app/src/androidTest/java/cn/edu/bucea/library/AccountSessionInstrumentedTest.kt) 使用模拟响应覆盖成功回读、过期重登、重复记录、异常表单、超时、中断后恢复、网关错误和明确拒绝。它们不向学校提交预约。
- [LiveWebVpnReadOnlyTest](../app/src/androidTest/java/cn/edu/bucea/library/LiveWebVpnReadOnlyTest.kt) 仅允许在未配置账号的自动化测试包中显式开启联网检查。测试登录数据一次性读入，不放在命令行参数、测试资源或仓库中。完整界面验证在选择时段后关闭面板，继续检查自选、我的四个栏目、取消切换后保留会话、首页汇总和重启恢复。实测一次学校认证响应超时，单独复查门户并重新登录后通过。全程未点击提交预约。

## 首次真实预约的验收

请仅在确有到馆计划时由本人发起一次预约。完成后检查「我的预约」中是否只有一条符合本人学号、日期、区域、座位、开始和结束时间的有效记录，重开应用后再次核对。若收到超时或网关错误，先查学校记录，结果不明时不要重复提交。反馈问题时只需提供发生步骤、提示文字和大致时间，请勿提供密码、会话、校验令牌或带个人信息的截图。
