# 应用开发与验收

依据：[现代实用化重构与实时性能优化计划](UPGRADE_PLAN.md)、[实现差距分析与追踪](gap-analysis.md)、产品设计、界面规范、数据模型、空间服务和架构文档。界面采用 Material 3。

## 工作范围

1. 领域与持久化：地图实体、Room 数据库、仓储、软删除、物品事件、一步随手记录事务、地图版本迁移、MapCodec v2 压缩校验、实景缩略图存储、本地 JSON 备份与自动续接。
2. 应用结构：六层分包（`ui`、`domain`、`data`、`spatial`、`vision`、`feature`）、用例、ViewModel、页面导航、权限与生命周期。
3. 界面：消费级“零门槛一步记录”与“Find My 式精密寻物”体验（实景缩略图对照、方向指引、靠近触觉反馈、一键“已找到”）、直达物品搜索与“已取出”筛选、房间空间管理与性能/省电切换，全面清除实验口吻与内部技术细节暴露。
4. 空间与视觉：ARCore Session 60fps 预览（GL 线程行跳步降采样、10Hz 深度节流与 EMA 平滑、30Hz 投影与 5Hz HUD 更新）、帧质量门控（`FrameQualityAnalyzer`）、自适应后端回退与 LUT 预处理（`LightGlueEngine`）、时间预算级联召回与在线增量补图（`Localizer`）、连续一致离群自愈融合与自适应视觉刷新（`AbsolutePoseService`）。
5. 验证：领域/空间/视觉 JVM 单元测试、Room 与界面设备测试、实际模型和几何测试、构建与 lint、真机截图及生命周期检查。

## 验收记录

- **2026-12-09（架构与功能缺口修复）**：
  - 完成 `docs/gap-analysis.md` 所列 21 项缺口的代码开发，建立 `com.arfind.lab.ui` 分包与只读实验地图适配器，补齐 AR 地点投影叠加、方向箭头、底部导航栏上方最小收纳态 BottomSheet、扫描保存闭环、Cloud Anchor、时间对齐与 SE(3) 多源融合、物品管理/事件历史、推理后端切换与全页面离线/权限状态。
  - 修复 `androidTest` 编译引用并新增 `CatalogDatabaseTest` 与 `VisionMathTest`。
  - 本地 OpenJDK 17 + JUnit 4 执行 `DomainTest`、`SpatialServiceTest`、`VisionMathTest` 共 15 项单元测试全部通过（`OK (15 tests)`）。

- **2026-12-09（现代实用化重构与实时性能优化）**：
  - 制订 `docs/UPGRADE_PLAN.md`，按视觉管线、空间调度、存储备份、消费级 UI 四个阶段完成分模块重构并逐模块本地提交。
  - **视觉与实时性能**：新增 `FrameQualityAnalyzer`（亚毫秒暗光/过曝/模糊预过滤）；重构 `LightGlueEngine`（`Backend.AUTO` 自动回退链、`BYTE_TO_FLOAT` 与坐标 LUT 预处理、性能/均衡/省电档位）；重构 `Localizer`（750ms/350ms 时间预算级联、强先验剪枝、256 项有界 LRU 缓存、位移/转角关键帧多样性与后台在线补图）。
  - **空间采集与融合**：重构 `FrameCapture`（移除 GL 线程逐像素循环与全尺寸 OpenCV `Mat` 缩放，改为行跳步批量降采样并支持按需 JPEG 实景缩略图）；重构 `ArSessionController`（10Hz `hitTest` + EMA 深度平滑、30Hz 叠加层、5Hz 去重 HUD、扫描/重定位/稳态自适应调度）；重构 `AbsolutePoseService`（连续一致离群自愈重锚定、按位移/转角/时间触发自适应刷新与 `SignalLevel` 抽象）。
  - **存储与开箱即用**：升级 `MapCodec` 至 v2（16-bit 描述子量化 + Deflate 快速压缩 + CRC32 校验，向下兼容 v1）；新增 `ThumbnailStore`、`CatalogBackup`（本地 JSON 备份与恢复）与 `AppPreferences`（自动恢复上次房间与性能档位）；在 `CatalogUseCases` 中新增 `quickCapture` 原子一步记录与 `importBackup`。
  - **现代消费级交互**：全面清除界面中所有内部实现与实验口吻（无 `ARCore`、`Cloud Anchor`、`.onnx`、后端名、帧数/点数/RMS 等暴露）；重构 AR 页、清单页与我的页，支持一步记录（常用收纳预设 + 自动实景缩略图）、精密寻物（实景缩略图对照 + 距离方位 + 靠近触觉反馈 + 一键“已找到”）、直达物品搜索（一键“AR 找它”）与“已取出”筛选。
  - **本地验证**：OpenJDK 17 + JUnit 4 编译并执行 `DomainTest`、`SpatialServiceTest`、`VisionMathTest` 共 **25 项 JVM 单元测试全部通过**（`OK (25 tests)`）；UI 字符串静态扫描确认零内部术语泄露。
  - **待 Android SDK 与真机验证**：在安装 Android SDK 36 的 Windows 环境执行 `.\gradlew.bat testDebugUnitTest assembleDebug lintDebug`、`connectedDebugAndroidTest` 以及真机 60fps 预览、实景缩略图、一步记录与寻物流程实测。
