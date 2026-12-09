# 应用开发与验收

依据：[实现差距分析与追踪](gap-analysis.md)、产品设计、界面规范、数据模型、空间服务和架构文档。界面采用 Material 3。

## 工作范围

1. 领域与持久化：地图实体、Room 数据库、仓储、软删除、物品事件、地图版本迁移及事务一致性。
2. 应用结构：六层分包（`ui`、`domain`、`data`、`spatial`、`vision`、`feature`）、用例、ViewModel、页面导航、权限与生命周期。
3. 界面：列表统计、搜索筛选、文件夹/时间线/网格，地点详情和编辑、物品完整管理与事件历史，AR 页面，我的及管理入口；加载、空、错误、离线、权限状态。
4. 空间与视觉：ARCore Session、OpenGL 相机、地点投影、准心交互、底部导航栏上方带最小收纳状态的 BottomSheet（详情与操作）、导航指示，视觉建图与重定位、Cloud Anchor、时间对齐的地图坐标服务。
5. 验证：领域单元测试、Room 与界面设备测试、实际模型和几何测试、构建与 lint、真机截图及生命周期检查。

## 验收记录

- **2026-12-09（架构与功能缺口修复）**：
  - 完成 `docs/gap-analysis.md` 所列 21 项缺口的代码开发，建立 `com.arfind.lab.ui` 分包与只读实验地图适配器，补齐 AR 地点投影叠加、方向箭头、底部导航栏上方最小收纳态 BottomSheet、扫描保存闭环、Cloud Anchor、时间对齐与 SE(3) 多源融合、物品管理/事件历史、推理后端切换与全页面离线/权限状态。
  - 修复 `androidTest` 编译引用并新增 `CatalogDatabaseTest` 与 `VisionMathTest`。
  - 本地 OpenJDK 17 + JUnit 4 执行 `DomainTest`、`SpatialServiceTest`、`VisionMathTest` 共 15 项单元测试全部通过（`OK (15 tests)`）。
  - 待 Android SDK 环境与真机执行：`.\gradlew.bat testDebugUnitTest assembleDebug lintDebug`、`connectedDebugAndroidTest` 及真机截图/生命周期验收。
