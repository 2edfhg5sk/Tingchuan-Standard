# 构建听川原签名版对应的公开源码

版本和包名以 [应用构建配置](app/build.gradle.kts) 为准。1.4.72 使用 `standard` 产品变种。正式包名为 `app.tingchuan.player`，调试包名为 `app.tingchuan.player.debug`。两者可以共存。

## 环境

- JDK 17 或兼容版本。此次单测使用 JDK 21 和 Gradle 9.6.1。
- Android SDK 37.2、Build Tools 37.0.0。USB 音频和动态横幅模块使用 C++17，准备 CMake 3.22.1 和 Android NDK。整理环境安装的是 NDK 26.1.10909125。
- 可选的 Node.js 用于运行根目录下的 `test-*.cjs`。
- 用 Android Studio 打开工程，或设置 `ANDROID_HOME`。需要指定本机路径时，在根目录新建 `local.properties`，按实际位置填写 `sdk.dir` 和 `ndk.dir`。第一次构建需要下载 Gradle 和依赖。

## 本地构建

Windows PowerShell

```powershell
.\gradlew.bat :app:testStandardDebugUnitTest
.\gradlew.bat :app:assembleStandardDebug
Get-ChildItem -File test-*.cjs | ForEach-Object {
    node $_.FullName
    if ($LASTEXITCODE) { Write-Warning $_.Name }
}
```

Linux 或 macOS

```sh
./gradlew :app:testStandardDebugUnitTest
./gradlew :app:assembleStandardDebug
for test in test-*.cjs; do
  node "$test" || echo "Failed $test"
done
```

调试包输出到 `app/build/outputs/apk/standard/debug/`。内存有限时可以为 Gradle 追加 `--no-daemon --max-workers=1`。测试范围及已知失败详见 [验证记录](docs/verification.md)。

## 可选组件与客户端参数

默认配置支持编译客户端代码。下列参数在本机的 `local.properties` 中按需要设置，缺省为空。只使用获授权的客户端配置，取值仅支持英文字母、数字、下划线和短横线，最长 128 个字符。这些字段会进入构建出的应用，不能用于保存服务端秘密、个人令牌或密码。

| 字段 | 使用范围 |
| --- | --- |
| `TING_UPDATE_CODE` | 更新与反馈服务的分享码。未提供时默认关闭自动更新 |
| `KG_SIGN_KEY`、`KG_CODE`、`KG_MID` | 酷狗请求与评论 |
| `KG_CONCEPT_KEY`、`KG_RF` | 酷狗部分接口 |
| `KG_AUDIO_KEY` | 酷狗音乐普通账号的播放参数，未提供时停用这一路径 |
| `KW_Q36` | 酷我部分账号接口 |

- 酷狗本机服务的 Kotlin 接口已保留。原工程只有 `libkugou_server.so`，未提供对应 Rust 源码，公开仓库不分发此二进制。需要该功能时，请自行准备获授权且接口匹配的 arm64-v8a 构建，放入 `app/src/main/jniLibs/arm64-v8a/`。缺少它时依赖此服务的功能不可用，来源记录见 [NOTICE.md](NOTICE.md)。
- 默认使用 `app/src/noDouyin`。需要抖音 SDK 时，在用户级 Gradle 属性中配置自己的 `douyinClientKey` 并按平台要求完成应用注册。
- 历史对照工具还需原版安装包和上游快照。它们不参与常规构建，仓库也不分发这些材料。

## 公开源码范围

这份代码基于 1.4.72 原签名版工作副本整理，保留公开仓库的版权反馈入口和多语言法律文档。构建使用正式的词幕接入代码。仓库不含日常开发用的模拟器入口、音频测试文件、个人诊断记录或额外包名的构建选项。应用、Gradle 插件和第三方在线服务是不同的交付物。缺省配置可用于编译和本地功能测试，无法据此复刻原签名 APK 或保证所有平台可用。

## 接入与分发前核对

- 按平台、功能和发行范围分别核实接入资格。仅填写有权用于本应用的参数，缺少许可时保留空值。请勿提取或复用其他客户端的凭据。
- 核对默认联网行为，包括预取、跨平台匹配及听歌记录上报。网易云听歌记录上报默认开启，登录并启用云端功能后可能发送记录。详见[隐私政策](PRIVACY.md)。
- 使用模拟数据测试拒绝访问、限流、缺少权限和账号切换。无法确认授权的接入应暂停分发。发布前核对第三方许可与署名，不要打包账号、未经授权的音源或媒体。
- 如收到平台异议，按[平台权益与整改流程](COPYRIGHT.md#平台权益与整改)定位受影响的功能和发行版本。

## 自行签名

仓库只提供构建逻辑，不附带发布者的签名材料。使用你自己的密钥，在本地环境设置 `RELEASE_STORE_FILE`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS` 和 `RELEASE_KEY_PASSWORD`，运行 `:app:assembleStandardRelease`。不要将签名文件、口令或本机配置提交到 Git。不同签名的 APK 无法直接覆盖已有应用。
