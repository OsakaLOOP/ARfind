# ARfind 实现差距分析与追踪文档

本文档基于仓库设计文档（`docs/product-design.md`、`docs/architecture.md`、`docs/data-model.md`、`docs/spatial-services.md`、`docs/ui-spec.md`、`docs/implementation.md`、`archive/experiments/README.md`），对仓库初始实现进行逐层核对，记录不一致、未达到与未完成的缺口，并追踪修复与验证结果。

状态说明：`[待开发]` / `[进行中]` / `[已完成]` / `[已完成·待真机验证]`

---

## 一、应用架构层（`docs/architecture.md`）

| 编号 | 缺口描述 | 文档依据 | 修复落点与验证结果 | 严重度 | 状态 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| GAP-ARCH-01 | 缺失 `ui` 分层包，界面与业务/空间控制全部耦合在 `MainActivity.java`（1142 行） | `docs/architecture.md`、`docs/implementation.md` | 新建 `com.arfind.lab.ui` 分包（`UiKit`、`CatalogDialogs`、`ListPageView`、`ArOverlayView`、`ArPageView`、`MinePageView`）；`MainActivity` 收缩为导航、权限、网络与生命周期壳层 | 高 | `[已完成]` |
| GAP-ARCH-02 | 归档实验只读地图适配器未落地 | `docs/architecture.md`、`archive/experiments/README.md` | 新增 `data/ExperimentMapAdapter.java` 并注入 `AppGraph`，支持只读扫描与导入历史实验 `.bin` 地图且不修改原文件；在“我的 -> 地图管理”接入导入入口 | 中 | `[已完成·待真机验证]` |
| GAP-ARCH-03 | 仓储接口分裂，缺少 `CatalogRepository` 内存实现 | `docs/architecture.md` | 在 `domain/InMemoryRepositories.java` 补充支持事务回滚的 `Catalog` 实现，供纯 JVM 单元测试使用 | 中 | `[已完成]` |

---

## 二、数据模型与持久化层（`docs/data-model.md`）

| 编号 | 缺口描述 | 文档依据 | 修复落点与验证结果 | 严重度 | 状态 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| GAP-DATA-01 | 编辑地点/物品时丢失封面与图片 URI | `docs/data-model.md` | `CatalogUseCases` 新增保留原封面/图片的重载，`AppViewModel.editLocation()` 与 `updateItem()` 改为保留原媒体 URI；已由 `DomainTest.editLocationAndItemPreserveMediaUris` 验证 | 中 | `[已完成]` |
| GAP-DATA-02 | 地点恢复未校验当前地图版本 | `docs/data-model.md` | `CatalogUseCases.restore()` 校验对应 `SpatialMap` 是否存在且版本一致，一致时恢复为 `LOCATED`，否则进入 `NEEDS_RELOCALIZATION`；已由 `DomainTest` 双用例验证 | 低 | `[已完成]` |
| GAP-DATA-03 | `MapCodec` 最大帧数上限（40）与 `VisualCoordinator` 采集上限（80）冲突 | `docs/implementation.md` | `MapCodec.MAX_KEYFRAMES = 80` 与 `VisualCoordinator` 统一；已由 `VisionMathTest.mapCodecSupportsUpTo80KeyframesRoundTrip`（65 帧往返）及超限拒绝测试验证 | 高 | `[已完成]` |
| GAP-DATA-04 | 物品编辑、移动、删除及 `ItemEvent` 历史未接入 UI | `docs/data-model.md`、`docs/product-design.md` | `CatalogDialogs.showLocationDetails()` 补齐物品取用/归还、编辑、移动至其他地点、删除操作及 `ItemEvent` 变动历史展示 | 高 | `[已完成·待真机验证]` |
| GAP-DATA-05 | 扫描建图不支持自定义名称或递增版本重扫已有地图 | `docs/data-model.md` | `VisualCoordinator.begin(existingOrNull, mapName)` 支持新建命名与重扫已有地图递增 `coordinateVersion`，保存时自动触发旧地点迁入 `NEEDS_RELOCALIZATION` | 中 | `[已完成·待真机验证]` |

---

## 三、空间服务与视觉管线（`docs/spatial-services.md`）

| 编号 | 缺口描述 | 文档依据 | 修复落点与验证结果 | 严重度 | 状态 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| GAP-SPATIAL-01 | `AbsolutePoseService.submitAbsoluteObservation()` 时间对齐缺陷 | `docs/spatial-services.md`、`docs/implementation.md` | 新增 `Transform.interpolate()`（平移线性 + 四元数 SLERP）与 `AbsolutePoseService.worldPoseAt()` 时间窗插值/最近邻匹配，杜绝未命中时静默回退单位矩阵；已由 `SpatialServiceTest.timeAlignedObservationInterpolatesWorldPose` 验证 | 高 | `[已完成]` |
| GAP-SPATIAL-02 | 多源位姿融合、真实新息门控与视觉定位先验未闭环 | `docs/spatial-services.md` | `AbsolutePoseService` 接入马氏新息计算、离群拒绝与 `SE3Fusion` 切空间信息融合，`at()` 支持快照插值；`VisualCoordinator.submit()` 传入 `poses.latest()` 先验给 `Localizer.locate()`；已由 `SpatialServiceTest` 验证 | 高 | `[已完成]` |
| GAP-SPATIAL-03 | 视觉扫描建图闭环断裂（无 Anchor 采集、无完成保存入口） | `docs/implementation.md` | `ArSessionController` 在 GL 线程安全采集/释放关键帧 `Anchor`；`ArPageView` 新增扫描控制条（实时帧数/点数 + 完成保存/取消）；`MainActivity.finishMapScan()` 闭环调用 `visual.finish()` 并写入 Room | 高 | `[已完成·待真机验证]` |
| GAP-SPATIAL-04 | Cloud Anchor 托管与解析未实现 | `docs/spatial-services.md`、`docs/implementation.md` | `ArSessionController` 按 `BuildConfig.CLOUD_CONFIGURED` 启用 `CloudAnchorMode.ENABLED`，实现 `hostCloudAnchor()` 与 `resolveCloudAnchor()` 并以 `AbsolutePoseService.CLOUD` 提交观测；未配置 Key 或离线时清晰提示降级 | 高 | `[已完成·待真机验证]` |
| GAP-SPATIAL-05 | `Transform.project()` 未做光学坐标系翻转（OpenGL -Z 前向 Bug） | `docs/implementation.md` | 修复 `Transform.project()` 使用 `opticalFlip().times(mapFromCamera.inverse())`，新增 `projectToScreen()` 与 `cameraBearingRadians()`；已由 `SpatialServiceTest.transformProjectRespectsArCoreForwardNegativeZ` 验证 | 高 | `[已完成]` |

