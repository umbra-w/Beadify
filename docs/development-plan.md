# 图纸生成质量改进

2026-12-26 · DONE · 基线 `df50cd4`。独立复查未发现未解决的 P0/P1。

- 在 `app/src/main/java/com/perlerbeads/generator/algorithm/GridSampling.kt:12` 按覆盖面积与 Alpha 加权，卡通模式用错开半档的两组直方图合并近色。`GridSampling.kt:86` 沿笔画检查同色邻格，保留透明底细线。
- 在 `app/src/main/java/com/perlerbeads/generator/algorithm/ColorQuantizer.kt:174` 用加权 Oklab 质心重选实体豆色，最多迭代四轮。重复色位优先补给能减少误差的颜色。`ColorQuantizer.kt:301` 在符合合并阈值的主色中选最近色。
- 在 `app/src/main/java/com/perlerbeads/generator/algorithm/Pixelation.kt:104` 将自动清理限定为 1～2 格、Oklab 色差不超过 15 的近色块。`IslandCleanup.kt:25` 保护斜接笔画，只向稳定邻块合并。编辑页手动清理仍可清除高反差单点。

## 验证

```powershell
.\gradlew.bat --offline testDebugUnitTest assembleDebug assembleDebugAndroidTest
.\gradlew.bat --offline assembleRelease
```

两次构建均输出 `BUILD SUCCESSFUL`。单元测试 167 项通过，失败和跳过均为 0。`apksigner verify --verbose` 输出 `Verifies`，APK v2 签名有效。

Android 35 x86_64 模拟器安装本次 Debug APK 及测试 APK 后运行下列命令，输出 `OK (2 tests)`。

```powershell
adb -s emulator-5580 shell am instrument -w -e class 'com.perlerbeads.generator.AppRuntimeTest#pixelation_withRealBitmap_respectsMaxColorsAndIslandCleanup,com.perlerbeads.generator.AppRuntimeTest#test_generate_fromRealCameraPhoto_doesNotHangOrCrash' com.perlerbeads.generator.test/androidx.test.runner.AndroidJUnitRunner
```

`app/src/androidTest/java/com/perlerbeads/generator/AppRuntimeTest.kt:311` 验证限色、近色去噪和白色高光。`AppRuntimeTest.kt:367` 的 3000×4000 四色位图生成 50×67 网格耗时 286 ms，低于 2000 ms 上限。未测真机或实拍照片。

## 样图对照

[输入、原版与优化版](benchmarks/pattern-quality.png)使用同一 MARD 色板、最多 16 色，关闭抖动和相似色合并。桌面 JVM 以相同的 ARGB 数组模拟 Bitmap 读取，分别调用两版 `Pixelation.kt:40` 的生成入口。人物和风景取自本目录下的 `benchmarks/bench_chibi_source.png` 和 `benchmarks/bench_landscape_source.png`，宽度 28 格，卡通模式开启自动清理。

- 64×48 合成渐变用写实模式，关闭自动清理。实际使用色数从 13 种增至 16 种，Oklab 距离乘 100 后的均方根由 6.1512 降至 5.5715。渐变及指标见 `app/src/test/java/com/perlerbeads/generator/algorithm/PatternQualityTest.kt:107`。
- 28×28 合成图含 25 对近色杂点和 2 个深色点。原版保留 25 对杂点、去掉两个深色点。新版去掉全部近色杂点，保留两个深色点。相应回归用例见 `PatternQualityTest.kt:87`。
- 透明底和白底单像素直线均通过 20 倍缩小测试，见 `PatternQualityTest.kt:63`。斜向轮廓在四邻域下也会被计为孤岛，因此不能单凭四邻域孤岛数判定去噪效果。

## 参数和工作流修复

2026-12-26 · DONE · 基线 `514d077`。独立复评无未决 P0/P1。下列实现路径相对 `app/src/main/java/com/perlerbeads/generator/`。

