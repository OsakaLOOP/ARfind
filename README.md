# ARfind

面向家庭室内长期记录、查找和维护收纳地点与物品的 Android 应用。应用以“零门槛一步记录 + 实景对照 + AR 精密寻物”为核心，提供开箱即用的物品查找、房间空间记忆、离线自动续接与本地备份能力；历史空间定位实验保存在归档目录。

## 核心设计文档

- [现代实用化重构与实时性能优化计划](docs/UPGRADE_PLAN.md)：问题诊断、现代空间产品范式（一步随手记录、精密寻物、渐进式空间记忆）及分模块重构方案。
- [产品设计](docs/product-design.md)：首版产品目标与交互主流程。
- [应用架构](docs/architecture.md)：六层分包与模块边界。
- [数据模型](docs/data-model.md)：地点、物品和空间地图实体。
- [空间服务](docs/spatial-services.md)：绝对位姿服务接口与多源融合规范。
- [界面规范](docs/ui-spec.md)：页面布局、收纳态抽屉与状态设计。
- [应用开发与验收](docs/implementation.md)：阶段性重构与测试验收记录。
- [实现差距与追踪](docs/gap-analysis.md)：代码与设计文档逐层核对缺口及修复验收状态。

## 归档与技术资料

- [方案与可行性](archive/experiments/docs/design.md)：坐标系、建图与召回算法、覆盖要求、对比方法。
- [构建与依赖](archive/experiments/docs/build.md)：下载清单、环境准备、API Key、安装与签名。
- [实验操作与数据](archive/experiments/docs/experiment.md)：操作流程、输出字段、结果解释。
- [验证记录](archive/experiments/docs/validation.md)：自动验证、编译结果和真机待测项目。
- [来源索引](sources.md)：官方接口、模型来源及其相关子文档。
- [项目记忆](memory.md)：代码入口与工程约定。
- [实验归档](archive/experiments/README.md)：实验源码、协议、脚本和验证材料。
- [优化方案](archive/experiments/docs/optimization-plan.md)：召回管线、建图复算、推理后端与实时绝对定位的实施顺序。
- [加速优化交接记录](archive/experiments/docs/acceleration-handoff.md)：算子路由证据、固定形状 FP32 导出与真机待测项目。
- [ARCore 实测调查](archive/experiments/docs/arcore-investigation-20260913.md)：异常轮次、图像证据、比较基准与锚点修复。

## 开发环境

JDK 17、Gradle 8.13、Android SDK 36、Build Tools 36.0.0。Windows PowerShell 7，UTF-8。

```powershell
pwsh -File scripts/prepare.ps1
.\gradlew.bat testDebugUnitTest assembleDebug lintDebug
```

下载文件放入 `.downloads`；准备脚本检查本地压缩包，安装至 `.tooling`，并将模型复制到 APK 资源目录。依赖版本固定在 `app/build.gradle`。
