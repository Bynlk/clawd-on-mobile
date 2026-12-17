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
- 试运行只验证设置页和内置插件生命周期，不能代替完整桌宠、安装包、配对和真实设备测试。Android 独立构建、正式入口与测试隔离见 [模块说明](android/README.md)。
