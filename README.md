# Beadify - 智能拼豆图纸生成器 (Android)

原生 Android 拼豆与像素艺术设计工坊，基于 Kotlin + Jetpack Compose 构建。

[English](./README_EN.md) · [简体中文](./README.md) · [测试规范文档](./docs/TEST_SPECIFICATION.md) · [全量测试报告](./docs/TEST_REPORT.md) · [算法基准评测](./docs/benchmarks/ALGORITHM_BENCHMARK_REPORT.md)

## 快速开始

- 从 [GitHub Releases](https://github.com/umbra-w/Beadify/releases/latest) 下载安装包，或用 JDK 17 和 Android SDK 35 在仓库根目录构建。
- 导入图片后[选图片类型和制作效果](docs/screenshots/settings-v1.4.png)。点预览图看散豆和异色相邻数量，再决定用哪一档。
- [查看 v1.4 测试记录和样图数据](docs/development-plan.md)。

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

## 核心功能

### 图像转拼豆与像素化引擎
- **卡通插画**保留轮廓和色块，适合线稿、表情包。**照片写实**保留明暗过渡，适合人像、宠物和风景。
- 两类都可选**更好拼、均衡、更精细**。更好拼会减少近色散豆，更精细支持调节抖动强度，可能增加散豆。
- **像素画**可检测规则网格并建议格宽，单独记住限色，跳过抖动、相似色合并和清理。
- 高级设置按类型和效果提供轮廓保护、清理、近色合并、色板和库存选项。见 [SettingsScreen.kt:149–367](app/src/main/java/com/perlerbeads/generator/ui/settings/SettingsScreen.kt#L149)。
- **智能裁剪与比例预设**：支持自由裁剪，内置 1:1（正方形）、1:2（垂直长方）、2:1（水平长方）预设比例，支持缩放时锁定比例，方便匹配常用底板规格（如 28×28 标板）；

### 文字拼豆工作台
- **文本排版与字号高度**：支持输入中英文文本与数字符号，可自由选择 24 行、32 行、50 行、72 行等网格字号高度；
- **内置开源像素字体**：内置 3 款遵循 SIL OFL 1.1 开源协议的经典像素字体，并支持系统默认字体：
  - **方舟像素 12px**（Ark Pixel，TakWolf）：经典中文复古点阵风格；
  - **缝合像素 12px**（Fusion Pixel，TakWolf）：全 CJK 字库覆盖的像素字体；
  - **Press Start 2P**（Google Fonts）：8px 街机风英文字体；
- **多样化色彩模式**：
  - **单色模式**：快速生成纯色文本图纸；
  - **渐变模式**：支持选取起始色与结束色，在 Oklab 空间进行平滑线性插值，并自动对齐物理色板最近邻色号；
  - **彩虹模式**：沿字符列向自动循环色相环分布；
- **文字特效图层**：
  - **文字描边**：采用 8 邻域形态学膨胀算法提取外边框，支持自选描边色号；
  - **文字投影**：独立坐标层平移，自动排除文字重叠区域，支持自选阴影色号；
  - 合成图层优先级：文字笔画 > 描边 > 投影 > 背景；
- **背景选项**：支持背景填白或纯文字透明底自由切换。

### 画布手工精修与分板施工
- **画板编辑工具箱**：
  - 手绘画笔涂色、橡皮擦除；
  - 孤立飞点一键清理；
  - 画布视口缩放、双指平移与一键复位居中；
- **分板施工模式（Board Work）**：
  - 支持 28×28（标准大板）与 16×16（迷你板）规格自由切换；
  - 十字网格十字标尺定位，清晰标注当前子板行号与列号；
  - 逐格打勾施工标记，防止实体拼装插豆串行；
- **工程存档管理**：支持图纸工程多档本地保存、列表缩略图展示、恢复编辑与删除。

### 品牌色板与个人豆仓管理
- 支持 MARD、Artkal S/C/A、Perler 和 Hama 六套色板。见 [Model.kt:28–33](app/src/main/java/com/perlerbeads/generator/model/Model.kt#L28)。
- **个人库存豆仓**：支持标记自备颜色，用量统计表红色高亮标记缺货品种，画布缺色标红警示。

### 1:1 毫米级物理尺寸与全格式导出
- **高清矢量 PDF 打印**：
  - 采用 300 DPI 矢量级绘图输出，色号与格线放大不失真；
  - 精确支持 **2.6mm（迷你豆）** 与 **5.0mm（标准豆）** 真实物理孔距 1:1 打印，打印后可直接将透明插豆板覆盖在图纸上方施工；
- **网格辅助线定制**：支持设置每 5 格或每 10 格加粗参考线，并可自定义参考线颜色；
- **多格式文件导出**：
  - 高清图纸 PNG（带坐标系、分界线与色号标记）；
  - 自适应多列颜色用量统计表 PNG（动态根据图纸宽高分列排版，告别单列无限纵向拉长）；
  - 采购清单 CSV（包含品牌色号、HEX 代码与用量统计）；
  - 网格图纸 CSV（用于电脑与网页工具互通）。

---

## 架构与技术栈

项目采用 Clean Architecture 分层架构与 MVI/MVVM 状态流：

```text
Beadify/
├── app/
├── docs/                      # 测试规范、测试报告与基准评测报告
├── release/                   # 发布说明与发行 APK 产物
└── scripts/                   # 基于 android-testing-skills 的真机 ADB 自动化端到端测试套件
```

- **语言与框架**：Kotlin 2.0+、Jetpack Compose、Material Design 3
- **异步与响应式**：Kotlin Coroutines、StateFlow
- **系统适配**：Edge-to-Edge 全屏显示适配、AndroidX Photo Picker

---

## 质量保证与测试体系

v1.4.0 通过了 195 项 JVM 测试和 42 项 Android 35 模拟器测试。发布包流程与覆盖升级见[测试记录](docs/development-plan.md)。

### 历史真机测试
基于 `android-testing-skills` 规范编写，在物理真机（Xiaomi Redmi 13C，Android 14）上自动化执行：
- **Suite 1**：主链路全流程（选图 $\rightarrow$ 自由/1:1/1:2/2:1 比例预设切换 $\rightarrow$ 参数配置 $\rightarrow$ 50×50 生成）
- **Suite 2**：编辑器画布工具（画笔手绘、橡皮擦除、飞点清理、视口重置）
- **Suite 3**：分板施工模式（16×16 / 28×28 规格切换、打勾施工标记）
- **Suite 4**：项目存档与恢复（本地工程保存、列表读取、恢复编辑、删除工程）
- **Suite 5**：文字拼豆（自定义输入、像素字体切换、渐变色彩、描边开启、生成切入）
- **Suite 6**：色板与豆仓管理（品牌切换、库存管理、原子化保存）
- **Suite 7**：多格式导出（300 DPI PDF、图纸与采购清单 CSV、带 Key PNG）
- **Phase 8**：稳定性与能耗审计（Logcat 0 Crash、0 ANR、内存占用正常）

---

## 常用命令

```bash
# 克隆仓库
git clone https://github.com/umbra-w/Beadify.git
cd Beadify

# 运行单元测试
./gradlew testDebugUnitTest

# 编译 Release APK
./gradlew assembleRelease

# 运行真机端到端自动化测试（需连接已开启 USB 调试的 Android 设备）
python scripts/run_full_feature_e2e.py
```

---

## 项目参考与致谢

Beadify 在设计与演进过程中，充分汲取了拼豆与像素艺术开源社区的优秀成果，特此向以下项目与开发者致以诚挚感谢：

### 拼豆开源生态
- **[perler-beads](https://github.com/zippland/perler-beads)**（zippland）与 **[PindouAI / perler-beads-ai](https://github.com/xuange6610/PindouAI)**（xuange6610）：优秀的网页端拼豆生成器原型与探索项目，启发了初始双模式色彩量化思路与业务流程设计。
- **[QiaoGrid 巧格](https://github.com/xiaoxuesheng123467/QiaoGrid)**（xiaoxuesheng123467）：优秀的移动端开源拼豆工具，为色板呈现、聚光灯施工辅助与边缘去背景提供了设计灵感与宝贵经验。
- **[BeadPalette](https://github.com/liberatrrot/BeadPalette)**（liberatrrot）：拼豆色卡调色板工具，为多品牌色号对照及个人豆仓管理提供了参考。
- **[beadcolors](https://github.com/maxcleme/beadcolors)**（maxcleme）：国际主流拼豆品牌色号、名称与标准 HEX 基准数据集。
- **[pindou-format-tool](https://github.com/GarrusHuang/pindou-format-tool)**（GarrusHuang）：国内拼豆色板与图纸格式互通工具。

### 开源字体
- **[方舟像素字体 (Ark Pixel Font)](https://github.com/TakWolf/ark-pixel-font)**：由 TakWolf 创作，基于 SIL Open Font License 1.1 协议开源。
- **[缝合像素字体 (Fusion Pixel Font)](https://github.com/TakWolf/fusion-pixel-font)**：由 TakWolf 创作，全 CJK 字符覆盖，基于 SIL Open Font License 1.1 协议开源。
- **[Press Start 2P](https://fonts.google.com/specimen/Press+Start+2P)**：由 CodeMan38 创作，托管于 Google Fonts，基于 SIL Open Font License 1.1 协议开源。

### 算法与标准
- **[Oklab](https://bottosson.github.io/posts/oklab/)**：Björn Ottosson 的感知均匀色彩空间模型与颜色差异算法，用于色彩感知插值与色板最近邻匹配。

---

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。