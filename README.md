<p align="center">
  <img src="website/assets/icon.png" width="88" alt="北建大图书馆选座图标">
</p>

<h1 align="center">北建大图书馆选座</h1>

<p align="center">看看馆内情况，找个喜欢的位置，安心学习。</p>

<p align="center">
  <a href="https://library.miofelix.com/">访问官网</a> ·
  <a href="https://library.miofelix.com/#download">下载安装</a> ·
  <a href="https://github.com/miofelix/bucea-library-seat/releases">GitHub 备用下载</a>
</p>

<p align="center">
  测试版 v1.0.7-beta.1 · <a href="docs/releases/1.0.7.md">更新说明</a> ｜ 正式版 v1.0.6 · <a href="docs/releases/1.0.6.md">更新说明</a>
</p>

这是北京建筑大学图书馆的**非官方客户端**，为同学们提供更方便的选座与预约体验。

## 日常选座，少几步操作

- **先看馆内情况**：查看馆内概况与各区域座位占用情况。
- **按习惯找座位**：自选座位、布局选座自由切换，支持日期、时段、电源与靠窗筛选。
- **收藏常坐的位置**：长按座位收藏，下次直接选择日期与时段预约。
- **管理自己的预约**：查看预约与违约记录，取消预约，连接馆内 Wi-Fi 后签到。
- **登录更省心**：支持多账号、自动识别验证码与恢复登录。
- **选个喜欢的颜色**：原生简洁界面，提供建大紫等六种主题。

## 安装与使用

多数手机选择 **ARM64 版**；不确定时选择**通用版**。其他架构可在官网下载区选择，安装一个 APK 即可。

| 系统          | 支持情况                                                   |
| ------------- | ---------------------------------------------------------- |
| Android       | Android 8.0 及以上                                         |
| 鸿蒙          | 兼容 Android APK 的设备可尝试安装；HarmonyOS NEXT 暂不支持 |
| iPhone（iOS） | 暂不支持                                                   |

上方已发布版本需要可访问图书馆服务器的校园网络。签到仍需到馆并连接**图书馆内部 Wi-Fi**。

当前开发分支新增了 **WebVPN**。首次打开默认校园网直连，可在登录页、「我的」或「账号」手动切换。绑定学校统一认证账号后，应用会核对图书馆学号并进入原生布局选座。选好时段后由本人确认，随后在「我的预约」核对记录。自选筛选、收藏、取消等功能暂限直连。

本分支已实测校外登录、地图、时段、预约表单和记录读取。真实预约提交尚待本人确认验收。详见 [WebVPN 使用与测试记录](docs/WEBVPN.md)。

账号密码和登录信息加密保存在本机，验证码也在设备上识别。

## 一起把它变得更好

遇到问题或有好主意，欢迎提交 [GitHub Issue](https://github.com/miofelix/bucea-library-seat/issues)，或加入 **QQ 交流群：1109482748**。

## 贡献者

感谢每一位为本项目贡献代码的同学：

<a href="https://github.com/miofelix/bucea-library-seat/graphs/contributors">
  <img src="https://contrib.rocks/image?repo=miofelix/bucea-library-seat" alt="bucea-library-seat 贡献者" />
</a>

## 开源许可

本项目原创代码采用 [MIT 许可证](LICENSE)，第三方组件与模型遵循各自许可，详见[第三方声明](THIRD_PARTY_NOTICES.md)。
