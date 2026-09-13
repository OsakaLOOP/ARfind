# ARfind

面向 Galaxy S25 Edge / Android 16 的跨会话空间定位实验应用。应用提供实时相机画面、持续建图、单按钮多轮实验、会话重启、相邻轮次位姿比较、Cloud Anchors 对比和实验数据导出。

## 实验定义

建图时间与测量窗口分别控制。建图可以覆盖多个预计到达的位置；参考与召回各采集 3 秒，参考结束到召回开始须超过 60 秒。端侧推理时间单独记录，3 秒指图像观测窗口。应用记录相对于地图原点及参考相机的六自由度位姿，实际误差由用户结合实验操作评估。5 cm 为实验目标。

## 文档入口

- [方案与可行性](docs/design.md)：坐标系、建图与召回算法、覆盖要求、对比方法。
- [构建与依赖](docs/build.md)：下载清单、环境准备、API Key、安装与签名。
- [实验操作与数据](docs/experiment.md)：操作流程、输出字段、结果解释。
- [验证记录](docs/validation.md)：自动验证、编译结果和真机待测项目。
- [来源索引](sources.md)：官方接口、模型来源及其相关子文档。
- [项目记忆](memory.md)：代码入口与工程约定。

## 开发环境

JDK 17、Gradle 8.13、Android SDK 36、Build Tools 36.0.0。Windows PowerShell 7，UTF-8。

```powershell
pwsh -File scripts/prepare.ps1
.\gradlew.bat testDebugUnitTest assembleDebug lintDebug
```

下载文件放入 `.downloads`；准备脚本检查本地压缩包，安装至 `.tooling`，并将模型复制到 APK 资源目录。依赖版本固定在 `app/build.gradle`。
