# 0.133 · 外部 Codex 终端连续对话隔离验证

A07 用普通 Codex CLI 交互启动路径，在独立 Windows 控制台、临时项目和空白 CODEX_HOME 中运行。复用本地模型替身，初轮内容和恢复结果为固定合成文本。读取正式会话日志定位已有线程，经现有伴侣生产队列适配器发送一条消息，只接受同一日志内的一次新回复，控制台进程仍在。禁止调用日常 CLI 配置、外部模型或私人项目。验收仅为隔离终端，Codex Desktop、真实账号和完整手机链路另列。

隔离终端续聊验收 100%。使用已安装 Codex v0.179.0-alpha.5.1、Python 3.13 和单独安装于 companion/.work 的 pywinpty 3.1.2。CLI 默认常驻模式提示本机缺完整包，使用其 --no-daemon 参数验证。选跑需要 COMPANION_CODEX_SMOKE 指向 codex.exe，COMPANION_TEST_PYTHON 指向 python.exe，COMPANION_TEST_WINPTY 指向单独安装目录和 COMPANION_CODEX_TUI=1。本地模型请求计数为 1，原日志内唯一新回复，保留 133-tui-final.log。另跑默认 app-server 模式验证同项目双线程，见 133-appserver-regression.log。生产实现未变。
