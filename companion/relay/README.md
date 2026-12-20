# 自部署中继

中继转发电脑与手机两条出站连接之间的加密流量。手机还会核对原配对电脑的证书。电脑按设备和会话控制读写权限。正常使用局域网直连无需运行中继。

## 多用户私网中继

需要多人分别管理设备时，可在新的私有目录初始化独立服务。使用 Node.js 24 和已安装的锁定依赖。Windows 请选仅本账户可读写的目录。Linux 使用独立普通账户和私有目录。Node 首次加载内置 SQLite 可能显示实验性接口提醒。以下 PowerShell 示例在仓库根目录运行，替换为本机的实际私网地址。

```powershell
$root = "$HOME/clawd-managed"
node companion/relay/manager.js init $root 192.168.1.10 8443
node companion/relay/manager.js serve $root 8444
```

第一个端口用于手机和电脑的加密连接，第二个仅用于服务器本机的管理操作。不要公开转发管理端口。保持进程运行，在网页或另一终端完成首次绑定。初始邀请文件名由服务显示，十分钟有效。未成功绑定且已经过期时，停止后重新运行 `serve`，无需再次初始化。绑定后服务会删除初始邀请。

### 网页管理

1. 在服务器本机打开服务显示的 `http://127.0.0.1:8444/`。只使用自己启动的服务。选择初始邀请文件或管理员发来的邀请，填写账号名并下载登录文件，确认成功保存后再绑定。以后登录直接选择登录文件。文件等同密码，请保存在仅本人可读的位置。
2. 进入「我的设备」，选择「添加设备」，填入设备名称和电脑配对页显示的完整 SHA-256 指纹。下载带同一路由编号的电脑 JSON、电脑证书和手机 JSON。请将电脑 JSON 与对应证书放在同一目录，不改证书文件名。电脑端导入电脑 JSON 并开启中继，再给指定手机分享手机 JSON。
3. 如果创建或下载中断，请刷新列表。无法取回的配置应先撤销该路由，再重新添加。展开服务器地址可核对证书指纹。列表反映上次刷新的状态，点击刷新以重新检查连接。
4. 管理员可在「成员」或「邀请」签发短时邀请，将邀请文件单独安全交给受邀者。点击「撤回」可以取消未使用的邀请。停用成员时会断开该成员的全部设备，停用无法撤回。

页面退出、重新加载或闲置十分钟会清除当前登录状态。浏览器下载目录中的文件仍会保留，请避免放进公共或自动同步的目录。网页仅从本地加载资源，图标使用 [Lucide 1.94.0](console/lucide/LICENSE)。本机安装 Edge 和独立的 playwright-core 后，运行 `node companion/tests/relay-console-smoke.js` 可在隔离数据下复测。

### 命令行管理

```powershell
$client = "companion/relay/manage-client.js"
$admin = "$HOME/clawd-owner.json"
$first = Read-Host '服务刚显示的 admin 开头的文件名'
node $client 8444 enroll "$HOME/clawd-managed/$first" 管理员 $admin
node $client 8444 list $admin
node $client 8444 invite $admin "$HOME/one-time-invite.json"
```

管理员将一次性邀请安全交给一位受邀用户。邀请十五分钟有效，不能重复领取。用户使用自己的受保护目录，在能安全访问该管理端口的本机或等端口 SSH 本地隧道中操作。每人持有独立登录文件，文件即访问凭据。管理员登录文件请加密备份，丢失后当前版本没有自助找回入口。

```powershell
$client = "companion/relay/manage-client.js"
$me = "$HOME/my-clawd-login.json"
node $client 8444 enroll "$HOME/one-time-invite.json" 我的账号 $me
$pin = Read-Host '电脑配对页的 64 位小写 SHA-256 指纹'
node $client 8444 add $me 工作电脑 $pin "$HOME/my-clawd-device"
node $client 8444 list $me
```

新设备目录的 `desktop.json` 与 `desktop-ca.pem` 交给电脑，`android.json` 通过下文的电脑分享或安全文件导入交给手机。一个账号最多有 8 条路由，整台服务器最多同时有 32 条。每次创建只返回一次配置。绑定或生成时中断，先用现有登录文件运行 `list` 检查结果。设备文件不完整请先撤销对应路由，再用新目录重新生成。

按 `list` 返回的完整编号操作。普通用户只看到自己的路由、电脑候连状态和活动连接数。管理员额外看到未使用邀请、成员及其设备数量。撤销和停用立即断开对应路由，其他用户继续使用。

