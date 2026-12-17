# Clawd Mobile · Branch 原生客户端

打开后是会话、设备、我的。尚未接入电脑，默认无配对、无会话。我的顶部可横滑或用箭头切换桌宠，用加号选取本机图片，调整大小并在应用内预览。设置可切换浏览方式、语言和主题。应用不申请网络、相机或通知权限。
开发包名为 `dev.clawd.companion.preview`，与旧版分开，不读旧版配置或签名。

## 修改前先看

- [模块边界与测试策略](DESIGN.md) 说明数据流与扩展方法。浏览器里的设计稿不参与 Android 构建。
- 默认 `:app:assembleDebug` 会执行 `verifyBranchPackage`，检查实际 APK 的入口及测试标记。任何测试数据和资源只能放在 test 或 uiSmoke。启用 uiSmoke 后禁止打包。
- 首次安装请使用默认构建。下面两条旧演示路径仅用于理解测试用例，无法从安装包进入。

## 测试夹具 · 本地演示

在工作台点击“体验本地演示”。顶部始终显示未连接电脑的提示。按电脑浏览或按状态聚合，点击搜索可按会话标题、命令、机器、环境、Agent 或目录过滤。试着搜索 clawd-app，核对台式机与轻薄本的路径区别。

打开清理请求，查看目标后选择批准或拒绝，再次确认才会改变本地状态。轻薄本上回执未知的任务只能核对，不提供重发。所有样例均为虚构数据，示例标题和机器名使用中文。旋转等配置变化造成的 Activity 重建保留本轮草稿和操作，退出演示或进程结束时清空。详见 [交互设计与评审步骤](DESIGN.md)。

## 测试夹具 · 两台电脑间的聊天隔离

1. 点击“聊天示例”，选择出差轻薄本的“同步平板端导航”。在“演示消息”中输入文本，点“模拟发送”，看到排队状态后再点“模拟收到回复”。
2. 打开主力台式机的“修复权限心跳超时”，完成模拟审批后也可输入。两台电脑的项目都叫 clawd-app。分别输入不同的草稿，返回各自会话核对内容。
3. 点击“模拟发送并丢失回执”，在结果未知时点击“核对原操作”。演示客户端只查询原操作、补取缺少的事件。回复是预设的电脑标识，不调用模型或执行输入。另一个预置的未知状态样例没有可找回的回执，仍会显示未知。
4. “撤销聊天权限并清空本会话”只影响当前目标，另一台电脑的草稿保留。退出演示会清空本轮所有操作。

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
- 采用底部导航，正文最大宽度 760 dp。支持中文、英文、跟随系统、浅色、深色与纯黑。
- JVM 单测覆盖会话筛选、排序、跨设备分组和历史演示协议。单测不覆盖真实设备上的排版、无障碍和系统返回手势。

JVM 测试通过标准输入输出连接仓库内的 Node 模拟端。测试读取 companion/protocol 的固定样本，不启用端口，也无需连接手机。Gson 仅用于测试。

## 可选界面检查

在上述 Android 目录与环境中运行以下命令。首次执行会下载 Robolectric、Compose 测试库和 Android 框架测试包。测试独立使用 ui-smoke.lockfile 和 build/ui-smoke 目录，默认构建不需要这些依赖。

```powershell
.\gradlew.bat --no-daemon --max-workers=3 :app:testDebugUnitTest --tests '*DemoUiSmoke' --tests '*DemoChatUiSmoke' -PuiSmoke=true
```

此命令也可按需追加 `-PuseGoogleMirror=true`。测试基于 Android API 34。390 dp 手机用例覆盖主动进入、二次确认、退出清空、搜索和核对未知状态。960 dp 深色平板用例检查并排查看会话与风险提示。它们验证 Compose 交互语义，视觉细节和系统手势仍需真机核对。

### 重新生成界面截图

在上述隔离的 PowerShell 环境中，进入 companion/android 后运行以下命令。若已按前文使用 Google 镜像，请继续追加 `-PuseGoogleMirror=true`。首次运行需要联网下载测试依赖。Gradle 的离线参数不控制 Robolectric 首次获取 Android 框架包。

```powershell
$env:CLAWD_CAPTURE_ANDROID = '1'
try {
    .\gradlew.bat --no-daemon --max-workers=3 -PuiSmoke=true :app:testDebugUnitTest --tests '*Smoke' --rerun-tasks
} finally {
    Remove-Item Env:CLAWD_CAPTURE_ANDROID -ErrorAction SilentlyContinue
}
```

输出位于仓库的 `companion/.work/android/screenshots/`。以 branch- 开头的图片是 Robolectric Native Graphics 绘制的 Android 14 原生界面。其余演示图片来自测试专用入口。截图不含物理设备系统栏或输入法，不代表真机验证。测试不调用外部 Agent。
