# 0.125 · 当前体验包覆盖安装回归

A16 在 API 35 只读 AVD 中安装 0.121 验签包，走现有手动邀请与真实 Windows LAN 建立测试配对。设置深色主题。以同签名的 0.124 包覆盖安装，核对存量主题、原配对编号与在线状态。移除测试配对并停止 AVD，桌面夹具正常退出。两包同 versionCode，此项仅覆盖数据兼容，不作为版本升级、降级或真实手机证据。记录原包与新包摘要、手机证据和日志。生产代码不改动。
0.121 APK SHA-256 67683C25CDBA6E4971DC1698DA17F866F4F64A982CC3DB9F94860E5B34D55B02，0.124 APK SHA-256 50D569EDB9E8596D5AAC4CE5A4E9A7A1412721FAC6A4E283098C1D93B0073704。两个 APK 证书摘要相同，包 dev.clawd.companion.preview，versionCode 1，versionName 0.1.0-dev。安装后设备 base.apk 哈希匹配，深色配置及同一在线配对编号保留。本项完成度 100%。隔离桌面日志为 companion/.work/125-phone.log。
