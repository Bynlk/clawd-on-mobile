# 0.135 · Android 界面续聊隔离交互终端

A07/A04 用 API 35 独立 AVD、当前验签 APK、隔离私网中继和外部 Codex 交互终端验证完整手机界面。配对后只先授摘要，明确授权后用手机手动发送一条合成消息，读取原线程唯一回复及回执。统计发送、查询和异常，移除配对与临时凭据。复用 0.133 伪控制台及既有中继测试夹具。未验证实体机、真实账户、Codex Desktop 或公网。

本项隔离模拟器验收 100%。实际使用 0.124 签名 APK，API 35 AVD 通过 ADB reverse 接入本机隔离中继，和桌面真实局域网地址配对。摘要授权时手机只读且零历史或发送，授权后进入保护详情。一次手动发送 TestMobile，出现未知回执，点查交付一次；原 Codex TUI 日志和手机渲染的回复摘要匹配。trace 见 companion/.work/135-delivery.json，sends=1、checks=1、unexpected=0。撤权后详情关闭。手机本地移除，夹具停止后临时 lan.json、中继配置和邀请删去，反向端口和 AVD 清理。第一轮选择脚本只打开分组，实际通过最近页选择唯一会话继续。选跑采用 relay-android-journey.js --native --terminal 与 PLAN-external-codex-tui.md 的独立 Python 依赖。
