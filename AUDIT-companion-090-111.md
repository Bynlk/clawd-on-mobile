# Clawd Mobile 中转会话逐提交审计 · 2026-12-20

## 范围与读法

[会话原文](codex://threads/01a28978-2ef5-7ed2-9d3d-ee5b97050ebe) 共 5 轮，轮次页已到开头，3 个长轮次继续读取 nextItemCursor 至空。按时间重排后，逐轮页数为 1、2、18、59、1（含各轮首段）。各轮可见命令分别为 21、42、818、2597、0，非零退出分别为 5、8、90、241、0。包括查找无匹配、负例和环境失败，不能按退出数统计产品缺陷。工具输出按页取摘要，长日志可能截短，不复制敏感参数。模型标签与用户对路由的判断均不作为代码证据。

1. 01a28978 接手已有前台发送分支，48 项 Node 通过，Android 依赖解析失败。
2. 01a28981 交付 0.90。根项目测试与依赖失败、代理推送异常均有记录。后续核对远端已更新。
3. 01a28997 补 SDK 与依赖，处理单次同步、只读授权、并发续连和模拟器回读至 0.93。根工程与锁定副本的测试结果分开计算。
4. 01a28a83 从 MuMu 私网接入到 0.111。途中失败、补测、交付范围见下表。
5. 01a28d1e 仅询问模型身份，无代码变更。

[全区间](https://github.com/Bynlk/clawd-on-mobile/compare/c9ee67b530518f34117e33767c48f5e524d02623...45b1e56f74b942ab3210954013a8a6eb5a0f4062) 134 个文件，新增 8358 行，删除 332 行。各提交均含三份根文档。下表的文件数按父提交单独统计。逐项核对提交、规格、关键实现和测试，复跑在接管后工作树执行，未逐个回退旧提交构建。

接管时 develop 与远端均为 45b1e56f，索引与受跟踪工作区干净。原有 android/android 未打开、未暂存。companion/tests/settings-load-debug.js 是第 4 轮用过的独立设置页诊断脚本，未接入交付，保留未跟踪。此次其 SHA-256 为 66EF63FB402C927907F13899CBE08D967248EB6AFAEAF621E7CD8F00A147B36B。Git 不保存未跟踪文件的历史内容，无法倒证历次字节一致。

## 22 次提交

|提交与文件数|版本与声称交付|核查结果、失败及限制|复跑依据|
|---|---|---|---|
|[9e898f9e](https://github.com/Bynlk/clawd-on-mobile/commit/9e898f9e6f99bf2e05274df0090d162d3616b724) · 22|[0.90 中继发文字、查回执](PLAN-companion.md)|LanChat、chat、relay-history 增加前台写授权和原操作查询。初次 48 项通过时 Android 仍未构建，专用规格当时未入库，不能以此提交单独验收。后续 0.91 补齐。|N A W|
|[e0bf5d1d](https://github.com/Bynlk/clawd-on-mobile/commit/e0bf5d1d7e4b3065773498b5deda31632e89877f) · 3|[0.90 补记 揭示构建阻塞](PLAN-companion.md)|仅三份文档，记录插件下载和 SDK 缺口。代理和 GitHub 接口报错不能代替远端结果，提交已在 develop 祖先链。|历史|
|[ea983d50](https://github.com/Bynlk/clawd-on-mobile/commit/ea983d5068238e9e9e2fa5c1b4ef27f3924f1102) · 12|[0.91 只读与写权限隔离](PLAN-relay-foreground-send.md)|LanClient、lan.js 调整单隧道同步和读写能力，补入 PLAN-relay-foreground-send.md。固定等待从 100 增至 500 毫秒仍失败，最终补真实同步测试。|N A|
|[c487b609](https://github.com/Bynlk/clawd-on-mobile/commit/c487b6097ff0f693845943b8676f9d102de9bb57) · 14|[0.92–93 并发、空闲续连和 Codex 原线程](PLAN-relay-android-journey.md)|client、desktop、server 和旅程脚本支持并发及到期重挂。历史 API 35 模拟器发送一次、查一次、回复回读。现测原生队列和跨子网分别成立，未将其合并成新手机实测。|N W C|
|[91f9aae5](https://github.com/Bynlk/clawd-on-mobile/commit/91f9aae5619a7719292db9a8ecf3459f917291ec) · 10|[0.94 私网一键启动](PLAN-relay-private-start.md)|private-start、provision 生成独立配置，测错地址、占用端口和已存在目录。历史误选缓存码、邀请过期、回环绑定与证书地址不符经新夹具重验。MuMu 一发一查，撤权后手动切换。|N|
|[0725787b](https://github.com/Bynlk/clawd-on-mobile/commit/0725787b5b8c7549236c0e161a2a6240326570e1) · 30|[0.95 中继受管提问、命令决定和匿名提醒](PLAN-relay-managed-decisions.md)|Codex 受管适配器、授权票据与 Android 后台服务分离直连和中继，旧客户端能力断言先失败。MuMu 点击通知再手动确认是历史证据，未扩大到普通外部 CLI。|N A|
|[57f6f5c4](https://github.com/Bynlk/clawd-on-mobile/commit/57f6f5c4ad7ee1d32363dfc5f676febdad8a3b28) · 11|[0.96 完整增强桌面](PLAN-companion-desktop-start.md)|新增根启动器、桌面锁和缓存检查。首轮脚本参数错误后重测。旧本地快捷方式仍指向早期快照，接管时已在未跟踪的体验目录改接根入口。|D N|
|[555616ab](https://github.com/Bynlk/clawd-on-mobile/commit/555616ab3e8977cbf57ed227a25f85f373e34f94) · 8|[0.97 实时撤权](PLAN-relay-persistent-revocation.md)|revocations、self-host 先记录撤权再中断路由。历史缺私钥导致撤权失败已改为分离启动检查，测试同时接两端避免单端超时。依赖可信的最新撤权目录。|N|
|[1f6a06a4](https://github.com/Bynlk/clawd-on-mobile/commit/1f6a06a44221c4618e6b0c40ab961682c9cb5841) · 9|[0.98 私网证书轮换](PLAN-relay-certificate-renewal.md)|renew 预备新材料、过期恢复及回退。隔离测试覆盖旧身份拒绝，未替用户轮换证书。|N|
|[13f5fbd4](https://github.com/Bynlk/clawd-on-mobile/commit/13f5fbd44bf3179be1395c67faf29513d1a6b486) · 6|[0.99 跨子网实测](PLAN-relay-isolated-networks.md)|relay-networks 独立网络命名空间。重跑验证无默认路由、两端不能直连、授权摘要、一次提交与一次原单查询、重启及撤权。使用合成投递。|W|
|[c346c721](https://github.com/Bynlk/clawd-on-mobile/commit/c346c7218d6c771a6a3b5a278bd417124563aca1) · 11|[0.100 容器运行](PLAN-relay-container.md)|Dockerfile、Compose、container 导出和 smoke。历史 Docker Desktop 不可用，隔离引擎健康检查缺运行目录，修正后通过。此次仅重跑导出与构建声明，未启动容器或执行 Compose 部署。|N|
|[385573a2](https://github.com/Bynlk/clawd-on-mobile/commit/385573a2e283d9186b12bd97625c0b69f92f0c00) · 24|[0.101 从桌面领取中继配置](PLAN-relay-handoff.md)|桌面分享与取消、指定手机一次领取、TLS 客户端校验证书及地址。历史独立 Node 成功后 Electron 仍失败，后续修正并用 MuMu 重试。此次未重做手持端领取。|N A|
|[f70443ed](https://github.com/Bynlk/clawd-on-mobile/commit/f70443ed4a0f2fd8637fe19cdce93371a62f04cb) · 10|[0.102 账户和隔离](PLAN-relay-accounts.md)|accounts、manager 与命令行管理器加入一次性邀请、角色和路由撤权。核对跨账户拒绝、过期、停用及撤销后已有连接退出。|N E|
|[a72e195e](https://github.com/Bynlk/clawd-on-mobile/commit/a72e195ea7d7055e0e626034e00425f44be667f7) · 29|[0.103 本机网页管理](PLAN-relay-console.md)|回环静态资源、登录和下载、邀请与撤销。原测试正常领取通过，管理端成功后丢回包仍可重复点绑定，已按 0.113 修复。|N E|
|[d1a4103e](https://github.com/Bynlk/clawd-on-mobile/commit/d1a4103e02609294dbe1c788bad8396b8e229646) · 10|[0.104 点击通知](PLAN-decision-notification-entry.md)|MainActivity 和 BranchShell 消费一次导航，只去设备页，不自动选择或提交。模拟断言不能证明各厂商后台送达。|A|
|[5d4feb9c](https://github.com/Bynlk/clawd-on-mobile/commit/5d4feb9c4c7e7455186b792a236a33bc7df9058c) · 22|[0.105 直连 Claude 匿名提醒](PLAN-claude-direct-alerts.md)|BackgroundAlertsService、DecisionNotices 和 mobile-questions 分开管理两类授权。原 MuMu 读取决定与后续完整桌面不同，不能替代提问回包。|N A|
|[6a7f729b](https://github.com/Bynlk/clawd-on-mobile/commit/6a7f729b19443e3b5accced77cf35b382283184c) · 10|[0.106 多用户证书更新](PLAN-managed-relay-renew.md)|managed-cert、manager 和账号模块保留当前成员状态。重跑旧证书、密钥不配套、撤销、回退及网页更新后的 TLS 连接。|N E|
|[6a81d84e](https://github.com/Bynlk/clawd-on-mobile/commit/6a81d84e33a980c0b56a02bc81bc4b3bc15ace84) · 7|[0.107 撤权目录备份](PLAN-relay-ledger-backup.md)|ledger-backup 校验身份、内容、目标与并发撤权。恢复后原撤销继续生效，未检验丢失所有可信检查点的恢复。|N|
|[58c8adc2](https://github.com/Bynlk/clawd-on-mobile/commit/58c8adc2e8bcf8ebb15bc3c8419c2ba8078deb4a) · 9|[0.108 多用户灾备](PLAN-managed-relay-recovery.md)|managed-recovery 加密归档与独立权限快照取交集。回归旧账户、旧路由及新撤权，不以旧全量备份单独恢复权限。|N|
|[6076b9e0](https://github.com/Bynlk/clawd-on-mobile/commit/6076b9e05caeb33d728bac066bf0d4915e5e8169) · 9|[0.109 网页本机换证](PLAN-relay-console-refresh.md)|console 计算摘要、拒绝混用和陈旧响应，重新下载三文件。Edge 复跑错误凭据、过期页面、实际 TLS 和退出清空。|E|
|[7e864642](https://github.com/Bynlk/clawd-on-mobile/commit/7e864642da433ceef3584e36f3eb9385131a291e) · 14|[0.110 完整桌面读取批准与拒绝](PLAN-desktop-claude-approval.md)|claude、mobile-questions 和原生夹具修复进程对象刷新、后台到前台领取。历史遇到设置白窗、授权超时及误跑脚本。修复仅覆盖 Read，提问同类遗漏在 0.112 补齐。|N D C|
|[45b1e56f](https://github.com/Bynlk/clawd-on-mobile/commit/45b1e56f74b942ab3210954013a8a6eb5a0f4062) · 3|[0.111 记录 MuMu 两次决定](PLAN-companion.md)|只改文档。历史先有错码、旧实例占用、配对及 15 秒请求超时。两份 decision-ok 分别为 allow、deny，允许轮清理超时，拒绝轮正常结束。不能据此声称物理手机通过。|历史 D|

## 缺陷与证据

- [1367a630](https://github.com/Bynlk/clawd-on-mobile/commit/1367a630745206339adae4665b7f8513b62dc40c) 在本次完整审计前已修复 Claude 提问跨状态刷新丢失原进程绑定。原进程退出、PID 被复用、目录改变和多来源歧义均拒绝。体验目录快捷方式改接 [根启动器](Start-Clawd-Mobile.cmd) 属本地操作，不属于该提交。
- [69caa514](https://github.com/Bynlk/clawd-on-mobile/commit/69caa514691ef65db2d2069fcaf13bd0bb440192) 修复本次审计复现的 0.103 缺口。Edge 截断本地管理端已接受的绑定响应，修复前仍显示确认绑定，修复后只保留登录核对入口，重新选择原文件可登录，绑定仅一次。合入前后均通过。[测试](companion/tests/relay-console-smoke.js) 和 [规格](PLAN-relay-enrollment-receipt.md)。
- 既有根工程 windows-audit-554 重跑 1 过 1 失败。第二个断言按单行字符串定位 reload，当前 [src/main.js](src/main.js#L4353) 使用多行参数，四项清理都在重载前。基线到目标的根源码和该测试无差异。保留失败，不改锁定上游，也不声称实际崩溃恢复已验证。历史根套件还出现过缺依赖、ACL、安装器模板、资产和 Hook 断言失败，未全量重跑根工程。

## 证据索引与复跑范围

- **N** 本次 97 项定向全部通过。修复后 node --test companion/tests/*.test.js 得 224 通过、2 跳过。两项为可选原生进程，见 C。输出在本地 companion/.work/audit113-node.log 和 audit113-full.log。
- **C** 本次以 COMPANION_CLAUDE_SMOKE=1 和 COMPANION_CODEX_SMOKE 指向本机 Codex 可执行文件，串行运行 claude-delivery.test.js、codex-live.test.js，5 项通过，包括两个选跑。原生进程只对本地响应替身，未使用日常账号。结果在 audit113-native.log。与 N 有重叠，不相加。
- **E** 本次独立 Edge 执行 relay-console-smoke.js。真实本机管理服务、合成凭据、临时目录。原场景通过，新增断言先失败，修复后两轮通过，末轮目录 console-check-MYEKG0。
- **W** 本次 WSL 隔离 Linux 运行 [relay-networks.js](companion/tests/relay-networks.js)，独立网络命名空间内双端 TLS 和撤权通过，无公网或物理网络切换。
- **D** 接管复核 0.112 的 Start-Clawd-Mobile.cmd --check 隔离双启动，以及 desktop-claude.js 的 question、allow、deny。真实 CLI 和桌面配本地模型替身及 TLS 测试客户端。对应 112-launch.log、112-*-final.log。历史 0.111 结果目录 desktop-check-TW6vQK 和 desktop-check-aVMHqK。
- **A** 接管复核 0.112 已跑 Android 离线构建，复用任务缓存的单元 XML 为 214 通过。独立 uiSmoke 重新编译运行，含界面 376 通过、2 跳过。APK v1/v2 验签通过。0.113 只改管理页和浏览器测试，未变更 Android 或桌面。未重装模拟器。以上本地证据目录均相对 companion/.work，不随 Git 分发。
- **历史** 只作既有记录或产物核对。Git 能证明文件范围，不能证明当时命令全部成功。未重做历史 874 项上游矩阵、Docker Engine 演练或 MuMu 的全部点击。物理机相机与密钥库、厂商锁屏与省电、真实外部会话、多手机并发、VPN 或公网、正式升级回滚与发布仍无本次验收。未接触真实会话，未修改系统网络或对外发布。
