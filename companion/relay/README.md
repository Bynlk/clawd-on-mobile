# 自部署中继

中继负责配对一条电脑出站连接与一条手机出站连接，并转发两端之间的字节。摘要连接仍需验证原配对电脑的证书，撤权继续由电脑校验。桌面和 Android 均支持手动启用只读路由。回环测试可独立验证服务，正常使用局域网功能无需运行中继。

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

服务在前台运行，使用 Ctrl+C 或由进程管理器停止。更新证书、监听配置或路由后，先预检再受控重启。撤销路由时从当前配置去除该条，重启会断开所有活动通道。复查被移除的旧凭据遭拒绝及保留路由重新连接。恢复旧配置可能重新启用旧凭据，防止旧备份复活撤权仍待独立验收。

## 启用桌面只读路由

在 Android 伴侣页先开启局域网并完成手机配对。在桌面创建只由电脑持有的 JSON，字段为 `version: 1`、`host`、`port`、`fingerprint`、`route` 和 `offerSecret`。其中指纹是外层中继叶证书的 SHA-256，填写无冒号的 64 字符小写十六进制。自签名或内部 CA 可通过可选 `caFile` 指向 PEM 信任锚，路径相对于 JSON。证书名称需匹配 `host`。文件中使用原始电脑角色凭据，服务器配置只存其摘要。

在桌面选择「导入配置并启用」并核对地址与证书指纹。选择只提供摘要，或同时允许获准手机读取匿名后台工作状态。此配置只在当前运行中生效。授权从电脑原配对记录读取。结束时可单独停止中继或关闭局域网。

## 启用手机只读路由

在手机设备页的已配对电脑卡片，选择「导入中继配置」。手机 JSON 中填写 `version: 1`、`host`、`port`、`fingerprint`、`route`、`dialSecret` 和 `desktopPin`。地址、端口、中继指纹和路由应与电脑配置一致。`fingerprint` 为中继叶证书，`desktopPin` 是当初扫码核对的电脑证书，均使用 64 字符小写十六进制。手机文件只使用手机角色原始凭据，避免与电脑角色混用。

核对手机弹出的配对编号、中继地址与指纹，再点「使用中继」。默认仅当前进程有效，也可勾选「在此手机上记住中继」以便重启应用后继续使用。断线时维持所选路由。需要使用原局域网连接或移除该配对时，先选择「恢复局域网连接」。手机主动开启后台提醒后，该电脑的匿名提醒也走选定中继，并需要电脑允许此路由读取后台状态。聊天、提问及桌宠沿用已有通道。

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
