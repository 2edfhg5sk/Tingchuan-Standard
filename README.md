<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="96" alt="听川应用图标">
</p>

<h1 align="center">听川 · Android 独立版</h1>

<p align="center">本地音乐管理、跨平台搜索、逐字歌词与大屏播放</p>

本仓库维护听川独立版的 Android 客户端源码，基于 [Aura Player](https://github.com/ColdP/AuraPlayer) 修改。当前源码版本为 **1.4.46（1021018）**。项目使用 `standard` 构建变体，独立版由应用 ID `app.tingchuan.player` 区分。

| 运行环境 | 构建环境 | 许可 |
| --- | --- | --- |
| Android 13 及以上 · arm64-v8a | JDK 17+ · Gradle 9.6.1 · Android SDK 37.2 | [AGPL-3.0-or-later](LICENSE) |

## 使用与权利说明

听川是独立维护的第三方播放器。平台名称仅用于说明兼容性，未据此主张官方合作或授权。代码开源不授予音乐、歌词、封面、商标或平台接口的使用权。

**接入音乐平台前，请先核实授权范围。** 请勿绕过会员、付费、地区、访问频率或其他平台限制。跨平台匹配不会转移会员权益。请只使用获准接入的服务和音源，授权不明确时请停用相关功能。启用云端回写后，操作可能改变真实账号中的歌单和收藏。

平台方和其他权利人可通过[平台权益与整改流程](COPYRIGHT.md#平台权益与整改)反馈接口使用、内容授权、品牌标识或账号操作问题。

[免责声明](DISCLAIMER.md) · [知识产权与侵权反馈](COPYRIGHT.md) · [隐私政策](PRIVACY.md) · [用户协议](app/src/main/assets/legal/zh/user_agreement.txt) · [第三方声明](NOTICE.md)

反馈版权、署名或隐私问题前请先阅读[反馈流程](COPYRIGHT.md)。GitHub Issues 公开可见，请勿上传证件、私密授权文件、账号凭据或诊断包。

## 可以从哪里开始

- **本地音乐**　浏览歌曲、歌手、专辑和播放列表，管理标签、封面与歌词。
- **正在播放**　使用 Coverflow、方形或平铺封面，调整歌词主题、字号、逐字效果与倒影文字。
- **播放设备**　通过浏览器播放页或 DLNA 投放，在支持视频的设备上使用电视歌词画面。
- **在线音乐**　按平台检索与管理内容。各项功能取决于服务可用性、账号权限和自行配置的客户端参数。
- **[云端回写](docs/cloud-write.md)**　查看各平台支持的操作、确认提示和限制。

## 构建与测试

安装 Android SDK、NDK 和 CMake 后，在项目根目录执行以下命令。完整环境与配置方式见 [构建说明](BUILD-TINGCHUAN.md)。

```sh
./gradlew :app:testStandardDebugUnitTest :app:assembleStandardDebug
```

在 Windows PowerShell 中使用 `.\gradlew.bat`。JavaScript 测试可用 Node.js 逐项执行，当前已知的两项失败见 [测试记录](docs/verification.md)。

> 本仓库不包含正式签名、本机配置、账号数据、外部音源脚本或酷狗预编译服务库。未配置相关组件时，部分平台、更新和反馈功能可能不可用。请勿为安装自行构建的版本而卸载存有数据的应用。

## 源码导航

| 路径 | 内容 |
| --- | --- |
| [app/src/main/java](app/src/main/java) | 播放服务、音乐库、网络接入与界面 |
| [app/src/main/cpp](app/src/main/cpp) | USB 音频输出 |
| [app/src/main/assets](app/src/main/assets) | 浏览器播放页、歌词页、语言资源与许可 |
| [app/src/test](app/src/test) | Android 本地单元测试 |
| [tools](tools) | 本地化和历史版本对照工具 |
| [docs/history](docs/history) | 上游多语言介绍与历史构建说明 |

## 致谢与许可

感谢 btm_m / ColdP 及 Aura Player 贡献者。听川为独立维护的修改版本。项目沿用 [GNU AGPL v3 或更高版本](LICENSE)。第三方组件与素材各自的来源、修改和许可见 [NOTICE.md](NOTICE.md)、[应用内声明](app/src/main/assets/NOTICE) 和 [许可目录](app/src/main/assets/licenses)。请仅使用已获授权的服务、脚本和媒体。