- `ui/settings/SettingsScreen.kt:104,192,361` 支持逐格调宽，保存进入豆仓前的草稿，照片合并提示改为从 0 或 5 开始。`ui/crop/CropScreen.kt:68` 返回时使用原图，`ui/crop/CropGeometry.kt:78` 修复全景图拖动异常。
- `data/PaletteRepository.kt:110` 保留色板与库存的空交集。`ui/editor/AppViewModel.kt:227,261,378` 刷新文字颜色，拒绝切到空色板，丢弃计算期间已失效的结果。`data/ColorSystemMapping.kt:39` 对重号附上 MARD 编号，漫漫的 S4 可分别显示为 S4(R18) 和 S4(R24)。
- `ui/editor/AppViewModel.kt:177,561,1014,1075` 将品牌、色号和画笔纳入编辑历史，排除操作只改当前图纸。新项目保存品牌。旧项目根据首个有效格的色号和 HEX 尝试匹配，无法唯一识别时沿用当前品牌。
- `ui/editor/AppViewModel.kt:718,973,1156` 避免再次套用旧板进度，按当前品牌解析 CSV，传递 PDF 导出选项。`data/CsvCodec.kt:20,85` 保留圆框位置，框外标为透明，未知色号报告行列。`export/PdfExporter.kt:79` 按整图镜像后分页。`ui/components/GridRenderer.kt:20` 根据格宽缩放长色号。

### 测试结果

```powershell
.\gradlew.bat --offline testDebugUnitTest assembleDebug assembleDebugAndroidTest
adb -s emulator-5580 install -r -t app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5580 install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5580 shell am instrument -w com.perlerbeads.generator.test/androidx.test.runner.AndroidJUnitRunner
.\gradlew.bat --offline assembleRelease
& "$env:ANDROID_HOME/build-tools/35.0.0/apksigner.bat" verify --verbose app/build/outputs/apk/release/app-release.apk
```

Gradle 输出 `BUILD SUCCESSFUL`，175 项单元测试通过，无跳过。Android 35 x86_64 模拟器输出 `OK (28 tests)`，签名校验输出 `Verifies`。模拟器运行 Debug 构建，未在实体手机上验证。首次给旧 APK 运行 7 项新增流程用例，输出 `Tests run: 7, Failures: 7`。修复后这 7 项通过，随后增加旧图纸、空品牌和生成中更换色板用例。

- `app/src/androidTest/java/com/perlerbeads/generator/PatternWorkflowTest.kt:54,66,89,99,122,265,294,319,609` 覆盖库存、撤回、导入、重开、重号、圆形进度和文字生成。文字实测 4 种字体 × 3 种配色 × 4 个字号，含透明、填白、描边和阴影组合。
- `app/src/androidTest/java/com/perlerbeads/generator/PdfOptionsTest.kt:24` 通过 Android PdfRenderer 检查分页镜像、白色号、辅助线和不附统计表。`app/src/test/java/com/perlerbeads/generator/ui/crop/CropAspectRatioTest.kt:92` 覆盖 288 组固定比例拖动。
- 同日模拟器界面复验，选中 28 格、真实、16 色、自动清理和圆形，进入豆仓再返回，参数均保留。加一格生成 29×29 圆板，共 665 粒。

### 算法对照

[六种结果对照图](benchmarks/algorithm-trial.png) · [30 组指标](benchmarks/algorithm-trial.csv) · [2,888 组参数结果](benchmarks/parameter-sweep.csv)

在桌面 JVM 上使用应用的 Kotlin 生成器，Bitmap 由等价的 ARGB 读取接口提供。对本机 scikit-image 的 astronaut、chelsea、coffee 照片与仓库两幅插画运行 2,600 组 MARD 设置，涵盖卡通和真实、抖动及清理开关、五档限色、0 到 60 的全部 13 档合并阈值。另用风景插画跑 6 款色板 × 6 种宽度 × 2 种模式 × 2 档抖动 × 2 档清理，288 组。尺寸、颜色归属与色数上限检查通过。

`benchmarks/parameter-sweep.csv:159,183,679,703,1199,1223` 对比真实模式、16 色、开启清理、关闭抖动。合并阈值从 0 提到 15 时，三张照片的用色分别从 16 种减少到 5、3、5 种。

六种方法均用 MARD、宽 50 格、上限 16 色、合并关闭。照片用真实模式，插画用卡通模式。候选方法仅在实验中使用，未接入应用。对照的是以下实现思路在 Beadify 采样和 Oklab 匹配下的表现。

