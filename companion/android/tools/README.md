# Android 系统桌宠离线采样

从仓库根目录执行。依赖本地 Git 对象、Python、Pillow、Playwright 和已安装的 Edge。采样环境使用 Pillow 12.2.0、Playwright 1.60.0、Edge 159.0.4402.55。脚本不会下载浏览器或素材。运行会覆盖选定状态的 PNG 和 JSON。

```powershell
python -X utf8 companion/android/tools/sample_pet_motion.py --theme clawd --state working
python -X utf8 companion/android/tools/sample_pet_motion.py
python -B -X utf8 companion/android/tools/check_pet_motion.py --reference companion/android/tools/pet-motion-reference.png
python -B -X utf8 companion/android/tools/check_pet_registration.py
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
- 目标约 12 帧/秒，每状态最多 48 帧，长周期降低采样频率。相邻相同帧合并时累加时长。
- 输出目录为 `app/src/main/assets/pet-motion/<角色>/`。透明 PNG 每行 6 格，从左至右逐行读取。JSON 的 `size` 为 192，`columns` 为 6，`durations` 每项为一帧的毫秒数。最后一行空格不播放。`canvasScale` 乘以原设置的物理边长得到动作画布边长。

## 0.25 角色坐标与验收

按锁定版本 `src/renderer.js` 的 `applyNormalizedLayoutStyle`，以 576 CSS 像素为统一离线参考宽度。以主题中心和基线为原点，用可见高度比例、内容高度和每文件倍率求单位长度，叠加文件向右及向上的像素偏移。参考窗口宽度会影响固定像素偏移的相对大小。保留跳跃等源动画位移。

Calico 按原图宽度归一化到 266 逻辑单位，APNG 自然高度按底边定位，待机 SVG 扣除 4:3 图像在方形截图中的上下留白。按上表顺序读取的 `fileScales` 为 1.015、1.2、1.2、1.2、1.25、1.4、1.02、1.25、1.2，并应用各自的 `fileOffsets`。

将所有九种状态的非透明联合边界等比映射到 184 × 184，保留同一个原点。画布倍率等于联合边界最长边除以待机边界最长边。只将可见范围的外接矩形向外取整，按小数坐标重采样。LANCZOS 输出限在外接矩形内，四周至少四行四列保持全透明。即使指定单状态也采样整个主题计算边界。若窗口或源素材改变，须整套重新生成。

| 角色 | canvasScale | 192 单元中的中心横坐标、基线纵坐标 | 帧数 |
|---|---:|---:|---:|
| Clawd | 2.3604061 | 101.144、185.468 | 352 |
| Calico | 1.7457924 | 99.773、146.029 | 360 |
| Cloudling | 2.5071429 | 94.165、137.175 | 403 |

检查脚本读取本地提交 `e837d936` 保留的 0.23 待机资源。对比 mdpi 下 32、64、96、128 dp 双线性缩放后所有待机帧的平均可见长边（透明度至少 128）。同时逐格检查任意非零透明度的像素边界、同主题倍率、帧数与时间。运行检查时不要启用 Python 的 -O 选项。可选的 [64 dp 中间帧参考图](pet-motion-reference.png) 用于核对各状态的相对大小，未模拟 Android 屏幕限幅。

### 固定参考点复核

`check_pet_registration.py` 在内存中复采，对现有贴图只读。见 [27 项变换与逐档误差](registration.md)。按上游 centerX、baselineY、文件倍率与偏移独立反算各源图的参考点。用实际传给 Pillow 的取样框、缩放和粘贴坐标推算该点在单元中的位置。以首次采样冻结的联合跨度、待机跨度和主题锚点作对照，比例偏差超过 5% 或任一档定位误差超过 2 dp 即失败。

误差按 mdpi 计算，取整画布投影与理想投影的欧氏距离，加上同一时刻已存帧和复采帧的最大透明度加权重心差折算值。始终对照同一时刻，保留原始跳跃。Clawd 庆祝动画的金色闪星单独按阶跃时序出现，曾观察到第 28 帧整幅重心复采差 4.9825 px。该动作使用原始本体色 #DE886D（各通道容差 12）核对位置，整幅差异另列为 all_alpha_px。不同复跑的闪星差异可能不同。

复核时对照脚本打印的源文件、帧数、总时长和裁切范围。相同 Edge 版本复跑 Clawd idle 时，帧数、时长和裁切范围一致，部分像素的透明度有差异，不保证 PNG 哈希相同。检查第一帧、中间帧、最后一帧及连续动作，特别留意 Clawd 键盘、Calico 尾巴、Cloudling 纸飞机和发光边缘。离线贴图检查不覆盖 Android 的状态映射、窗口播放或动态触摸区域。
