# 听川 1.4.32 / 1020095 · Standard

这是修改版的 Android 客户端工程。README 和 NOTICE 中的历史版本名、原项目介绍及署名予以保留，不代表当前发行内容。标准版以本地 Aura 1.0.2 和原安装包行为为对照，另见 STANDARD.md；同步版为包含穿戴通信的手机端，不是手表端安装包。两者仅选装一个。

1. 使用 JDK 17 或项目兼容版本，配置 Android SDK、NDK 和 CMake，具体版本参考 app/build.gradle.kts 及 Gradle Wrapper。按本机路径创建 local.properties，或设置 ANDROID_HOME。
2. 在根目录运行 gradlew.bat :app:testStandardDebugUnitTest :app:assembleStandardDebug。项目根目录 test-*.cjs 可使用 Node 逐个执行。标准版的版本对照检查需另外准备原包和两个快照，见 STANDARD.md。
3. 正式签名采用环境变量 RELEASE_STORE_FILE、RELEASE_STORE_PASSWORD、RELEASE_KEY_ALIAS 和 RELEASE_KEY_PASSWORD，运行 gradlew.bat :app:assembleStandardRelease。自行签名不能直接覆盖已有其他签名安装。不要把签名、账号或用户脚本提交到仓库。
4. 只提供客户端编译所需源码、资源、开源许可、单测和 JS 回归夹具，不含用户数据、第三方测试音源、私钥、原 APK 或模拟器探针。第三方服务不是随附组件，不保证可用。修改范围和测试限制见同一交付目录的报告。
