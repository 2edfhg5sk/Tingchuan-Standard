<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="96" alt="听川应用图标">
</p>

<h1 align="center">听川</h1>

<p align="center">Android 音乐播放器 · 原签名版</p>
<p align="center">
  <a href="https://github.com/2edfhg5sk/Tingchuan-Standard/releases/latest"><strong>下载最新版本</strong></a>　·　<a href="BUILD-TINGCHUAN.md">构建指南</a>　·　<a href="docs/verification.md">版本记录</a>　·　<a href="#感谢支持">感谢支持</a>
</p>

听川基于 [Aura Player](https://github.com/ColdP/AuraPlayer) 开发。你可以从手机里的音乐开始，整理专辑和歌单，给不同录音选配歌词，也可以把正在播放的音乐投到客厅的音响上。本地播放无需登录。

| 客户端 | 系统要求 | 应用 ID | 开源许可 |
| --- | --- | --- | --- |
| 1.4.83 · 1021055 | Android 13 及以上 · arm64-v8a | `app.tingchuan.player` | [AGPL-3.0-or-later](LICENSE) |

## 功能亮点

### 整理自己的音乐库

按歌手、专辑或歌单浏览本地音乐，编辑标签，补全封面和歌词。在本地音乐、下载管理或歌单中，长按一首歌，或点右上角 **「…」→「批量管理」**，即可勾选多首歌曲，一起加入播放队列或添加到歌单。需要修改原文件时，建议先备份。

### 给不同录音选对歌词

同一首歌的录音室版和现场版，前奏可能相差几十秒。在歌词页打开 **「歌词版本」**，按歌名或歌手搜索，预览后再应用。选错了，点「自动匹配」即可恢复。你也可以在锁屏播放器、灵动歌词胶囊和逐字歌词页面之间选择适合自己的显示方式。

### 让推荐跟着听歌习惯变化

在设置中搜索 **「本机推荐与排序」**。开启后，听川会在设备上结合收藏、收听时长和近期播放记录调整推荐顺序。标记「不感兴趣」会从推荐中隐藏这首歌，原有收藏和普通歌单仍会保留。在线推荐的候选内容由对应服务提供。

### 从手机听到客厅

在 **「正在播放」→「播放设备」→「局域网投放」** 中选择同一网络内的 DLNA 接收设备。可先用自动兼容，遇到音响不支持的文件格式时再尝试兼容 WAV。支持视频的设备还可以显示电视歌词画面。转码会增加手机耗电和临时存储占用，实际效果取决于网络和接收设备。

## 1.4.83 更新

- **酷狗音乐**　平台取流时优先尝试已启用并登录的酷狗概念版。未获取到可用地址时回退普通版。两版的收藏、歌单与播放记录仍独立，「仅音源」设置继续生效。
- **搜索**　综合页可继续加载。改进 QQ 音乐歌词与歌单解析，修复酷狗、酷我和波点歌单分页。汽水音乐游客可见的内容仍受公开目录限制。
- **歌单与本地音乐**　通过歌单顶部的定位按钮找到正在播放的歌曲，优化回收站确认弹窗排版。
- **桌面与播放**　调整 1×1 自定义图标尺寸，新增快捷方式管理入口。减少播放过程中重复发送的媒体状态更新。

[查看历次更新](https://github.com/2edfhg5sk/Tingchuan-Standard/releases)

## 安装与交流

从 [GitHub Releases](https://github.com/2edfhg5sk/Tingchuan-Standard/releases) 获取 APK 和 SHA256SUMS.txt。已安装听川的用户请先确认包名与签名一致。公开源码不含原签名私钥，自行签名的安装包无法覆盖原签名版。请先备份本地数据。

**听川 QQ 交流群**　1138571704　·　[提交使用问题](https://github.com/2edfhg5sk/Tingchuan-Standard/issues)　·　[云端回写说明](docs/cloud-write.md)

## 使用与权利说明

听川是独立维护的第三方播放器。平台名称仅用于说明兼容性，未据此主张官方合作或授权。代码开源不授予音乐、歌词、封面、商标或平台接口的使用权。

**接入音乐平台前，请先核实授权范围。** 请勿绕过会员、付费、地区、访问频率或其他平台限制。跨平台匹配不会转移会员权益。请只使用获准接入的服务和音源，授权不明确时请停用相关功能。启用云端回写后，操作可能改变真实账号中的歌单和收藏。

平台方和其他权利人可通过[平台权益与整改流程](COPYRIGHT.md#平台权益与整改)反馈接口使用、内容授权、品牌标识或账号操作问题。

[免责声明](DISCLAIMER.md) · [知识产权与侵权反馈](COPYRIGHT.md) · [隐私政策](PRIVACY.md) · [用户协议](app/src/main/assets/legal/zh/user_agreement.txt) · [第三方声明](NOTICE.md)

反馈版权、署名或隐私问题前请先阅读[反馈流程](COPYRIGHT.md)。GitHub Issues 公开可见，请勿上传证件、私密授权文件、账号凭据或诊断包。

## 构建与测试

安装 Android SDK、NDK 和 CMake 后，在项目根目录执行以下命令。完整环境与配置方式见 [构建说明](BUILD-TINGCHUAN.md)。

```sh
./gradlew :app:testStandardDebugUnitTest :app:assembleStandardDebug
```

在 Windows PowerShell 中使用 `.\gradlew.bat`。根目录的三组脚本可用 Node.js 运行，详见[版本与验证记录](docs/verification.md)。

> 本仓库不包含正式签名、本机配置、账号数据、外部音源脚本或酷狗预编译服务库。未配置相关组件时，部分平台、更新和反馈功能可能不可用。请勿为安装自行构建的版本而卸载存有数据的应用。

## 源码导航

| 路径 | 内容 |
| --- | --- |
| [app/src/main/java](app/src/main/java) | 播放服务、音乐库、网络接入与界面 |
| [app/src/main/cpp](app/src/main/cpp) | USB 音频输出和动态横幅渲染 |
| [app/src/main/assets](app/src/main/assets) | 浏览器播放页、歌词页、语言资源与许可 |
| [app/src/test](app/src/test) | Android 本地单元测试 |
| [tools](tools) | 本地化和历史版本对照工具 |
| [docs/history](docs/history) | 上游多语言介绍与历史构建说明 |

## 感谢支持

谢谢你使用听川。每一条认真写下的反馈、每一次帮忙测试，都让听川变得更好。

如果听川陪你度过了喜欢的时光，也欢迎用微信扫码赞赏，支持后续开发和维护。赞赏完全自愿，不影响任何功能的使用，也不提供音乐内容或平台会员权益。

<p align="center">
  <a href="app/src/main/assets/ting_reward.png"><img src="app/src/main/assets/ting_reward.png" width="280" alt="鱼的微信赞赏码，点击查看原图"></a>
</p>

## 致谢与许可

感谢 btm_m / ColdP 及 Aura Player 贡献者。听川为独立维护的修改版本。项目沿用 [GNU AGPL v3 或更高版本](LICENSE)。第三方组件与素材各自的来源、修改和许可见 [NOTICE.md](NOTICE.md)、[应用内声明](app/src/main/assets/NOTICE) 和 [许可目录](app/src/main/assets/licenses)。请仅使用已获授权的服务、脚本和媒体。