```powershell
node $client 8444 remove $me <自己的路由编号>
node $client 8444 cancel $admin <未使用邀请编号>
node $client 8444 disable $admin <普通用户编号>
```

以上尖括号占位符需整体替换为实际编号。持续认证失败或请求过密时可能限流一分钟，已有合法凭据仍可撤权。服务使用 90 天私网证书，`list` 返回到期时间戳。默认启动不换证。用 Ctrl+C 停服，重启继续用 `serve`。保留数据库、配置、密钥及同一份最新撤权目录。旧数据库可能恢复已停用的登录权限或邀请。不要回滚用户数据库、清空或回退撤权目录。

### 多用户加密备份与恢复

完成首次管理员绑定后停止服务。在独立的私有存储上为权限目录、加密档案和恢复密钥各选一个新路径，示例中的父目录需已存在。恢复密钥和档案应分开保管。命令不会备份登录文件，请另外妥善保管管理员及各用户自己的登录文件。

```powershell
$tool = "companion/relay/managed-recovery.js"
$root = "$HOME/clawd-managed"
$records = "$HOME/clawd-permissions-1"
$archive = "$HOME/clawd-backup-1.bin"
$key = "$HOME/clawd-recovery-1.key"
node $tool backup $root $records $archive $key
```

将输出中的完整 checksum 保存在独立可信位置。每次换证、增加成员或添加设备后，使用新路径重新全备。仅撤销或停用后，可以在停服期间单独生成一份新的权限目录，同时更新另存的校验值。

```powershell
$records = "$HOME/clawd-permissions-2"
node $tool checkpoint $root $records
```

演练和恢复都要使用最新权限目录及其独立校验值。先运行 check。missingAccounts 和 missingRoutes 表示备份里缺少的有效账号及设备数量，有缺失时优先查找更新的档案和配套密钥。恢复只保留档案及当前权限中同时有效的账号和路由。尚未使用的邀请也会作废。当前证书需与档案匹配。

```powershell
$stamp = Read-Host '最新权限目录的独立校验值'
node $tool check $archive $key $records $stamp
$out = "$HOME/clawd-managed-recovered"
node $tool restore $archive $key $records $stamp $out
node companion/relay/manager.js status $out
node companion/relay/manager.js serve $out 8444
```

恢复到能使用同一私网地址和端口的主机，确保原实例已经停服。证书已过期请先续期。恢复后核对成员和设备列表，重新备份。旧证书版本、消息及设备口令不在档案里。未能保留最新权限目录及可信校验值时，旧档案无法证明没有后续撤权。此时应新建独立服务并重新绑定，避免恢复旧权限。

### 多用户证书续期与回退

希望每次启动时检查证书，可把原启动命令换成 `node companion/relay/manager.js serve-renew $root 8444`。也可在停服维护脚本中单独执行 `node companion/relay/manager.js renew-if-due $root`。两种方式都在取得独占锁后检查，剩余超过 14 天保持原证书，临期或过期才换证，尚未生效时请先核对主机时钟。持续运行期间没有定时检查。

**换证会让旧端点配置无法连接。** 看到 `renewed` 为 true 时，请记录新旧指纹，按下文刷新每组电脑与手机配置。如换证后端口占用导致启动失败，证书已切换，先查 status 再处理端口，不必再次强制换证。无法安排两端更新时请沿用普通 serve。

管理员可以随时运行 `status` 查看当前证书和可选的历史版本。显示 `due` 表示剩余不超过 14 天，`expired` 表示已过期。选择维护时间，停止原服务后运行 `renew`，过期也能续。使用原服务目录，不换数据库或撤权目录。记录输出的前后两个完整指纹，确认新指纹再启动。

```powershell
$manager = "companion/relay/manager.js"
$root = "$HOME/clawd-managed"
node $manager status $root
node $manager renew $root
node $manager serve $root 8444
```

每位用户登录本机管理页，刷新「我的设备」，在对应路由旁选择「更新证书」。同时选择原电脑和手机的两份 JSON。浏览器只发送设备编号和凭据摘要。核对管理员告知的完整新指纹后，下载三份带版本标记的文件。将新证书与电脑 JSON 放在同一目录，保留下载时的文件名。电脑和手机分别重新导入各自的配置。

也可用下方命令更新。网页下载的旧文件带路由号，请换成自己的完整文件名，并将电脑证书放在原电脑 JSON 旁边。

