# 0.136 · Claude Code 连续对话全链路回归

A08 复用现有可选 Windows Claude 控制台和 Android Kotlin LAN 用例，在最新桌面代码上复验授权、只读与发送、原进程回包、原操作状态和撤权。临时 Claude 配置、本地模型替身、隔离 Electron 和正式 Android Kotlin 客户端。此轮不操作用户终端，不把 Kotlin JVM 断言称为手机界面或真机。生产代码无变动时只同步验证结果与三份进度文件。
本项隔离验收完成度 100%。COMPANION_CLAUDE_SMOKE=1 与 COMPANION_CHAT_JOURNEY=1 选跑 4 项通过，见 companion/.work/136-claude-lan.log。当前会话为隔离原生终端，未验证普通日常会话或 Android 页面实操。
