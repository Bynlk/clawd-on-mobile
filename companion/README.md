# Windows 完整版启动

在仓库根目录双击 [Start-Clawd-Mobile.cmd](../Start-Clawd-Mobile.cmd)，等待 Clawd 打开设置。首次需要 Node 24、npm、Git、Windows 自带的 tar 和 PowerShell，以及联网准备缺少的依赖。运行时请保留命令窗口，结束时从托盘退出。已有 Clawd 在运行时先从托盘退出，避免同时同步本机集成。

**这是日常使用入口。** 它运行完整上游主程序，按本机设置同步已启用的 Agent Hook、读取会话状态并安装上游支持的终端扩展。按上游默认设置，新配置会启用 Claude Code 和 Codex。需要仅检查安装时请用下面的隔离自检命令。

1. 在「插件管理」开启 Android 伴侣，进入 Android 页选择手机可达的私网地址，生成配对码。每次打开完整应用需重新启用插件和监听。
2. 在手机「设备」中扫码或选择二维码图片。两端核对电脑证书和配对编号，在电脑上按需开放摘要、工作状态以及具体会话的读取和发送。
3. 使用私网中继时，先按[中继说明](relay/README.md#私网快速启动)生成配置，在电脑导入电脑文件。已直连的手机可[从电脑获取配置](relay/README.md#从电脑获取中继配置)。受管请求需[单独开启](#通过中继处理受管-codex-请求)。

完整桌面的设置和配对保存在 `companion/.work/desktop-user`。请保留这个目录和运行时，勿提交、共享或在运行中清理。首次进入使用独立配置，不迁移旧版本和预览配对。启动器校验对应源码生成的副本，同版复用，升级产生新副本。提示副本损坏时，退出 Clawd 后仅重命名提示中的 `desktop-哈希` 目录和对应 `.sha256` 文件，再启动。不要改动 `desktop-user`。

从项目根目录运行 `.\Start-Clawd-Mobile.cmd --check` 会使用临时用户配置完成两轮完整启动、主窗口、设置、插件、二维码、证书和退出检查。需要仅准备依赖和构建时用 `powershell.exe -NoProfile -File .\companion\desktop.ps1 -PrepareOnly`。

开发验收可在隔离测试手机上用 `powershell.exe -NoProfile -File .\companion\desktop.ps1 -CheckPhone 本机私网IPv4`，等待输出的 `companion/.work/desktop-check-…` 目录出现 `pair.gif`。核对后在该目录的 `confirm` 写入测试手机显示的 12 位编号。桌面核对相同编号后授予摘要并重启，第二次连接成功会出现 `online` 文件。此时从手机移除测试电脑并清除测试图片，让脚本正常退出。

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

私网中继支持一次生成三端配置、核对证书和启动。首次配对后使用，详见[私网快速启动](relay/README.md#私网快速启动)。

### 通过中继处理受管 Codex 请求

1. 使用配套版本的电脑和手机。电脑导入中继配置时，选择是否允许提醒，再单独选择「允许逐次分享」。只需要提问或审批时无需开放聊天历史或发送。
2. 手机导入自己的配置。电脑核对设备编号并允许摘要。需要后台提醒时，在电脑上同时允许工作状态和中继提醒，在手机「我的」里允许系统通知、开启后台会话提醒并打开「Codex 共享请求提醒」。
3. 电脑开启受管 Codex 计划。提问需开启手机提问，命令审批需在启动计划时选择逐次审批。等待真实请求出现后，选择指定手机的「中继」分享入口，核对原生确认框。点按匿名共享请求通知可进入手机「设备」页。在对应电脑下手动打开「待答提问」或「Codex 命令审批」，核对内容，选择后单独确认。
4. 原请求最多等待 60 秒，后台服务通常每 30 秒查询一次，系统省电可能影响送达。未知结果先在电脑核对。中继只处理受管请求，Claude Code 文件读取仍使用直连。

### Claude Code 直连提醒

1. 在「设备」页使用局域网直连。电脑核对配对编号，向该手机开放摘要和工作状态，并按需启用手机提问或读取审批。
2. 手机「我的」允许系统通知，开启后台会话提醒和「Claude Code 提问与读取审批提醒（仅直连）」。Codex 提醒有单独的开关。退出进程后需重新开启。
3. 电脑在手机在线或显示「可提醒」时，选择尚未处理的问题或项目内文件读取请求，核对目标手机并单独确认分享。后台登记最多保留 50 秒，后续轮询只更新登记，不延长原请求。
4. 点按匿名通知进入「设备」，在对应电脑下手动打开「待答提问」或「文件读取审批」。先核对后选择，再单独确认。若原请求已结束、超过 60 秒或手机失去权限，请在电脑上检查原生提示。使用中继时，Claude Code 提醒暂停。

开发复验使用独立测试手机，设置 `COMPANION_CODEX_SMOKE` 为本机原生程序路径，执行 `node companion/tests/relay-decision-journey.js 本机私网IPv4 未占用端口`。按输出目录下的 `action` 文件逐次传入 `renew`、`grant`、`question`、`allow`、`deny`、`withdraw`、`stop`。先用 `pair.gif` 和 `route.json` 配对和导入。提问需打开共享请求提醒并退到后台，命令需在前台由测试者操作。只会请求运行输出固定文字的命令。检查 `status.json` 和 `timeline.jsonl`，结束时移除测试配对并清掉手机上的两个文件。

### 临时查看回复

完整增强桌面版的上游快照有最近回复时，可在已授权在线手机下选择会话。在系统对话框检查手机编号与内容再确认。单条上限为 2048 个 UTF-16 码元，超长会截断，含部分不可见格式字符的回复不会列为候选。不会自动分享此后的回复。五分钟内可以停止分享。手机停止前台同步时收起正文，回到前台时会重新检查授权。电脑与手机需要准确的系统时间。隔离预览不提供真实内容。

### 联调与回归

使用上述 Electron 依赖以及 Android 说明的隔离环境，先完成 Android 默认构建以缓存依赖。回到仓库根目录执行：

```powershell
node --test "companion/tests/*.test.js"
powershell.exe -NoProfile -File .\companion\tests\lan-journey.ps1
```

后一条仅供主动联调，会短时监听本机第一个私网 IPv4 的 39847 端口，使用独立加密资料和一条合成会话。需要 PATH 中的 codex.exe 支持 queue，或以 CLAWD_TEST_CODEX 指向本机原生可执行文件。Electron 从设置页出码，JVM 读取图像并通过同一台机器的私网地址建立 TLS，插件重启后复核身份，授权读摘要，单独授权并检查状态变化，模拟确认后分享一条测试回复、清除，验证历史分页、增量、只读限制、真实 CLI 排队、去重与撤销后关闭。它不访问真实会话，不能证明手机相机、系统权限或不同设备之间的网络可达性。

## 已运行会话的连续对话

完整增强桌面中，先在设置启用 Android 插件，开启局域网连接，手机扫码后允许会话摘要。在该设备的「持续对话」中点「选择会话」，核对项目、Agent 和会话短编号，选「只读」或「收发消息」并在电脑确认一次。手机打开该会话可查看历史和自动更新。关闭对话、撤销权限、切换目标、进程退出或手机约 16 秒没有同步都会结束授权。旧的临时分享仍可单独使用。

仅支持上游已识别、本机能核实记录的会话。首版验证默认配置路径。Codex 需要 queue 可用。Claude Code 发送仅在 Windows 本地、交互式控制台已完成上一轮、空白输入行和进程归属均能确认时可用，只接受单行普通文本。请勿在两端同时输入。遇到提问或审批请在电脑处理。未知结果请查询回执，避免手工重复发送。

### 原生 Codex 隔离联调

这是开发验收入口，不会连接用户已有会话。先设置本机 Codex 可执行文件，再用独立的临时 CODEX_HOME、只读项目和本地响应服务启动桌面夹具。API 35 模拟器从空设备列表重新配对，导入同一轮中继配置，电脑逐会话授权后发送固定的 TestMobile。回执未知时只查询原操作 ID，手机历史必须读回同一线程的新回复。

```powershell
$env:COMPANION_CODEX_SMOKE = (Get-Command codex.exe).Source
node companion/tests/relay-android-journey.js (node -p "require('./companion/host/mobile').interfaces()[0]") --native
```

默认用回环中继，需为测试设备单独转发输出的端口。MuMu 可在命令末尾加 `--private-port 48494`，首个参数选能从模拟器访问的本机私网地址，无需 ADB 反向端口。使用输出的 `companion/.work/avd-relay-…` 目录。仅将 `pair.gif` 和 `route.json` 交给测试手机。向此目录的 `action` 文件每次写入一个动作，等待脚本消费并检查 `status.json`。可用 `renew` 刷新两分钟配对码，`grant` 开放摘要，`read` 或 `write` 单独赋予当前会话权限，`down`、`up` 测试中断与恢复，`withdraw` 收回会话权限，`stop` 停止并清理。手机上的测试文件另行清理。

不要把该夹具输出的回复当作模型能力或用户会话验证。实体手机、真实模型、跨公网或 VPN、后台常驻仍需单独验收。
在已准备好锁定上游依赖和 Android 离线缓存的开发机上可选下列测试。它们创建隔离配置和本地假模型，不需要账号。两项依次复用上述局域网端口，需安装 PowerShell 7、Python 和原生 Claude CLI。

```powershell
$env:COMPANION_CHAT_JOURNEY = '1'
$env:COMPANION_CODEX_SMOKE = (Get-Command codex.exe).Source
node --test companion/tests/codex-live.test.js
$env:COMPANION_CLAUDE_SMOKE = '1'
node --test companion/tests/claude-delivery.test.js
```

本地预检说明

在已取得候选提交对象后运行 `node companion/build/preflight.js <完整提交 ID>`。输出当前固定提交、候选提交、相关变更路径与锚点结果。结构检查无法替代完整构建与回归。该入口不更新固定提交，也不操作远端。

本地体验包核对

先用 Android build-tools 的 apksigner 校验签名，确认完整桌面入口已通过隔离启动。运行 `node companion/preview-artifact.js record <apk>`，将 JSON 输出保存为 UTF-8 文件。运行 `node companion/preview-artifact.js verify <apk> <record.json>` 可复查 APK 内容、项目提交、固定上游和桌面源码键。该记录用于检查文件和当前工作区是否相符，不能证明 APK 的构建来源或替代签名验证。