```powershell
$old = "$HOME/my-clawd-device"
node companion/relay/manage-client.js 8444 refresh "$HOME/my-clawd-login.json" "$old/desktop.json" "$old/android.json" "$HOME/my-clawd-renewed"
```

当输出指纹与管理员告知的新指纹一致时，将新目录中的电脑配置及证书交给电脑、手机配置交给原配对手机，重新导入两端。设备密钥留在本机，服务只核对账号、路由和凭据摘要。原文件不变。原配置缺失请先撤销旧路由，再重新添加。私钥或路由密钥可能泄露时，必须更换受影响的路由和凭据。

换证失败时先用 `status` 核对生效版本。要回退，停服后运行下方命令，输入历史版本中仍有效的完整指纹。回退不会恢复账号、邀请或路由。两端重新使用该版本的配置，或按上面的步骤再次更新到新目录。目录中的所有私钥都需妥善保管。

```powershell
$fingerprint = Read-Host '要启用的历史证书 SHA-256 指纹'
node $manager activate $root $fingerprint
node $manager serve $root 8444
```

## 私网快速启动

先在电脑上启用 Android 伴侣并完成一次局域网配对，记下配对页完整的电脑 SHA-256 指纹。选择一台两端都能访问的私网主机，在仓库根目录准备好 Node 22 或更高版本和锁定依赖（首次执行 `npm ci --prefix companion/build --ignore-scripts`）。在仅当前账户可读的父目录下选一个还不存在的子目录。以下示例在 PowerShell 中运行，IP 要换成本机的实际私网地址。

```powershell
$pin = Read-Host '配对页的电脑 SHA-256 指纹，64 位小写十六进制'
node companion/relay/private-start.js 192.168.1.10 8443 $pin "$HOME/clawd-private"
```

命令只接受本机的私网 IPv4 和回环地址。回环地址只适合同机测试。命令创建有效期 90 天的自签名证书，核验地址、端口和两端的加密连接，确认可以双向转发后才保存配置。终端显示中继证书指纹和到期时间。端口占用时改选空闲端口。程序不修改防火墙、系统证书库和开机启动项。若有多台电脑，请为每个配对身份生成独立的路由。

1. 服务器保管 `server.json`、`relay.key` 和 `relay.pem`。私钥不可外发。
2. 将 `desktop.json` 和 `desktop-ca.pem` 安全交给电脑，放在同一目录。电脑选择「导入配置并启用」，核对中继地址和指纹，选定共享范围。
3. 手机可以在局域网内从电脑领取配置，步骤见下节。也可将 `android.json` 单独安全交给手机，在设备页给原电脑导入。不要分享整个目录。导入成功后清理传输副本。只在需要时选择记住中继。
4. 用 Ctrl+C 停止。后续用 `node companion/relay/self-host.js serve "$HOME/clawd-private/server.json"` 启动原配置。地址变更或证书到期前，使用新目录重新生成配置，停用旧路由后在两端核对并重新导入。私网快速启动不会自动切换证书，也没有验证公网可用性。

## 从电脑获取中继配置

1. 保持手机与电脑直连在线，把这台电脑对应的 `android.json` 安全交给电脑。电脑先导入同一条路由的 `desktop.json` 并开启中继。
2. 在电脑的 Android 伴侣设置里找到该手机，点击「分享中继配置」，选择 `android.json`。核对配对编号、地址和指纹，点击「允许领取一次」。
3. 两分钟内，在手机「设备」页找到这台电脑，点「从电脑获取中继配置」。对照确认窗口里的地址和 SHA-256 指纹。可临时连接，或选「在此手机上记住中继」后再点「使用中继」。
4. 需要切回直连时，在手机选择「恢复局域网连接」。切换不会开通会话权限。中继重启后，电脑端仍需重新导入配置并确认共享范围。

一次只向一台手机分享，领取前可以在电脑上取消。超时、断线或停止中继后须重新分享。手机取到配置即消耗这次分享，取消确认或网络中断后也须重新分享。**已领取的凭据不能通过取消分享收回**。手机遗失时应移除桌面配对并在中继服务器撤销路由。电脑上的手机配置属于敏感文件，用后安全清理多余副本。

## Docker 私网中继

在 Linux 私网主机上准备 Docker Engine 28 及以上版本、Compose v2 和 Node.js 22 及以上版本。先按私网快速启动生成两端配置，再按下文「启用持续撤权」创建 v2 配置。停止原进程后，在仓库根目录运行以下命令。示例使用普通 Linux Docker Engine、UID 1000 的专用账户及其私有目录。文件权限保持为目录 700、文件 600。若使用用户映射或其他账号，请先确认容器内 UID 1000 能读取两个目录及日后新建的撤权记录。不要开放私钥给其他用户。

