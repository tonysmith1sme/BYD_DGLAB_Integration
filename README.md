# BYD DG-LAB Integration 2.0

通过 BYD 车机或 GPS 车速，控制 DG-LAB 双通道的强度、频率与波形的 Android 应用。支持 DG-LAB 4 APP 的 V4 WebSocket 协议，以及平板横竖屏布局。

请在停车状态下设置和测试，请勿在驾驶过程中操作或用于主驾驶。

## 下载与安装

从本仓库 Releases 下载 `BYD_DGLAB_Integration-2.0.apk`。

- 应用版本：`2.0`，版本代码：`20`。
- 支持 Android 7.1 / API 25 及以上；BYD ADB 取速需要 Android 8.0 / API 26 及以上。
- 本次发布沿用测试版调试签名，包名为 `com.byd.dglab.integration.debug`，可覆盖签名相同的旧测试版。正式版包名为 `com.byd.dglab.integration`，与测试版分别安装。

## 手机连接

1. 手机与车机或平板连接到可互相访问的网络。
2. 在本应用填写 `ws://0.0.0.0:9999`，启动服务；应用会选择本机局域网地址生成二维码。也可明确填写 `ws://车机或平板IP:9999`。
3. 使用 DG-LAB 4 APP 的 Socket 功能扫描当前二维码。DG-LAB 4.2.7 已验证可完成握手、设备查询和波形任务往返。
4. 在手机 APP 中连接 COYOTE 3.0 设备，检查 A/B 通道静音状态及强度限制。
5. 在本应用选择车速来源、倍率、波形预设和持续时间。

手机主动连接车机或平板上的 WebSocket 服务，车机或平板发送控制命令；地址填写运行本应用的设备 IP。可使用自定义路径，例如 `ws://192.168.1.10:9999/v4/`。

停止并重启服务会生成新的控制端 ID，手机应重新扫描当前二维码。出现 `controller_not_found` 时，检查是否使用了旧二维码。

当前输出支持 COYOTE 3.0，固定到首次选中的可用设备。需要切换目标设备时，停止并重启服务，再重新配对。

## 车速来源

| 模式 | 行为 |
| --- | --- |
| GPS | 使用有效的定位车速，需要定位权限和可用的 GPS 提供器 |
| 自动 | 优先读取 BYD 车速，不可用时使用有效的 GPS 数据 |
| BYD | 仅读取车机速度，不可用时显示“—” |

BYD 取速采用 `byd-speed` 的读取方式：通过授权的本机 TCP ADB 启动读取进程，再反射调用车机自带 BYD SDK。编译不需要另行提供 BYD SDK JAR。

在“权限与车速读取”中测试连接和读取。默认目标是车机自身 `127.0.0.1:5555`；车机需要开启 TCP ADB，并允许相应的 ADB 授权请求。“读取设置”可修改端口与 JSON 读取参数，“SDK 自动探测”可恢复默认参数。

“通过 Root 自动授权”为可选的权限操作。BYD 取速使用授权 ADB，ADB 私钥保存在应用的非备份目录中。

## 波形与控制

- A/B 通道分别选择波形预设，播放时长可设置为 1～30 秒。
- 上报倍率调整车速映射结果；降低发送频率开关控制波形重复发送。
- 强度根据设备回报计算增减量，并遵守手机上报的通道静音状态及强度上限。
- 停止联动或车速不可用时，清理所选设备任务并请求双通道归零；网络断开后无法保证命令送达。
- 手机返回波形任务 `completed` 表示任务完成，不代表已验证实际硬件输出。

## 平板界面与日志

平板使用同一套控件：宽屏显示监控、波形、连接三栏；较窄时监控与波形合并为一栏，连接控制保留独立一栏。各栏可滚动。

横竖屏切换保留当前连接、二维码、日志和未提交输入。日志默认收起，点击“查看日志”打开当前快照，重新打开可查看后续内容。日志记录最初的协议收发、连接异常、关闭码和断开原因。屏幕旋转保留仅针对当前应用会话；进程终止后需重新启动服务。

## Android Studio 与构建

用 Android Studio 打开包含 `settings.gradle` 的仓库根目录，完成 Gradle Sync 后选择 `app` 运行配置及 Debug 变体。

| 项目 | 配置 |
| --- | --- |
| Gradle Wrapper | 8.9 |
| Android Gradle Plugin | 8.1.4 |
| Kotlin 插件 | 1.8.10 |
| Gradle JDK | 17 或更高版本，可使用 Android Studio 内置 JDK |
| compileSdk / targetSdk | 34 / 34 |
| Java / Kotlin 编译目标 | 8 / 1.8 |

通过 SDK Manager 安装 Android SDK Platform 34 及所需 Build Tools。在未安装 Android Studio 的环境中，需配置 `JAVA_HOME` 及本机 SDK 路径。`local.properties` 的 `sdk.dir` 仅用于本机，不应提交。

```bash
# 编译、资源、DEX、Lint 与单元测试，不打包 APK
./gradlew :app:prepareDebugApk

# 构建可安装的测试版 APK
./gradlew :app:assembleDebug

# 单元测试与静态检查
./gradlew :app:testDebugUnitTest :app:lintDebug

# 构建设备测试包；执行测试需要连接设备或模拟器
./gradlew :app:assembleDebugAndroidTest
./gradlew :app:connectedDebugAndroidTest
```

APK 输出：`app/build/outputs/apk/debug/app-debug.apk`。正式 Release 变体需要自行配置发布签名。

## 源码结构

- `app/src/main/java/com/byd/dglab/integration/`：界面、车速映射与服务协调。
- `bydspeed/`：ADB 传输、读取参数、车机 SDK 探测与车速解码。
- `v4/`：局域网中继、控制端、设备状态与任务回执。
- `app/src/main/res/layout/`：手机布局。
- `app/src/main/res/layout-sw600dp/`：平板布局。
- `app/src/test/`：ADB、V4 协议与本地通信测试。
- `app/src/androidTest/`：屏幕旋转后会话、日志和输入保留测试。
- [V4_PROTOCOL.md](V4_PROTOCOL.md)：协议格式与连接生命周期。
- [CHANGELOG.md](CHANGELOG.md)：版本更新记录。

## 项目来源

- 上游项目：https://github.com/tonysmith1sme/BYD_DGLAB_Integration
- DG-LAB 官方 WebSocket 服务：https://github.com/dungeonlab-open/dglab-websocket-server
- DG-LAB 官方 SDK：https://github.com/dungeonlab-open/dglab-kit
