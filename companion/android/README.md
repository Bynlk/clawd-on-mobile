# Clawd Mobile · Android 离线预览

此模块独立构建。工作台和浏览页提供查看设备的入口，设备页说明未配对状态。
应用不申请网络、相机或通知权限，没有真实连接、消息、审批和终端操作。
开发包名为 `dev.clawd.companion.preview`，与旧版分开，不读旧版配置或签名。

## 体验本地演示

在工作台点击“体验本地演示”。顶部始终显示未连接电脑的提示。按电脑浏览或按状态聚合，点击搜索可按会话标题、命令、机器、环境、Agent 或目录过滤。试着搜索 clawd-app，核对台式机与轻薄本的路径区别。

打开清理请求，查看目标后选择批准或拒绝，再次确认才会改变本地状态。轻薄本上回执未知的任务只能核对，不提供重发。所有样例均为虚构数据，示例标题和机器名使用中文。退出演示时复位，旋转等操作导致 Activity 重建时也会返回离线空态。详见 [交互设计与评审步骤](DESIGN.md)。

## 复跑验证

使用 PATH 中的 Node 24、JDK 17、Android SDK Platform 35、Build Tools 34.0.0。
在仓库根目录新开 PowerShell，按本机情况调整 SDK 路径。以下变量仅在该窗口内生效。
Gradle 缓存、临时目录和调试签名都放在忽略的 `companion/.work/android`。

```powershell
$workspace = Join-Path $PWD 'companion/.work/android'
$env:ANDROID_HOME = 'D:\Android\Sdk'
$env:GRADLE_USER_HOME = "$workspace\gradle"
$env:ANDROID_USER_HOME = "$workspace\user\.android"
$env:TEMP = $env:TMP = "$workspace\tmp"
New-Item -ItemType Directory -Force -Path $env:TEMP, $env:ANDROID_USER_HOME | Out-Null
$env:JAVA_TOOL_OPTIONS = "-Duser.home=`"$workspace\user`" -Djava.io.tmpdir=`"$env:TEMP`" -Djava.net.preferIPv4Stack=true"
Set-Location companion/android
.\gradlew.bat --no-daemon --max-workers=3 :app:testDebugUnitTest :app:assembleDebug
```

默认使用 Google Maven 和 Maven Central。Google Maven 不可达时可显式追加
`-PuseGoogleMirror=true`，仅对 Android 依赖使用阿里云 Google 镜像。
首次解析需要联网。相同仓库和 Gradle 版本完成依赖缓存后，可再追加
`--offline --rerun-tasks` 复验。输出为 `app/build/outputs/apk/debug/app-debug.apk`。
以上步骤不安装应用，不启动设备，不发布产物。

## 验证范围

- 以 API 23 为本轮临时下限，验证 Compose 空页面和 Android 运行时权限模型起点的构建兼容性。最终系统下限待悬浮窗、后台服务、通知及设备测试后确定。
- 手机用底部导航。宽度至少 600 dp、扣除系统栏后高度至少 360 dp 时改用侧栏。大字号会相应提高高度门槛。支持中文、英文及系统深浅色。
- JVM 单测覆盖工作台默认入口、设备快捷入口返回、切换标签和恢复失效状态。单测不覆盖真实设备上的排版、无障碍和系统返回手势。

JVM 测试通过标准输入输出连接仓库内的 Node 模拟端。测试读取 companion/protocol 的固定样本，不启用端口，也无需连接手机。Gson 仅用于测试。

## 可选界面检查

在上述 Android 目录与环境中运行以下命令。首次执行会下载 Robolectric、Compose 测试库和 Android 框架测试包。测试独立使用 ui-smoke.lockfile 和 build/ui-smoke 目录，默认构建不需要这些依赖。

```powershell
.\gradlew.bat --no-daemon --max-workers=3 :app:testDebugUnitTest --tests '*DemoUiSmoke' -PuiSmoke=true
```

此命令也可按需追加 `-PuseGoogleMirror=true`。测试基于 Android API 34。390 dp 手机用例覆盖主动进入、二次确认、退出清空、搜索和核对未知状态。960 dp 深色平板用例检查并排查看会话与风险提示。它们验证 Compose 交互语义，视觉细节和系统手势仍需真机核对。
