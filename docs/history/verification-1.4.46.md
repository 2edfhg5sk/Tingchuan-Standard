# 1.4.46 源码验证记录

本次整理针对听川独立版 1.4.46（1021018）。测试机使用 Windows、JDK 21、Gradle 9.6.1，按单进程任务顺序离线验证。Wrapper 首次下载时遇到本机 TLS 证书链错误，测试改用本机已安装的同版本 Gradle。仓库内的 Wrapper JAR 与该发行包内置文件一致。

## Android 测试

公开版执行 `:app:assembleStandardDebug` 成功。调试包仅用于本地构建验证。

- 整理前的客户端副本执行 `:app:testStandardDebugUnitTest`，1,245 项通过。
- 公开版在未配置可选客户端参数的情况下运行同一任务。1,246 项中 1,245 项通过，1 项跳过，无失败或错误。
- 原有的 `CommentsParseTest.kugouSignatureMatchesReferenceVector` 需要原客户端参数。保留该用例，缺少配置时跳过。新增一项以固定虚构值运行的测试，用于验证同一处理逻辑。

## 云端回写更新

更新后再次执行 `:app:testStandardDebugUnitTest`，178 个测试套件共 1,252 项，1,251 项通过，1 项因缺少可选参数跳过。新增的 6 项 `PlaylistWriteTest` 全部通过。两项检查源码结构的旧断言已随写入判断和酷我收藏实现更新。

验证范围和手动核对入口见[云端回写](https://github.com/2edfhg5sk/Tingchuan-Standard/blob/2ab985df25c1ae31b22144f3c65af4866ab6b9ab/docs/cloud-write.md)。测试未访问真实账号的收藏或歌单，也未在设备上操作播放器。以下 JavaScript 结果来自首次整理，本轮未改动脚本。

## JavaScript 测试

根目录的 17 个脚本中，15 个通过。以下两项在整理前后的结果一致。

| 脚本 | 观察结果 |
| --- | --- |
| [test-http267.cjs](https://github.com/2edfhg5sk/Tingchuan-Standard/blob/2ab985df25c1ae31b22144f3c65af4866ab6b9ab/test-http267.cjs) | 第 31 行期望明文 POST 在 JavaScript 层被拒绝，实际有一项进入待处理队列。 |
| [test-source267.cjs](https://github.com/2edfhg5sk/Tingchuan-Standard/blob/2ab985df25c1ae31b22144f3c65af4866ab6b9ab/test-source267.cjs) | 第 24 行期望特定请求头返回 `source_http_auth`，实际返回 `source_config`。 |

脚本使用本地模拟环境，排队不代表已发出网络请求。Android 侧还在 [FusionScript.kt](https://github.com/2edfhg5sk/Tingchuan-Standard/blob/2ab985df25c1ae31b22144f3c65af4866ab6b9ab/app/src/main/java/btm/m/auraplayer/data/FusionScript.kt) 中调用 [SourceRepair.httpAllowed](https://github.com/2edfhg5sk/Tingchuan-Standard/blob/2ab985df25c1ae31b22144f3c65af4866ab6b9ab/app/src/main/java/btm/m/auraplayer/data/SourceRepair.kt) 核对明文请求。此次保留原适配器、原生 HTTP 规则和原测试断言。

本次未进行实体设备、账号登录、在线服务、投屏或发布签名验证。
