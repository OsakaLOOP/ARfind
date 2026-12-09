# 项目记忆

- 仓库从空目录建立，应用包名为 `com.arfind.lab`，Android 16 / API 36。
- `docs/experiment.md` 是现行协议入口：每次点击采集一帧，比较同一地图此前最后成功轮次；schema_version=2。
- 本机系统变量 `ANDROID_HOME` 指向失效的 `D:\Android`；项目 SDK 位于 `.tooling/android-sdk`。
- `app/src/main/assets/models` 存放实际 ONNX 模型，模型原始文件由 `.downloads` 准备，Git 忽略二进制权重。
- 所有实验输出采用米、弧度内部计算；UI 显示厘米、度。位姿记作 `T_A_B`，矩阵列优先。
- 独立参考位置由用户在应用外对照；应用记录位姿、质量和时间，不输入参考位置参与解算。
- 用户实际下载目录为 `.download`；准备脚本同时识别 `.download` 与 `.downloads`。
- 项目内 ADB 入口为 `.tooling/android-sdk/platform-tools/adb.exe`，系统 PATH 中没有 adb。`scripts/sync-adb-experiments.ps1` 同步实验快照，`scripts/audit-arcore.py` 分析位姿与双视图几何。
- 模型导出入口为 `scripts/export_static_fp32.py`：把 `.download` 中的原始动态 ONNX 改写为固定形状 FP32 资产（提取器输入 640×480、关键点上限 512），写出 `app/src/main/assets/models/manifest.json` 与 `artifacts/model-export-report.json`，中间文件在 `.tooling/model-export`，两者都不进 Git。
- `scripts/verify-models.py` 复核导出资产的输入输出签名、同图匹配与平移匹配，报告写入 `artifacts/model-verification.json`。改写前的资产备份在 `.tmp-diagnostic/assets-original`，其中包含已停用的离线 FP16 模型。
- ARCore 同一 Session 的世界坐标可能逐帧更新。周期内对比读取前次成功相机锚点在当前帧的位姿，原始世界位姿差作为诊断数据保留。调查见 `docs/arcore-investigation-20260913.md`。
- 实验源码、测试、文档、脚本和快照材料已归档至 `archive/experiments/`；新应用领域入口为 `app/src/main/java/com/arfind/lab/domain`，空间服务入口为 `app/src/main/java/com/arfind/lab/spatial/AbsolutePoseService.java`。