```bash
export RELAY_CONFIG="$HOME/clawd-container"
export RELAY_REVOCATIONS="$HOME/clawd-protected/revocations"
node companion/relay/container.js export "$HOME/clawd-protected/server.json" "$RELAY_CONFIG"
docker compose -f companion/relay/compose.yaml config --quiet
docker compose -f companion/relay/compose.yaml up --build --wait
docker compose -f companion/relay/compose.yaml ps
```

默认仅在本机 127.0.0.1 的 8443 端口接入。要供手机和电脑访问，在启动前将 `RELAY_BIND` 和 `RELAY_PORT` 分别设为两端配置中原有的服务器私网 IPv4 和端口。如 `export RELAY_BIND=192.168.1.10 RELAY_PORT=8443`。确认防火墙仅允许可信私网，不要绑定公网或所有网卡。健康检查核对服务和证书，路由授权需用两端单独验证。停止时在相同环境运行 `docker compose -f companion/relay/compose.yaml down`。

导出只接受仍有可用路由的 v2 配置，目标必须是新目录。容器只读挂载服务器专用副本和**原始实时撤权目录**，请勿挂载含手机或电脑凭据的目录。撤权仍对宿主机的 v2 文件执行 `self-host.js revoke`。启动失败时核对权限、目录身份、证书有效期和端口。记录异常会停服，须先找回完整最新记录，禁止清空或改回 v1。

更新或续期后先检查新 v2 配置，选择新的导出目录并保留最新撤权目录，重新执行导出和启动命令。换证还需两端重新导入。要回退，使用仍有效的旧服务器导出目录和同一份最新撤权目录。不要回滚撤权记录。

开发验收仅在独立临时引擎执行。以 UID 1000 设置指向该引擎的 `DOCKER_HOST=unix:///绝对路径`，使用 `docker build -t isolated-relay companion/relay` 构建后，执行 `node companion/tests/relay-container-smoke.js --isolated-engine`。脚本创建临时配置和容器，检查健康、双向加密转发、在线撤权、重启和故障恢复，结束时清理该次测试容器及文件。

## 私网证书续期

私网快速启动生成的单路由配置可用以下命令检查和续签。示例使用已经启用持续撤权的服务器文件，第二个路径是含原始 `desktop.json`、`desktop-ca.pem` 和 `android.json` 的受控目录。尚未升级到 v2 时可直接指定原始服务器文件。请将两端凭据保存在安全位置，避免从不受信任的路径导入。

```powershell
$server = "$HOME/clawd-protected/server.json"
node companion/relay/renew.js status $server
node companion/relay/renew.js renew $server "$HOME/clawd-private" "$HOME/clawd-renewed"
node companion/relay/self-host.js check "$HOME/clawd-renewed/server.json"
```

维护脚本可用 `node companion/relay/renew.js renew-if-due $server "$HOME/clawd-private" "$HOME/clawd-renewed"` 代替强制续期。成功时解析 JSON 的 staged。false 表示本次没有生成文件，请勿切换到已有目录。true 表示已为临期或过期证书生成待核对的配置，按下文预检后手动切换。失败时退出码非零，先检查时钟、撤权状态及目标目录，禁止覆盖或自动删除已生成的配置。不会自动安排任务或改动正在运行的服务。

检查会显示指纹、到期时间和剩余完整天数。剩余不超过 14 天、过期或尚未生效时返回退出码 3。续期可在原服务运行时进行，使用新私钥和 90 天自签名证书，先在临时端口验证，再写入新目录。原证书已过期仍可离线续签。原路由、两端凭据、配对指纹和 v2 撤权目录保留，已撤权路由禁止续签。

预检通过后，停止原服务，用新服务器文件运行 `serve`。电脑停用旧中继，手机恢复直连，分别导入新目录里的对应文件，核对新指纹和原电脑身份。遇到故障时可在旧证书仍然有效且撤权记录保持最新的情况下切回旧服务和旧端点文件。若两端原配置丢失或泄露，请撤销并重新生成路由。此工具不适用于外部 CA 证书或多路由。

## 准备配置

使用 Node.js 22 或更高版本。运营方准备 TLS 证书链和与叶证书匹配的私钥。证书应匹配客户端将使用的 IP 或域名。私钥、配置和端点凭据由运行账户保管。