- [PinDou 保边抖动](https://github.com/better12138/PinDou/blob/2f04f1275ee593bee2aceef72a1a97d75d4b5705/src/imageToBeads.ts#L666-L749)采用蛇形扩散。实验将源色边缘和跨色阈值设为 8 和 13，扩散强度为 0.4，单通道限幅为 12。
- [smart-downscaler 邻域优化](https://github.com/pixagram-blockchain/smart-downscaler/blob/2a1a4339e85cba4b39e888b8a3ed53de5f36b91e/src/pipeline/refine.rs#L135-L315)使用近色邻格的一致性。实验最多迭代 3 轮，源色差 4 到 10 线性衰减，候选色差比最近色最多增加 3。
- [bead-core 高频限色](https://github.com/whr810012/bead-core/blob/5b2431786e662c83313e26c9cd827979438e37ef/src/remap/limitColors.ts#L42-L63)先对全色板匹配，保留使用最多的 16 色，再重映射其余豆色。

`benchmarks/algorithm-trial.csv:2–19` 的三张照片合计 5,800 格。色差为相对每格采样代表色的 Oklab 向量均方根乘 100，按格数合并。邻域指标先分别求 3×3 有效区域的平均向量。周围八格都没有同色豆时计一个孤点，可能包括眼睛或高光。

| 方法 | 单格色差 | 邻域色差 | 孤点 |
|---|---:|---:|---:|
| 直接匹配 | 4.03 | 2.51 | 582 格 |
| 自动清理 | 4.52 | 2.65 | 287 格 |
| 常规抖动 | 5.90 | 3.19 | 629 格 |
| 保边抖动 | 4.07 | 2.44 | 625 格 |
| 邻域优化 | 4.09 | 2.62 | 415 格 |
| 高频限色 | 4.75 | 2.90 | 567 格 |

## 五种生成模式和实时预览

2026-12-26 · DONE · 基线 `77b14ef`。独立复评无未决 P0/P1。以下实现路径相对 `app/src/main/java/com/perlerbeads/generator/`。

- `algorithm/GridSampling.kt:21–22,223–247` 让卡通模式保留连贯的浅色和彩色细线及格心高光。真实模式按面积和透明度计算 Oklab 均值。`algorithm/ColorQuantizer.kt:177` 在真实模式限色时比较替换单个色号的收益，最多交换四次。
- `algorithm/Pixelation.kt:55–74` 接入三种新模式。`algorithm/PatternMapping.kt:11,81` 分别用于精细还原的保边抖动和易拼模式的邻域优化。`algorithm/PixelSnapper.kt:13,38` 从重复边缘估计格宽，修正取色位置。可从 `ui/crop/CropScreen.kt:87` 使用整图，到 `ui/settings/SettingsScreen.kt:191` 手动采用建议。边缘不足时不推荐格宽。
- [实时预览](screenshots/pattern-preview.png)在 `ui/settings/SettingsScreen.kt:68` 核对请求，`ui/settings/PatternPreview.kt:60,103` 共用网格和圆框计算预览与用量。极长图超出按堆大小估算的内存预算时提示缩小格数或裁剪。`ui/editor/AppViewModel.kt:361,596` 拒收过期预览和 AI 响应，`ui/editor/EditorScreen.kt:164–170` 随新网格重置视图。

### 卡通和真实怎么选

[六张样图对照](benchmarks/mode-compare.png)和[24 组结果](benchmarks/mode-compare.csv)使用同一 MARD 色板，宽 28 或 50 格、限 16 色，关闭抖动、合并和清理。桌面 JVM 对比本轮改动前后的 Kotlin 生成器。参考色独立按每格像素覆盖面积求 Oklab 均值，表中误差为到参考色的均方根乘 100。保留细线会增大该指标。

| 50 格照片 | 真实旧版色差 | 真实新版色差 | 孤点变化 |
|---|---:|---:|---:|
| 宇航员 | 4.82 | 4.43 | 307 → 288 格 |
| 猫咪 | 3.31 | 3.28 | 140 → 142 格 |
| 咖啡 | 3.66 | 3.63 | 135 → 157 格 |

`benchmarks/mode-compare.csv:4,8–9,12,15–25` 中，深底细线图的卡通输出从单色背景变成五色，卡通人物仍使用 5 色且无孤点。同样的人物用真实模式消耗 16 色，有 134 个八邻域孤点。照片两种宽度的真实模式色差均下降，但部分图的孤点增多。

### 本轮验证

✅ 重跑上文「参数和工作流修复」的 Gradle、ADB 和签名校验命令。Debug 与 Release 均为 `BUILD SUCCESSFUL`，191 个单测通过，失败和跳过均为 0。Android 35 模拟器输出 `OK (33 tests)`，发布包输出 `Verifies`，v2 签名有效。

`app/src/test/java/com/perlerbeads/generator/algorithm/PatternQualityTest.kt:40,93,107,117,156` 覆盖感知混色、边界白线、彩色线、交点、高光及换色误差。`PixelSnapperTest.kt:37,57` 回归插值与大面积留白。共享编辑、色板、项目、导出及旧采样流程均随全套测试复验。

`app/src/androidTest/java/com/perlerbeads/generator/PatternWorkflowTest.kt:351,401,429,494,529` 覆盖五种模式、圆形统计和过期结果。AI 响应由模拟器本地回环服务提供。1500×1440 合成图生成 50×48、16 色预览末次耗时 982 ms。模拟器手动核对像素画 29×23、385 粒及快速切换后的真实模式 98×65、6370 粒，预览与编辑页一致。未测试真机。

## 八个页面的流程回归

2026-12-26 · DONE · 基线 `693753d`。独立复评无未决 P0/P1。沿用第 46–51 行命令，设备换为 `emulator-5582`。两次构建输出 `BUILD SUCCESSFUL`，单测 193 项通过，失败和跳过均为 0。Android 35 修前 33 项中 1 项失败，修后 `OK (39 tests)`。签名校验输出 `Verifies`。
- 首页、裁剪和设置页走过相册、拍照、取消、整图、裁剪、五种模式、空色板和空库存。`ui/home/HomeScreen.kt:60` 接入系统拍照，`ui/editor/AppViewModel.kt:878,966,1232` 拒收过期文字结果、提示导入失败并校正照片方向。`PatternWorkflowTest.kt:245,564,586,609` 覆盖异常输入、旋转和文字组合。
- `ui/palette/PaletteManagerScreen.kt:62,128` 在保存时应用各品牌勾选和色号，返回时丢弃。`ui/projects/ProjectsScreen.kt:50` 删除前确认。`ui/editor/EditorScreen.kt:133,857` 统一两个返回入口。`ui/editor/AppViewModel.kt:1034,1044` 在后台暂存并恢复未保存图纸，不保存原图和撤回栈。实测进程被回收后恢复 1687 粒，见 `PatternWorkflowTest.kt:140,205` 的草稿测试。
- `algorithm/FloodFill.kt:17` 与 `ui/editor/AppViewModel.kt:489,530` 按圆框编辑。`ui/editor/EditorScreen.kt:221,313` 同步圆框位置并识别静止长按。50×50 卡通样图去背景从 1976 粒变为 829 粒，提示从误报 1671 粒改为 1147 粒。`export/Exporter.kt:296` 写完再发布。核对了两种 PNG 的尺寸和两种尺寸 PDF 的文件头尾，采购清单与图纸 CSV 回导均为 829 粒。
- `ui/board/BoardWorkScreen.kt:314` 与 `ui/editor/AppViewModel.kt:759` 区分单击、双击，依次寻找未完成板。10×10 图纸从 250% 切换板规格后只勾到目标 A02。`PatternWorkflowTest.kt:224` 覆盖回绕与空板。`ui/editor/EditorScreen.kt:594` 可重新配置 AI 地址。成功和迟到响应使用本地回环服务，分享只到系统选择器，未测真机或线上服务。
- 2026-12-26 发布 v1.3.0（`app/build.gradle.kts:15–16`，版本码 4）。沿用第 46–51 行命令，193 项单测和 39 项 Android 测试通过，发布包 v2 签名有效。在 Android 35 上从 GitHub v1.2.0 用 `adb -s emulator-5582 install -r release/Beadify-v1.3.0-release.apk` 覆盖安装，输出 `Success`。重开旧项目仍为 10×10、100 粒，A02 进度为 1/1（`ui/editor/AppViewModel.kt:718,1057`）。

## v1.4.0 图片类型与制作效果

2026-12-27 · DONE · 基线 `59a40e5`。方案审查、实现评审和修复复评无未决 P0/P1。[设置页截图](screenshots/settings-v1.4.png)和[逐图数据](benchmarks/effects-v1.4.csv)。

- `app/src/main/java/com/perlerbeads/generator/ui/settings/SettingsScreen.kt:147–168,282–313` 分开选择图片类型和效果。`PatternPreview.kt:36–39,77–82` 按总格数 ≤900、≤2500、≤6400 和更大分配 16、24、32 和 48 色上限。像素画单独记住上限，默认不限。
- `algorithm/Pixelation.kt:74–95` 让像素画跳过扩散、合并与清理。更好拼先按邻域调整，再清理色差 ≤8 的孤立单颗。更精细默认采用 40% 保边抖动，可调 10%～100%。`algorithm/PatternMapping.kt:24–40` 保护纯色插画。18 组插画精细档从首轮合计 1232 颗散豆降至 10 颗，与均衡持平。
- `algorithm/AssemblyEstimate.kt:9–40` 按八邻域判断散豆，沿右侧和下侧计异色边。只统计可见格子，难度为相对估计。`ui/settings/PreviewPanel.kt:93–111` 限定放大区域并等比显示竖图。
- `model/Model.kt:42–61`、`data/SettingsStore.kt:40–50`、`data/ProjectCodec.kt:64–67,124–126` 迁移旧模式，避免照片限色在重启后串到像素画。`ui/editor/AppViewModel.kt:951,1015–1017,1076–1078` 让文字画笔优先使用成图已有色，保存并恢复项目的制作效果。

### 同图对照

桌面 JVM 用 ARGB 适配器调用实际 Kotlin 算法。六张 scikit-image 照片和三张仓库插画各用 28、50、80 格宽度，MARD 不限色或限 16 色。见 `benchmarks/effects-v1.4.csv:2–109,110–163`，limit 为 0 表示不限。每档照片共 90,372 格。以面积采样色为参考，误差为按格数加权的 Oklab 均方根距离乘 100，局部误差先在 3×3 邻域平均。

| 照片效果 | 散豆 | 异色相邻 | 单格误差 | 局部误差 |
| --- | ---: | ---: | ---: | ---: |
| 更好拼 | 5086 颗 | 62028 处 | 3.697 | 2.548 |
| 均衡 | 9971 颗 | 82299 处 | 3.586 | 2.431 |
| 更精细 | 11933 颗 | 97629 处 | 3.686 | 2.157 |

36 组照片中，更好拼的散豆和异色相邻均少于均衡，更精细的局部误差均低于均衡。更好拼的单格误差略升，更精细需要更多换色。

### 回归与覆盖升级

沿用第 46–51 行命令，Android 35 测试设备换为 `emulator-5586`。Debug、Release 均输出 `BUILD SUCCESSFUL`，195 项 JVM 测试失败和跳过均为 0，Android 输出 `OK (42 tests)`，签名校验输出 `Verifies`。以下命令分别用于全新安装和已准备 v1.3.0 项目的专用模拟器。

```powershell
adb -s emulator-5582 install release/Beadify-v1.4.0-release.apk
python -X utf8 -B scripts/check_ui_branches.py emulator-5582
adb -s emulator-5584 install -r release/Beadify-v1.4.0-release.apk
```

- `navigation/Screen.kt:5–12` 的八个页面均走过。`scripts/check_ui_branches.py:136–455` 在 600×1200、240 dpi 模拟器通过 10 组 79 项检查。覆盖相册、相机、文字、编辑工具、品牌、分板、保存返回、项目删除、CSV 导入和豆仓。读回两份 PNG、两种豆径 PDF 和两份 CSV。26×24 图纸与采购清单逐色一致，共 11 色、624 粒。
- 补充实操覆盖四种裁剪比例、缩放复位、20 和 200 格、自动和手动限色、两种抖动、清理和轮廓开关、横竖圆板、空色板和零库存、平替撤回、镜像及三档网格线。29×23 像素画预览和编辑均为 385 粒。300 dpi 下竖图放大可见统计与关闭按钮。圆板编辑后回收进程，恢复 432 粒。
- `app/src/androidTest/java/com/perlerbeads/generator/PatternWorkflowTest.kt:351,402,430,453,512,579,614,649,671,694` 覆盖类型与效果、旧偏好、限色、过期预览、AI 替换与迟到响应、相机方向及文字参数。AI 成功路径用本地回环，界面另测非法地址和连接失败。分享只到系统选择器。未测真机、外部服务或实物打印。
- 覆盖安装输出 `Success`。版本码 5，证书与 v1.3.0 相同。旧项目 50×50、2500 粒，已拼 841 粒，重开后均保留。旧精细还原显示为照片写实和更精细。见 `app/build.gradle.kts:13–16`、`ui/editor/AppViewModel.kt:1068–1104`。
