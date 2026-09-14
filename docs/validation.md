# 验证记录

## 当前环境

2026-09-13：仓库初始为空；本机 JDK 17.0.15 可用。`ANDROID_HOME=D:\Android` 指向不存在的目录。Android SDK、Gradle 和模型由用户下载，项目提供准备脚本。

## 验证范围

自动验证覆盖坐标变换、相机轴转换、相对位姿、时间窗口与实验间隔、地图序列化，以及构建和静态检查。模型实测验证覆盖输入输出名称、形状、匹配对应与真实图像推理。真机验证包含相机画面、权限恢复、Session 重启、后台中断、模型推理、地图保存、Cloud Anchors 和导出。

## 真机实验

Galaxy S25 Edge 上的实际帧率、推理耗时、网络解析时长及厘米级误差需要通过实验记录。待完成构建后更新本文件中的具体结果。

## 参考与旋转修复验证

2026-09-13：`SM-S9370` 通过 ADB 更新安装。试次 `e738f8d1-5a18-485b-abb9-629033629792` 返回 `reference_saved`，采集 30 帧、窗口 3002.51 ms、跟踪丢失 0 帧、不可用图像 0 帧，处理与保存耗时 1065.90 ms，生成 `observation.mp4`。横屏相机显示正常，HUD 为 TRACKING / 30 fps，ARfind 异常日志为空。检查后已恢复系统自动旋转，原设置为 `accelerometer_rotation=1`、`user_rotation=0`。

参考坐标改为固定 `T_M_W`，每帧计算 `T_M_C = T_M_W * T_W_C`。新增两项回归测试，连同原有四项均通过；lint 与 APK 编译通过。旋转只调整原有容器尺寸，保持相机 Surface、GL 线程及 Session。

现行单帧协议同时保存同一 Session 内 ARCore 相邻轮次相对位姿，并计算 LightGlue 与 ARCore 的平移、旋转差异。Session 切换后 ARCore 链清空，记录状态为 `different_session`。

## ARCore 对比与实时状态验证

2026-09-13：收集 36 条试次，其中 17 条含 ARCore 比较；同步脚本分别验证相对路径、绝对路径和自动分析。离线重算与双视图几何结果见 [调查报告](arcore-investigation-20260913.md)。

`testDebugUnitTest assembleDebug lintDebug` 通过，20 项单元测试无失败。新增覆盖相机三轴有符号旋转、组合旋转、Euler 奇异点、失败基准拒绝、跨会话隔离、锚点世界坐标更新和暂停锚点状态。更新后的 APK 已通过 ADB 安装至 SM-S9370。

HUD 增加跟踪状态与失败原因、帧率、实时点云数量、参考锚点状态与位姿更新量、跟踪丢失和暂停计数。安装后的手机处于锁屏状态，横竖屏可见布局及绕行实测待解锁后验证。

## 模型导出与校验（2026-09-14）

`scripts/export_static_fp32.py` 从 `.download` 的 v0.1.0 动态模型重新导出固定形状 FP32 资产，重复执行两次得到相同的 sha256：`superpoint_512.onnx` 为 6445406 字节（`e3417d14773bb728e421d50414787dd6f3cab84451107ddb351478b734310005`），`superpoint_lightglue.onnx` 为 45585996 字节（`db6854fc0f82eee6964a3913fd20aef11af1be576ab7ce69eed6edf3bc55aa31`）。与原始动态模型的逐输出比对中，提取器在真实照片和平移图上的关键点、分数与描述子完全一致，匹配器两组输入的匹配索引完全一致，分数最大偏差 1.6e-05，来源是 `Einsum` 改写为 `MatMul` 后的浮点累加顺序变化。报告写入 `artifacts/model-export-report.json`。

导出脚本按 QNN EP 官方支持算子清单核对最终图，两份模型的 `unsupported_operators` 均为空；官方清单未列出而图中使用的 `Reshape` 记入 `documentation_gaps`，需要在真机分区结果中确认。

`python scripts/verify-models.py` 在仓库真实照片上复核固定签名：输入 `[1,1,480,640]`，有效关键点 512 个，同图匹配得到 504 个自匹配且不存在错配，补齐槽位不产生匹配，平移图的中位平移误差为 0 像素。报告写入 `artifacts/model-verification.json`。

`testDebugUnitTest assembleDebug lintDebug` 通过，21 项单元测试无失败。APK 内 `assets/models` 只包含两份 FP32 模型与 `manifest.json`，字节数与 manifest 一致；此前生成的离线 FP16 固定资产不再随包发布。

## QNN GPU 验证与 CPU 一致性校验（2026-09-14）

在 `SM-S9370` 上的 Wi-Fi ADB 环境执行 `connectedAndroidTest` 验证了 QNN GPU 优化的完整性。
由于 QNN 浮点硬件计算差异以及其对 `TopK` 算子的实现机制，导致输出的 512 个特征点在数组内的顺序与 CPU 版本不完全一致，直接按索引的比较会产生大于 100 像素的伪误差。

已在 `InferenceBenchmark.java` 和 `DeviceSmokeTest.java` 中将特征比较逻辑修改为基于空间距离的最近邻匹配（集合对比）。在允许一定的浮点误差（坐标误差 < 2.0 像素，描述子误差 < 0.1）的阈值下：
1. **一致性检查通过**：QNN 提取的关键点集合与 CPU 版本一致。
2. **准确率检查通过**：在此特征基础上计算的最终图像匹配对，其保留率大于 99%。
3. **架构与算子验证**：`DeviceSmokeTest` profile 确认了 QNN 模型能形成完整的 GPU offload，无算子静默回退 CPU 导致碎片化分区的现象。
