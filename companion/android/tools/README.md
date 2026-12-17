# Android 系统桌宠离线采样

从仓库根目录执行。依赖本地 Git 对象、Python、Pillow、Playwright 和已安装的 Edge。采样环境使用 Pillow 12.2.0、Playwright 1.60.0、Edge 159.0.4402.55。脚本不会下载浏览器或素材。运行会覆盖选定状态的 PNG 和 JSON。

```powershell
python -X utf8 companion/android/tools/sample_pet_motion.py --theme clawd --state working
python -X utf8 companion/android/tools/sample_pet_motion.py
```

省略参数时生成三套各九种状态。可指定 `--channel chrome` 使用本机 Chrome。使用独立无头进程和临时浏览器上下文，阻断网络请求。脚本只读取固定提交的可信 SVG，禁止改成直接执行外部输入。不同浏览器版本的抗锯齿与字体可能不同。

## 素材来源

固定提交 `bb0f7767121baea962322d232a3181195fe49d43`。用 `git show` 读取 `themes/<角色>/theme.json` 的 `states[状态][0]`。Clawd 来自 `assets/svg/`，其余来自 `themes/<角色>/assets/`。表内省略各自的 `clawd-`、`calico-`、`cloudling-` 前缀。

| 状态 | Clawd | Calico | Cloudling |
|---|---|---|---|
| idle | idle-follow.svg | idle-follow.svg | idle.svg |
| thinking | working-thinking.svg | thinking.apng | thinking.svg |
| working | working-typing.svg | working-typing.apng | typing.svg |
| juggling | headphones-groove.svg | working-juggling.apng | juggling.svg |
| sweeping | working-sweeping.svg | working-sweeping.apng | sweeping.svg |
| carrying | working-carrying.svg | working-carrying.apng | carrying.svg |
| notification | notification.svg | notification.apng | notification.svg |
| error | error.svg | error.apng | error.svg |
| attention | happy.svg | happy.apng | attention.svg |

旧 `android/app/src/main/assets/svg/` 只作对照。八个 APNG 与锁定源逐字节相同。忽略换行符后，Clawd 的 working、juggling、sweeping、carrying、notification、error 六个 SVG，以及 Cloudling idle，仍与锁定源不同。输出全部取自上述固定提交。

## 时序与透明边缘

- SVG 以 576 × 576 透明画布居中等比渲染。暂停 CSS 动画后逐次设置时间。脚本动画固定随机种子并推进虚拟时钟，回调步长最多 1/60 秒。每张贴图记录一段动画，未模拟桌面鼠标跟随。
- `WINDOW` 按表中顺序列出毫秒采样窗口。单主周期尽量取完整周期，如 Clawd 思考 12 秒、清扫 10 秒。多个周期叠加时取代表片段，Clawd 打字取 4.2 秒以对齐双手与身体弹动，搬运取 2.4 秒以对齐步态。次要动作在循环边界可能不连续。
- APNG 由 Pillow 依次解码合成帧，跳过独立封面。按累计时间取整到毫秒。超出预算时合并相邻时间段，取每段首帧、累加持续时间。保留原始播放总时长，亚毫秒取整误差不超过 0.5 毫秒。
- 目标约 12 帧/秒，每状态最多 48 帧，长周期降低采样频率。全段共用所有非透明像素的联合边界，等比适配 184 × 184 区域，四边至少留 4 像素透明空间。相邻相同帧合并时累加时长。
- 输出目录为 `app/src/main/assets/pet-motion/<角色>/`。透明 PNG 每行 6 格，从左至右逐行读取。JSON 的 `size` 为 192，`columns` 为 6，`durations` 每项为一帧的毫秒数。最后一行空格不播放。

复核时对照脚本打印的源文件、帧数、总时长和裁切范围。相同 Edge 版本复跑 Clawd idle 时，帧数、时长和裁切范围一致，部分像素的透明度有差异，不保证 PNG 哈希相同。检查第一帧、中间帧、最后一帧及连续动作，特别留意 Clawd 键盘、Calico 尾巴、Cloudling 纸飞机和发光边缘。离线贴图检查不覆盖 Android 的状态映射、窗口播放或动态触摸区域。
