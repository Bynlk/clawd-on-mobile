# 0.112 · 接管复核和 Claude 提问身份

保留 0.111 基线，复查完整桌面与手机入口。Windows 上的提问与读取审批共用已经核实的 Claude 交互进程身份。状态刷新替换对象时，只要原请求、会话、目录、进程创建时间与授权仍一致，就允许原手机回答一次。身份变化、歧义及失效回调均拒绝。

修改 host/mobile-questions.js、approval-binding.test.js 及必要的隔离测试。复跑伴侣测试、完整桌面双启动、Android 验签和原生隔离提问。保护测试及用户现有配置，未跟踪文件保留。修正 MuMu 证据措辞，核对本机旧快捷入口。风险是重复回答、错误来源和误把模拟器记作物理设备。

## 复核结果

保留 0.111 的中继、通知和审批。Windows 提问复用读取审批的进程创建时间与交互注册核验，同一请求可跨状态刷新回答一次。进程退出、PID 复用、项目变化或来源冲突均拒绝，失效后不恢复旧操作。

隔离完整桌面两次启动保留配对身份。真实 Claude Code CLI 配本地模型替身与 TLS 测试客户端，单选 Bravo、允许读取和拒绝读取各收到一个原请求结果，重复提交均被拒绝。旧体验入口已改接根目录 Start-Clawd-Mobile.cmd。此前 MuMu 允许轮的配对清理超时仍保留记录。

本项隔离验收 100%。Node 224 通过、2 跳过，Android 单元 214 通过，含界面 376 通过、2 跳过，APK v1/v2 验签通过。MuMu 是模拟器。本轮未操作手机，提问的 Android 端完整回包、实体机、日常会话及跨公网链路仍待验。

复测入口为 Start-Clawd-Mobile.cmd --check 和 node companion/tests/desktop-claude.js 私网测试地址 question，读取场景改用 allow 或 deny。日志在 companion/.work/112-*-final.log。
