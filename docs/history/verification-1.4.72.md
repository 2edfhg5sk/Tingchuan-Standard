# 1.4.72 公开源码验证记录

本次从听川原签名版 1.4.72（1021044）的交付快照整理，使用 JDK 21、Gradle 9.6.1、Android SDK 37.2、NDK 26.1.10909125 和 CMake 3.22.1。验证时没有填入可选客户端参数或发布签名。配置方式见[构建指南](../../BUILD-TINGCHUAN.md)。

## 本地构建

| 项目 | 结果 |
| --- | --- |
| 调试构建 | 通过，包名为 `app.tingchuan.player.debug` |
| 发布构建 | 通过，包名为 `app.tingchuan.player`，输出未签名 APK |
| Android 单元测试 | 254 套，共 1,650 项，1,649 项通过，1 项跳过，0 失败，0 错误 |
| Node.js | [test-source56.cjs](../../test-source56.cjs)、[test-source57.cjs](../../test-source57.cjs)、[test-source58.cjs](../../test-source58.cjs) 均通过 |

`CommentsParseTest.kugouSignatureMatchesReferenceVector` 需要本地客户端参数，未配置时跳过。使用虚构值运行的同路径测试已通过。测试未连接个人账号或实体音响。

## 代码范围

- 正式应用 ID 与原签名版一致。客户端参数通过本地配置注入，仓库不含签名材料、个人日志、模拟器测试入口及缺少对应源码的第三方预编译服务库。缺少组件时相关平台功能受限。
- 公开仓库保留版权反馈入口、三语法律文档和本地测试数据。调试及发布构建均使用正式词幕接入代码。未设置更新服务参数时默认关闭自动更新。
- 构建后核对了包名、版本、压缩包完整性、原生库、项目资源和新增的投放菜单。未将构建产物上传到源码仓库。
- 1.4.72 使用当前的音源桥接实现及三组配套脚本。旧适配器和旧版测试可通过 [1.4.46 提交](https://github.com/2edfhg5sk/Tingchuan-Standard/tree/2ab985df25c1ae31b22144f3c65af4866ab6b9ab) 查阅，旧版结果见[历史验证记录](verification-1.4.46.md)。
