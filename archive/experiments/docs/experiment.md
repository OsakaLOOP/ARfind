# 单帧定位实验

## 操作

1. 持续建图，移动手机覆盖预计实验区域，结束后等待地图复算及保存完成。
2. 相机稳定跟踪后点击“单次定位”。应用获取一个当前帧，以 SuperPoint、候选筛选、LightGlue 和 PnP 完成一次地图定位。
3. 改变手机位姿后再次点击。每次成功定位与同一地图此前最后一次成功定位比较；失败或取消保留记录，不更新基准。
4. 记录页直接展示每次编号、状态、比较基准、位移分量、旋转、几何质量和耗时。可按地图筛选、刷新列表、打开详细数据。

每次实验采集一张图像。实际计算耗时和实验间隔分别记录，连续实验无需等待固定间隔。已有地图可跨 Session 和进程加载。

## 记录协议

试次采用 schema_version=2，round_index 按地图独立递增。previous_trial_id 指向此前最后一次成功定位，baseline_round_index 为其编号，comparison_policy=last_successful。首次成功没有位移比较。重启时从试次文件恢复编号和最后成功结果。

map_from_camera 为地图中的相机位姿，previous_from_current 为基准到当前的相对变换。平移分量使用基准相机坐标轴，内部单位米，界面显示厘米。四元数顺序为 x,y,z,w，矩阵列优先。总旋转角采用最小夹角，rotation_euler_xyz_deg 分别记录相机三轴角度：X 向图像右方、Y 向图像上方、Z 向相机后方。采用相对基准相机固定轴的外禀 XYZ Euler 分解，R = Rz(z) Ry(y) Rx(x)，正方向遵循右手规则。Y 范围为 [-90°,90°]；Y=±90° 时固定 Z=0，X 表示组合旋转。该定义使用物理相机图像轴，屏幕横竖旋转不改变轴定义。

几何内点率为通过检查的内点数除以三维到二维对应数。重投影误差单位像素，覆盖率为内点包围矩形占图像面积的比例。单帧定位通过 PnP 几何质量检查，不要求重复采集六帧。

性能记录包括阶段耗时、进程 CPU 时间、单核 100% 口径的占用、PSS、Java/native heap、电池温度及系统温控状态。图像保存为 observation.jpg，记录对应内参与时间戳。

## ARCore 周期内对比

ARCore 与 LightGlue 统一比较此前最后一次成功定位，失败、取消和保存失败均保留原基准。每次采集时创建参考锚点，成功保存后将其作为下一轮基准。下一轮在当前帧读取该锚点的更新位姿，以 inverse(T_Wt_R) * T_Wt_C 计算相对运动。每轮最多保留成功基准和待确认两个锚点。

arcore_comparison_method=updated_baseline_anchor 表示使用当前帧锚点；arcore_raw_relative 同时保留历史世界位姿直接相减的诊断结果。arcore_anchor_update_m、arcore_anchor_update_deg 记录参考更新量，arcore_tracking_diagnostics 记录跟踪丢失、相机暂停与最大帧间隔。原始世界位姿比较标记为 world_frame_unverified；Session 不同则标记 different_session。

相机 HUD 每 200 ms 刷新 ARCore 跟踪状态、失败原因、帧率、点云数量、参考轮次与锚点状态、参考位姿更新量，以及从基准采集时刻开始的跟踪丢失帧数和暂停次数。相机暂停时显示暂停状态和缺失值。诊断中的最大帧间隔与失败原因集合覆盖本次建图或 Session，计数同时保存累计值，便于本地核对。

ARCore 世界坐标可以逐帧调整，同一 Session ID 本身不足以证明数值坐标连续。两种方法的差异属于一致性指标，绝对误差由外部参考测量。历史记录中基准编号不同的差异在界面显示为无效；本地审计可按成功基准重新计算。

## ADB 同步与本地研究

在项目根目录使用 PowerShell 7.4 或以上版本，USB 调试设备处于已授权状态：

```powershell
pwsh -File scripts/sync-adb-experiments.ps1
pwsh -File scripts/sync-adb-experiments.ps1 -Analyze
pwsh -File scripts/sync-adb-experiments.ps1 -Serial R5CY54HY64K -Output artifacts/my-experiment
```

每次同步创建独立目录，包含 experiments.tar、完整地图与试次、logcat.txt、manifest.json。清单记录设备、时间、SHA256、全部试次数与 ARCore 试次数。应用须为支持 run-as 的调试版本；同步时建议保持实验空闲，使快照中的地图和试次保持一致。脚本保留手机端数据。

`-Analyze` 调用 scripts/audit-arcore.py，需要 Python、NumPy、Pillow，生成 audit.json、试次和各地图关键帧拼图。audit.json 的 same_baseline_difference 使用同一成功基准的原始世界位姿，recorded_difference_cm 保留应用记录值。双视图分析额外需要 OpenCV、ONNX Runtime 和项目模型：

```powershell
python scripts/audit-arcore.py artifacts/my-experiment --image-geometry --pairs 17:18,18:19
```

双视图分析按快照中最新地图、最新会话选择轮次，以 Essential Matrix 和正深度检查估计旋转，并分别比较地图位姿和 ARCore 原始世界位姿。图像采用保存的 JPEG，特征会与手机原始灰度帧推理产生差异。少量匹配、低视差或集中于同一平面时应结合有效内点数解释结果。

## 相机与云端

图像采集后的计算阶段可暂停相机与 ARCore，后台推理继续。恢复相机并等待稳定跟踪后可再次定位。地图位姿固定后的复算也允许暂停相机。

Cloud Anchors 模式先等待服务解析，再采集一个有效跟踪帧；30 秒为网络请求超时上限，实际等待时间单独记录。云端不提供局部特征内点数据，对应指标为空。托管在建图会话内完成，API Key 模式的有效期为 1 天。

地图与试次通过系统文件选择器导出 ZIP。旧试次保留可读，新协议独立编号，旧三秒采集结果不进入单帧定位基准。实际位置误差由外部实验对照，ground_truth 保留为空。
