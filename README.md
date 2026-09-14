# ARfind

面向 Galaxy S25 Edge / Android 16 的跨会话空间定位实验应用。应用提供实时相机画面、持续建图、单按钮多轮实验、会话重启、相邻轮次位姿比较、Cloud Anchors 对比和实验数据导出。

## 实验定义

建图覆盖预计到达的位置。每次点击立即采集一帧，在持久地图中匹配定位；实际计算耗时和实验间隔独立记录。每次成功结果与此前最后一次成功结果比较，失败或取消不会更新基准。5 cm 为外部实验验证目标。现行协议见 docs/experiment.md。

## 文档入口

- [方案与可行性](docs/design.md)：坐标系、建图与召回算法、覆盖要求、对比方法。
- [构建与依赖](docs/build.md)：下载清单、环境准备、API Key、安装与签名。
- [实验操作与数据](docs/experiment.md)：操作流程、输出字段、结果解释。
- [验证记录](docs/validation.md)：自动验证、编译结果和真机待测项目。
- [来源索引](sources.md)：官方接口、模型来源及其相关子文档。
- [项目记忆](memory.md)：代码入口与工程约定。
- [优化方案](docs/optimization-plan.md)：召回管线、建图复算、推理后端与实时绝对定位的实施顺序。
- [加速优化交接记录](docs/acceleration-handoff.md)：算子路由证据、固定形状 FP32 导出与真机待测项目。
- [ARCore 实测调查](docs/arcore-investigation-20260913.md)：异常轮次、图像证据、比较基准与锚点修复。

## 开发环境

JDK 17、Gradle 8.13、Android SDK 36、Build Tools 36.0.0。Windows PowerShell 7，UTF-8。

```powershell
pwsh -File scripts/prepare.ps1
.\gradlew.bat testDebugUnitTest assembleDebug lintDebug
```

下载文件放入 `.downloads`；准备脚本检查本地压缩包，安装至 `.tooling`，并将模型复制到 APK 资源目录。依赖版本固定在 `app/build.gradle`。
