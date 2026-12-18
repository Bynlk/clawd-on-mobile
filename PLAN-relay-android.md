# 0.60 · Android 中继传输的跨语言验收

## 目标与范围

在 JVM 上让正式 Kotlin LAN 客户端通过 0.59 Node 中继读取既有配对的摘要。该阶段只提供内部、显式注入的回环入口，无产品 UI、配对格式、持久凭据、路由回退、外网或部署变化。

## 实现与风险

- `RelayTransport.kt` 建立回环外层 TLS，独立核验中继证书固定值，再发送仅含路由角色与凭据的 HTTPS 升级。严格限制响应头，只有合法 101 才可交给内层 TLS。不得预读取内层字节或允许 HTTP 明文回退。
- `LanClient.kt` 复用原有证书固定、超时、JSON 限额和授权解析。试验入口只请求 sync，用已配对电脑身份打开内层 TLS，未核验前不发送 LAN 密钥。
- `companion/tests/relay-peer.js` 与 Android JVM 测试使用合成电脑、隔离配置、生成的证书和套接字。测试端不接受公网地址。

## 验收

直接配对、授权并读取，然后通过双出站中继读取同一现有配对与摘要。拒绝错误的外层证书、错误的内层电脑证书、错误路由凭据、非回环配置和不合约的升级响应。撤销电脑端授权后不返回摘要、撤销路由后不能接入。直连行为保持。JVM 证据不包含 Android 实际 TLS 提供者、物理换网或公网部署。

Android 单元全套 185 项通过，包含 `RelayTransportTest` 两项。最终调试 APK 清单校验通过。Node 套件 147 项通过、2 项选跑跳过。复跑 Android 按 `companion/android/README.md`，可用 `--tests '*RelayTransportTest'` 定向。Node 复跑 `node --test 'companion/tests/*.test.js'`。设备实际 TLS 和跨网接入尚未验证。
