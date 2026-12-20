# 0.134 · 外部 Codex 终端经伴侣局域网连续会话

将 0.133 的隔离交互式 Codex TUI 接入现有 Electron 宿主及 Android Kotlin LAN 流程。同一线程在原 PID 下接收一条合成回复请求。配对、桌面逐会话授权、TLS、原操作回执和只读查询复用生产调用链。Kotlin 测试跑在 JVM，不含手机界面点击。只运行本地模型替身、空白临时配置、临时桌面以及测试端口。测试脚本修订不得影响普通 app-server 或真实配置。
本项隔离联调完成度 100%。134-tui-lan-r4.log 记录 Android Kotlin 经真实 Electron 插件继续原交互线程，模型替身只收到一次，终端保持原 PID。首次冷编译期间桌面等待配对超时，暖跑发现夹具缺少 Codex home，修正后改为先编译 Kotlin 再生成邀请。无手机界面或真实账号。
