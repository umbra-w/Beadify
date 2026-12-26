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
