# Windows 隔离试运行

从仓库根目录运行，使用 Node 24、npm、Git、Windows 自带的 tar 和 PowerShell。首次运行需要网络。命令在新的 PowerShell 进程内设置临时目录，不改变用户的全局配置。

```powershell
powershell.exe -NoProfile -File .\companion\preview.ps1 -CheckLatest -Capture
powershell.exe -NoProfile -File .\companion\preview.ps1 -Open
```

第一条核对上游 main、运行接入检查和真实 Electron 启停测试，并输出插件管理及 Android 页的 PNG 文件路径。第二条打开隔离设置窗口，点击开关即可查看 Android 入口，再次关闭即可回到管理页。关闭窗口即结束本次试运行。用户设置、真实会话、桌宠主程序和自动安装流程均不加载。

- 省略参数时执行隐藏窗口测试。-Capture 同时保存真实窗口截图，不能与 -Open 同用。
- -CheckLatest 只做版本比较。上游前移会停止，不会自动更新锁定版本。不带该参数可复验固定版本。缺少 Git 对象时会拉取上游 main，不切换当前分支。历史验证需要完整 Git 历史。
- -Prepare 根据锁文件重装项目专用依赖。首次安装时仅显式执行 Electron 安装器。运行目录位于 companion/.work，生成副本、隔离配置和截图位于 companion/build/.work。两处均不提交。
- 只生成源码时，先运行 `npm ci --prefix companion/build --ignore-scripts`，再执行 `node companion/build --host`。输出的 original 是原始上游，root 是接入宿主后的副本。直接运行仓库根目录的旧应用不会进入这个预览。
- 试运行支持局域网配对与撤销。真实 Agent 列表仅在完整增强版可用。Android 独立构建、正式入口与测试隔离见 [模块说明](android/README.md)。

## 局域网配对

1. 在同一可信 Wi-Fi 下用上面的 -Open 启动隔离窗口。启用插件，在 Android 伴侣选择手机能访问的私网地址，开启并生成配对码。窗口只监听选中地址的 TCP 39847，不会替用户改防火墙。
2. 在 Android 的设备页扫码或选取二维码图片。核对电脑名和完整指纹。有效期两分钟，五次失败后须换码。请勿分享二维码。
3. 对照两端的 12 位配对编号，按需开启会话摘要。摘要授权后可单独分享工作状态。停止摘要将同步撤回状态权限。默认无权读取，手机也无法发送或审批。插件在进程退出时停用，重开后需手动开启。-Open 的加密配对资料独立保存在 companion/.work/preview-android，清除此目录会使旧配对失效。完整应用使用自己的 userData。
4. 设备前台每五秒同步。电脑换地址后重新扫码，证书匹配时会验证旧密钥再换地址，此时二维码仍可用于一次新绑定。离线移除只删除本机记录，须在桌面撤销授权。桌面系统密钥服务不可用时不降级保存。

### 临时查看回复

完整增强桌面版的上游快照有最近回复时，可在已授权在线手机下选择会话。在系统对话框检查手机编号与内容再确认。单条上限为 2048 个 UTF-16 码元，超长会截断，含部分不可见格式字符的回复不会列为候选。不会自动分享此后的回复。五分钟内可以停止分享。手机停止前台同步时收起正文，回到前台时会重新检查授权。电脑与手机需要准确的系统时间。隔离预览不提供真实内容。

### 联调与回归

使用上述 Electron 依赖以及 Android 说明的隔离环境，先完成 Android 默认构建以缓存依赖。回到仓库根目录执行：

```powershell
node --test "companion/tests/*.test.js"
powershell.exe -NoProfile -File .\companion\tests\lan-journey.ps1
```

后一条仅供主动联调，会短时监听本机第一个私网 IPv4 的 39847 端口，使用独立加密资料和一条合成会话。Electron 从设置页出码，JVM 读取图像并通过同一台机器的私网地址建立 TLS，插件重启后复核身份，授权读摘要，单独授权并检查状态变化，模拟确认后分享一条测试回复、清除、撤销并关闭。它不访问真实会话，不能证明手机相机、系统权限或不同设备之间的网络可达性。
