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