---

## 四、界面规范与产品功能（`docs/ui-spec.md`、`docs/product-design.md`）

| 编号 | 缺口描述 | 文档依据 | 修复落点与验证结果 | 严重度 | 状态 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| GAP-UI-01 | AR 页面缺失“底部导航栏上方具有最小收纳状态的 BottomSheet” | `docs/product-design.md`、`docs/ui-spec.md`、`docs/implementation.md` | `ArPageView` 采用 `CoordinatorLayout` + `BottomSheetBehavior`（`STATE_COLLAPSED` 最小收纳态展示准心上下文与快捷操作，`STATE_EXPANDED` 展示地点质量/来源/物品列表与快捷定位列表） | 高 | `[已完成·待真机验证]` |
| GAP-UI-02 | AR 页面缺失 3D 地点投影叠加、实时导航箭头，且准心创建未保存坐标 | `docs/product-design.md`、`docs/ui-spec.md` | 新增 `ArOverlayView` 实时投影已定位地点标记、检测准心命中并绘制屏内靶标环与屏外边缘旋转方向箭头；修复 `createOrRelocateAtCrosshair()` 接受 `TRACKING`/`LOCALIZED` 状态并基于准心深度调用 `model.locate()` | 高 | `[已完成·待真机验证]` |
| GAP-UI-03 | 列表页搜索框每次输入销毁重建导致失焦，摘要统计包含已归档地点 | `docs/ui-spec.md` | `ListPageView` 固定搜索框与筛选头部，仅刷新下方内容区；摘要统计排除 `ARCHIVED` 地点并增设“已定位”计数 | 高 | `[已完成·待真机验证]` |
| GAP-UI-04 | “我的”页推理后端不可切换、地图切换未联动视觉定位器 | `docs/ui-spec.md`、`docs/product-design.md` | `MinePageView` 推理后端支持单选切换并持久化至 `SharedPreferences`；切换活动地图同步调用 `visual.select(map)` | 高 | `[已完成·待真机验证]` |
| GAP-UI-05 | 全页面离线状态与 AR 权限引导状态覆盖不全 | `docs/ui-spec.md` | `MainActivity` 接入 `ConnectivityManager` 监听网络状态，在列表/AR/我的三页展示离线提示；`ArPageView` 新增无相机权限引导面板并在 `onRequestPermissionsResult` 授权后自动恢复 AR | 中 | `[已完成·待真机验证]` |
| GAP-UI-06 | 底部导航栏选中态与程序化切页不同步 | `docs/ui-spec.md` | `MainActivity.navigateToTab()` 统一通过 `BottomNavigationView.setSelectedItemId()` 同步底部导航高亮 | 低 | `[已完成·待真机验证]` |

---

## 五、测试与验证（`docs/implementation.md`）

| 编号 | 缺口描述 | 文档依据 | 修复落点与验证结果 | 严重度 | 状态 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| GAP-TEST-01 | `androidTest` 编译损坏（引用已归档包）且缺失 Room 测试 | `docs/implementation.md` | 修复 `DeviceSmokeTest` 与 `InferenceDiagnosticTest` 适配现行包路径并移除已归档引用；新增 `CatalogDatabaseTest` 覆盖 Room 持久化、软删除与地图版本迁移 | 高 | `[已完成·待真机验证]` |
| GAP-TEST-02 | JVM 单元测试覆盖率极低 | `docs/implementation.md`、`docs/architecture.md` | 扩展 `DomainTest`、`SpatialServiceTest` 并新增 `VisionMathTest`，共 15 项纯 JVM 测试在本地 JDK 17 + JUnit 4 全部通过（`OK (15 tests)`） | 高 | `[已完成]` |

---

## 本地验证摘要（2026-12-09）

- **JVM 单元测试**：通过 `javac` (OpenJDK 17) + `JUnit 4.13.2` 编译并执行 `DomainTest`、`SpatialServiceTest`、`VisionMathTest`，15 项用例全部通过（耗时 0.069s）。
- **静态一致性检查**：全仓 44 个 Java 源码文件通过语法平衡、包路径一致性与归档包边界检查（零引用已归档 `com.arfind.lab.core` / `com.arfind.lab.io`）。
- **待 Windows/Android SDK 环境与真机验证项**：`.\gradlew.bat testDebugUnitTest assembleDebug lintDebug` 全量构建、Room/设备冒烟测试（`connectedDebugAndroidTest`）、ARCore 相机与 BottomSheet 真机交互及截图验收。