按下列结构创建本地 JSON 配置。路径相对于配置文件所在目录，也可使用绝对路径。首次本地验证使用回环地址。需要由其他主机接入时，服务监听地址由部署者指定为服务器上的数字 IP。外部网络与端点接入应在独立环境验收。

```json
{
  "version": 1,
  "listen": { "host": "127.0.0.1", "port": 8443 },
  "tls": { "keyFile": "relay.key", "certFile": "relay-chain.pem" },
  "routes": []
}
```

每个路由填写 `id`、`offerDigest`、`dialDigest`。为每条路由生成 16 字节随机 ID，另为电脑与手机分别生成 32 字节随机凭据。全部用小写十六进制。中继配置填写对每个 64 字符的 ASCII 凭据做 SHA-256 得到的 64 字符小写十六进制摘要。电脑持有 offer 凭据，手机持有 dial 凭据。不同角色或路由不得复用凭据，端点凭据只分发给对应端点。空路由允许检查监听和证书，任何端点连接都会被拒绝。

## 检查、启动和停止

```text
node companion/relay/self-host.js check /path/to/relay.json
node companion/relay/self-host.js serve /path/to/relay.json
```

`check` 检查文件、监听配置、TLS 和路由，成功输出 `Relay configuration valid`，不会占用端口。`serve` 通过同样检查后监听，成功输出 `Relay listening`。证书有效期检查使用服务器时间。TLS 对端信任和证书域名还须由客户端握手校验。启动失败的输出只包含故障类别，可通过退出码交给进程管理器处理。

服务在前台运行，使用 Ctrl+C 或由进程管理器停止。更新证书、监听配置或路由后，先预检再受控重启。旧版 v1 手动删除路由只在当前配置生效，恢复旧配置会恢复它。

## 启用持续撤权

首次升级在服务器本机执行。选择仅服务账户可写、支持硬链接的本地磁盘和一个尚不存在的新目录。旧服务器、证书和两端文件保持原样。预检通过后先停止旧进程，再用新的 v2 配置启动。

```powershell
node companion/relay/self-host.js protect "$HOME/clawd-private/server.json" "$HOME/clawd-protected"
node companion/relay/self-host.js check "$HOME/clawd-protected/server.json"
node companion/relay/self-host.js serve "$HOME/clawd-protected/server.json"
```

手机遗失时，先在电脑端撤销该手机的配对。再从对应的电脑配置中核对 `route` 字段，在服务器的另一窗口执行以下命令。使用同一路由的所有设备都会断开。需要继续使用的设备可另行生成新路由。

```powershell
$routeId = Read-Host '路由编号，32 位小写十六进制'
node companion/relay/self-host.js revoke "$HOME/clawd-protected/server.json" $routeId
```

服务通常每 500 毫秒检查一次，已撤销的路由和两端凭据不能重新接入。重复执行同一撤权只保留一条记录。新增路由时用 v2 文件作为生成来源，后续所有受保护配置都要指向同一份最新撤权目录。恢复服务器配置时保留该目录，勿一同回退。运行中发现记录损坏、身份变化或已读记录消失时会停止服务。

保护仅在使用 v2 服务和同一撤权目录时有效。不要再运行旧 v1 服务。管理员直接删除记录或将撤权目录整体回滚后重新启动，服务无法凭旧备份识别所有丢失的记录。请独立备份最新撤权目录，限制访问权限。

### 独立备份撤权记录

初次配置和每次撤权后，在单独的受保护存储中选新目录。普通 v2 使用 server.json，多用户可将下例的配置文件换成 manager.json，仅备份已撤销的路由。记录返回的条数和完整校验值，把最新校验值放在独立可信位置。备份里没有 TLS 私钥、设备口令和账号库。

```powershell
$ledger = "companion/relay/ledger-backup.js"
$config = "$HOME/clawd-protected/server.json"
$copy = "$HOME/isolated-ledger-1"
node $ledger backup $config $copy
$stamp = Read-Host '独立保管的最新校验值'
node $ledger verify $copy $stamp $config
```

源目录已丢失时，可省略 verify 最后的配置参数，仅核对副本与最新校验值。备份失败或复制期间又发生撤权，请用另一个新目录重试。不要使用不完整的目录。

普通 v2 恢复前停止服务和撤权操作，准备好匹配的 server.json 和它引用的证书、私钥。恢复会生成使用新撤权目录的配置文件。核对无误后只使用新配置，重新开始备份。

```powershell
$out = "$HOME/clawd-recovered"
node $ledger recover $config $copy $stamp $out
node companion/relay/self-host.js check "$out/server.json"
node companion/relay/self-host.js serve "$out/server.json"
```

此恢复命令不接受多用户账号配置。保留仍存在的最新撤权目录，不要删除损坏记录以绕过检查。若副本和校验值同时过时，或撤权后尚未完成备份，不能仅凭旧副本证明权限仍有效。无法确认时应重新签发路由并停用旧服务。

## 启用电脑端

在 Android 伴侣页先开启局域网并完成手机配对。在桌面创建只由电脑持有的 JSON，字段为 `version: 1`、`host`、`port`、`fingerprint`、`route` 和 `offerSecret`。其中指纹是外层中继叶证书的 SHA-256，填写无冒号的 64 字符小写十六进制。自签名或内部 CA 可通过可选 `caFile` 指向 PEM 信任锚，路径相对于 JSON。证书名称需匹配 `host`。文件中使用原始电脑角色凭据，服务器配置只存其摘要。

在桌面选择「导入配置并启用」并核对地址与证书指纹。可提供摘要、匿名提醒或只读历史的组合。需要收发时同时选择历史和「允许另行授予会话中继发送权限」，之后还需在「中继会话授权」里为指定手机和具体会话单独确认。此配置只在当前运行中生效。结束时可单独停止中继或关闭局域网。

## 启用手机端

在手机设备页的已配对电脑卡片，选择「导入中继配置」。手机 JSON 中填写 `version: 1`、`host`、`port`、`fingerprint`、`route`、`dialSecret` 和 `desktopPin`。地址、端口、中继指纹和路由应与电脑配置一致。`fingerprint` 为中继叶证书，`desktopPin` 是当初扫码核对的电脑证书，均使用 64 字符小写十六进制。手机文件只使用手机角色原始凭据，避免与电脑角色混用。

核对手机弹出的配对编号、中继地址与指纹，再点「使用中继」。默认仅当前进程有效，也可勾选「在此手机上记住中继」以便重启应用后继续使用。断线时维持所选路由。需要直连时选择「恢复局域网连接」。直接在中继模式移除电脑只清理手机本地配对，电脑端仍需撤权。手机主动开启后台提醒后，该电脑的匿名提醒也走选定中继，并需要电脑允许此路由读取后台状态。手机只在前台按会话授权收发。回执不明时点击「查询发送结果」，避免重复发送。

## 自动生成三端配置

已有当前服务器 JSON 和电脑配对指纹时，可以用生成工具代替手工填写两端凭据。创建一个生成参数 JSON，包含以下字段。

| 字段 | 内容 |
| --- | --- |
| `version` | 数字 1 |
| `serverFile` | 当前服务器配置文件路径，相对于生成参数文件 |
| `host` 和 `port` | 两端实际访问的中继地址，须与证书名称匹配 |
| `desktopPin` | 当初扫码核对的电脑证书 SHA-256，64 字符小写十六进制 |
| `caFile` | 可选公开 PEM 信任锚路径，相对于生成参数文件。使用系统信任的证书时可省略 |

```text
node companion/relay/provision.js /path/to/generation.json /path/to/new-directory
node companion/relay/self-host.js check /path/to/new-directory/server.json
```

新目录中的 `server.json` 保留旧路由并增加一条新路由。预检通过后，可将它作为下次受控重启的配置。将 `desktop.json` 交给电脑，将 `android.json` 交给手机。若生成了 `desktop-ca.pem`，让它和电脑 JSON 保留在同一目录。服务器私钥留在原位置，旧服务器配置和现有端点均保持可用直到运营方切换配置。

运行 `node --test companion/tests/relay.test.js companion/tests/relay-self-host.test.js` 可用隔离证书与回环端点复跑。

## Linux 隔离跨子网验收

Linux 或 WSL 2 需要 Node 24、util-linux 的 unshare、iproute2 和已安装的 companion/build 依赖。使用允许非特权用户命名空间的普通账户，在仓库根目录执行 `node companion/tests/relay-networks.js`。脚本在临时网络中创建电脑端、手机协议端和中继，确认两个端点没有默认路由、彼此无法直连。分别核对证书和设备授权，检查中继重启、一次合成投递、查询原操作和撤权。退出时释放临时网络和测试配对资料。此项不连接实际手机、外部服务器或用户会话。
