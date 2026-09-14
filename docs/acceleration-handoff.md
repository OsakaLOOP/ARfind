# 加速优化交接记录

更新时间：2026-09-14

## 已确认结论

设备为 Galaxy S25 Edge，SoC 属性为 `SM8750`，厂商为 QTI。当前 APK 使用 `onnxruntime-android:1.23.2`，运行时可见 provider 为 `CPU、NNAPI、XNNPACK`；项目内没有 QNN SDK、`libQnnHtp.so`、`libQnnGpu.so` 或 QAIRT 工具链。

原始 NNAPI 配置并未形成完整硬件执行链。手机日志显示多次：`compilation finished successfully on nnapi-reference`。Android 官方文档说明，`nnapi-reference` 是 NNAPI CPU 设备；排除该设备后才能确认没有 NNAPI CPU 执行。ONNX Runtime 日志显示 LightGlue 图共有约 4264 个节点，仅 55 个节点进入 NNAPI 支持分区，其他节点由 CPU EP 执行。

## 算子路由证据

profiling 文件位于 `artifacts/inference-investigation-20260913/files/experiments/benchmarks/diagnostic-1789312488211`。统计的是 ORT profile 中 `cat=Node` 的 `args.provider`。

### CPU 原始配置

`cpu_original` 的 SuperPoint 共 152 个 CPU 节点，主要耗时为 `FusedConv`、`MaxPool`、`Conv`；LightGlue 共 3832 个 CPU 节点，主要耗时为 `MatMul`、`Einsum`、`Softmax`、`Gather`、`Gelu`、`Add`、`LayerNormalization`、`Concat`。这代表完整模型由 ORT CPU EP 执行。

### NNAPI 原始配置

`nnapi_original` 的 SuperPoint 为 148 个 CPU 节点、1 个 NNAPI 节点；LightGlue 为 3779 个 CPU 节点、10 个 NNAPI 节点。NNAPI 节点是 ORT 为支持的局部子图生成的 `Nnapi_*` 节点，并不对应单个原始算子。日志进一步表明这些 NNAPI 分区在 `nnapi-reference` 上执行。

### NNAPI 固定维度配置

`nnapi_fixed` 的 LightGlue profile 为 331 个 CPU 节点、67 个 NNAPI 节点；SuperPoint 为 82 个 CPU 节点、7 个 NNAPI 节点。固定动态维度确实扩大了 NNAPI 分区，但设备仍将 NNAPI 工作编译到 `nnapi-reference`，且实测单图对延迟约 11 秒，属于不可用慢路径。

### XNNPACK 配置

`xnnpack_cpu` 的 SuperPoint 为 96 个 CPU 节点、21 个 XNNPACK 节点；主要由 `Conv` 和 `MaxPool` 执行。LightGlue 仍为 1461 个 CPU 节点，原因是 XNNPACK 不支持该图中的主要 `MatMul/Einsum/Softmax` 组合；当前配置只将 SuperPoint 的部分卷积交给 XNNPACK，LightGlue 匹配仍由 CPU EP 完成。

## 真机测量结果

诊断页面已实现双向顺序、预热、重复采样、温控等级、CPU 时间、PSS、数值一致性和 profile 文件保存。首次测试结果的代表性单图对平均延迟如下：`cpu_original` 约 0.88 s，`cpu_fixed_4` 约 0.77--0.88 s，`nnapi_original` 约 1.16 s，`nnapi_fixed` 约 11.17 s，`xnnpack_cpu` 约 1.11 s。测试期间温控等级由 1 升至 2，PSS 约从 566 MB 持续升高，后续测试必须增加进程重启和冷却间隔。

此前约 2200 ms 的页面基准只测了一次特征提取和同图匹配，且包含会话初始化影响，不能用于判断定位管线性能。当前诊断基准已经改为实际地图关键帧匹配，分开统计初始化、特征、匹配、单图对延迟和 CPU 时间；profile 中保留 provider 与节点耗时。

## 当前实现

- `LightGlueEngine.Configuration` 支持 CPU、NNAPI、XNNPACK、线程数、固定形状、spinning、`CPU_DISABLED` 和 `USE_FP16`。
- 输入图像与匹配张量使用 direct `FloatBuffer` 复用，模型文件按 manifest 和字节数缓存。
- `Localizer` 缓存关键帧描述子矩阵，并缓存已处理帧对的 LightGlue 匹配结果。
- 手机端“推理后端”页面展示配置、历史报告并限制未通过完整验证的配置成为默认配置。
- `InferenceDiagnosticTest` 可回放最近成功试次，执行多配置定位和推理诊断。

## 待办任务

1. 修正 profile 解析和导出链路，确保页面中的 provider 统计直接来自每个配置的 profile 文件；当前部分报告的 `profiles` 数组为空，必须排查 `endProfiling()` 返回路径和文件写入时序。
2. 重新执行带 FP16 的 `nnapi_fp16` 真机测试，记录 `USE_FP16` 与普通 NNAPI 的节点分区、`nnapi-reference` 日志、P50/P95、数值误差和匹配保持率。FP16 是 NNAPI relaxed precision 选项，不等同于离线 FP16 模型转换。
3. 按 Android 文档调用设备枚举和支持查询，明确 `nnapi-reference`、GPU、NPU 的设备名称与类型；验证 `CPU_DISABLED` 是否使不支持的分区回退到 ORT CPU，且不再进入 `nnapi-reference`。
4. 增加 `debug.nn.partition=2` 的调试测试，仅用于确认执行期 fallback；记录该属性的设备影响，生产逻辑不依赖系统调试属性。
5. 将 LightGlue 模型导出为固定关键点上限和可提前退出版本。当前 v0.1.0 导出图默认 9 层、`depth_confidence=-1`、`width_confidence=-1`，因此没有动态提前停止和点裁剪。
6. 评估 SuperPoint 输入分辨率、关键点数量和 LightGlue 层数的精度/延迟曲线；每个模型变体必须使用同一地图和真实试次验证定位误差。
7. 为 `Localizer` 增加候选空间排序、4/8/16/40 级联搜索、PnP 协方差估计、马氏门控和 SE(3) 信息融合；现有描述子缓存不等于完整候选索引。
8. 将建图采集与后台增量解算拆分为有界队列，复用已完成帧对的匹配和三角化结果；当前建图主流程仍由单 worker 串行处理。
9. 完成实时 `AbsolutePoseProvider` 与 ARCore 坐标系版本更新、相对位姿传播和多绝对约束协方差融合的控制器接入；当前类只有发布/订阅骨架。
10. 研究 QNN SDK：申请 Qualcomm AI Engine Direct/QAIRT SDK，取得包含 QNN EP 的 ORT Android 构建，准备 SM8750 对应的 `libQnnHtp.so`/`libQnnGpu.so`，确认 `soc_model`、`htp_arch`、HTP FP16、性能模式和 context binary。QNN HTP 通常需要量化模型；QNN GPU 可使用 FP16 浮点模型。
11. QNN 路径完成后增加 provider 全量执行检查、QNN profiling、SSR 会话重建和上下文缓存，不将 QNN 配置标记为可选默认，直到真实设备通过精度和 P95 验收。
12. 重新评估内存：当前诊断 PSS 接近 600 MB，必须分离模型会话、释放 profile/缓存资源，并在长时间建图和多轮定位后检查增长趋势。

## 下一次真机测试步骤

1. 安装最新 `app-debug.apk` 和 `app-debug-androidTest.apk`。
2. 清理或重启应用进程，等待设备温度回到稳定状态。
3. 保留一份有效地图和成功试次，打开“推理后端”页面。
4. 先运行 `cpu_original`、`cpu_fixed_4`、`xnnpack_cpu`，再运行 `nnapi_original`、`nnapi_fp16`、`nnapi_fixed`。
5. 导出 `files/experiments/benchmarks/<目录>`，同时保存 `logcat` 中的 `nnapi-reference`、provider 分区和异常信息。
6. 只允许在 `selection_verified=true`、没有 `nnapi-reference` 慢路径、匹配保持率不低于 0.99 且定位 P95 达标时选择默认配置。

## 算子与架构复核（2026-09-14）

### 静态图结构

当前 `superpoint_512.onnx` 有 248 个节点，输入为 `[1,1,height,width]`；`superpoint_lightglue.onnx` 有 9729 个节点，四个输入分别含 `num_keypoints0`、`num_keypoints1` 动态维度。LightGlue 图没有 `If`、`Loop`、`Scan`，动态性来自输入形状和导出器生成的 `Shape/Gather/Reshape/Where/ScatterND` 索引链。

LightGlue 的主要计算包括 204 个 `MatMul`、28 个 `Einsum`、36 个 `Softmax`、36 个 `LayerNormalization`、36 个 `Gelu`、36 个 `Erf`，以及 3 个 `ScatterND`、4 个 `GatherElements`、2 个 `LogSoftmax` 和成组的 `ArgMax/Where/Equal/And`。这些算子共同构成 9 层匹配器；当前 NNAPI 和 XNNPACK 均无法把它们组成连续的硬件子图。

### CPU 路由归因

- SuperPoint 原始图的 CPU 事件主要是 `FusedConv`、`MaxPool`、`Gather`、`Reshape`、`Transpose` 和后处理布尔/索引算子。XNNPACK 只接管卷积和池化的一部分，仍保留 96 个 CPU 节点；NNAPI 固定形状只得到 7 个 NNAPI 分区，82 个节点仍在 CPU。
- LightGlue 原始图的 3832 个 CPU 事件主要是 `MatMul`、`Einsum`、`Softmax`、`Gather`、`Gelu`、`LayerNormalization`、`Concat` 和 `Reshape`。固定形状后 profile 变为 331 个 CPU 事件和 67 个 NNAPI 分区，但 CPU 仍保留 `Einsum` 28 次、`ScatterND` 3 次、`LogSoftmax` 2 次、`ArgMax` 2 次及索引/布尔链；这些分区在设备日志中全部编译到 `nnapi-reference`。
- `NNAPI_FLAG_USE_FP16` 只允许 relaxed precision，不能增加算子覆盖范围，也不会将 CPU 节点迁移到 GPU/NPU。离线 FP16 权重可能减少带宽和内存，但当前 ORT Android AAR 仍会按 NNAPI 支持矩阵分区，不能解决 `Einsum`、动态索引和输出后处理的断裂。

### 直接改造的可行边界

固定维度仍有价值，目标应从“运行时给符号维度赋值”调整为“导出固定上限模型并在输入端 padding/mask”。SuperPoint 可固定图像尺寸；LightGlue 可固定两侧关键点上限，例如 512，并在 Java 层按分数截断、补零和传递有效长度。当前实现遇到关键点数量变化会重建会话，因此尚未达到稳定固定图的效果。该改造有助于 NNAPI/QNN 编译缓存，也能减少 ORT 的形状推导开销，但不会单独把 LightGlue 变成 NNAPI 硬件路径。

减少层数和提前退出属于模型变体优化。当前 v0.1.0 导出使用 9 层，`depth_confidence=-1`、`width_confidence=-1`，没有提前退出或点裁剪；降低层数、固定关键点上限和删除导出后的动态后处理可能减少 CPU 时间，但必须重新验证匹配保持率与 PnP 误差。仅修改 Java 会话参数无法实现提前退出。

### Qualcomm QNN 判断

当前正式 QNN GPU 基准统一使用原始 FP32 ONNX 资产。此前生成的离线 FP16 固定模型暂存于工作区，未纳入模型 manifest、默认配置或验收结论；后续是否保留取决于独立的精度、覆盖率和端到端延迟测试。

Galaxy S25 Edge 的 `SM8750` 属于 QTI 平台，而当前 `onnxruntime-android:1.23.2` 不含 QNN EP。QNN HTP 通常要求静态形状和量化模型，QNN GPU 可使用 FP16 浮点模型；两条路径都需要 Qualcomm AI Engine Direct/QAIRT SDK、带 QNN EP 的 ORT Android 构建以及设备侧 `libQnnHtp.so` 或 `libQnnGpu.so`。还需设置与 SM8750 匹配的 `soc_model`/`htp_arch`，并处理 context binary、性能模式和 HTP SSR 后的会话重建。

QNN 的优先顺序应为：先用固定上限模型删除动态索引和输出后处理中的不必要分支，再分别准备 HTP 量化校准版本与 GPU FP16 版本；随后用 QNN profiling 检查整图分配。当前模型包含大量 `Einsum`、`ScatterND`、动态 `Gather` 和布尔索引，必须先以 QNN operator support 检查确认覆盖率，不能根据 NNAPI 分区数量推断 QNN 结果。

### 结论

在现有 AAR 和设备环境下，NNAPI/XNNPACK 只能提供局部 CPU 优化，不能形成基本可用的 GPU/NPU 加速链。可立即实施的工作是固定上限导出、padding/mask 输入、减少 LightGlue 层数的模型变体，以及修正 profiling 文件写入时序；这些工作为 QNN 编译准备输入并减少 CPU 形状开销。获得 Qualcomm 硬件加速需要引入 QNN SDK 和定制 ORT 构建，建议将 QNN GPU FP16 作为第一条验证路径，HTP 量化作为第二条路径。

## 性能与替代部署后端复核（2026-09-14）

### LightGlue 官方性能建议的适用范围

LightGlue 官方性能说明将主要收益归因于 PyTorch 2.x `torch.compile`、FlashAttention、混合精度、提前停止和关键点裁剪。当前仓库使用的 v0.1.0 ONNX 导出配置是 9 层、`flash=false`、`depth_confidence=-1`、`width_confidence=-1`；导出后图中也没有保留 Python 控制流。因此，官方 PyTorch 性能数字不能直接套用到当前 ONNX 图。

`torch.compile` 只对 PyTorch 运行时有效，不能改变已经导出的 ONNX 图；FlashAttention 需要 CUDA/特定 GPU kernel，Android ORT、NNAPI 和 XNNPACK 不会因为打开 Python 参数而自动获得该 kernel。混合精度在 PyTorch CUDA 上可能有效，在当前 Android NNAPI 路径中只对应 relaxed precision，不能扩大 NNAPI 算子覆盖。提前停止和关键点裁剪依赖模型内部动态控制流，当前 ONNX 导出未包含这些机制。

### 当前模型的后端适配判断

| 后端 | 当前图可运行性 | 可获得的加速 | 整图覆盖判断 |
|---|---|---|---|
| ORT CPU | 已验证 | ARM CPU、图优化、线程池 | 完整执行，当前基线 |
| ORT XNNPACK | 已验证 | SuperPoint 部分 Conv/Pool | LightGlue 主体仍由 CPU 执行 |
| ORT NNAPI | 已验证 | 固定图上的局部 NNAPI 分区 | `nnapi-reference` 为 CPU 设备，不能视为 GPU/NPU |
| PyTorch eager/compile | 需要重建 PyTorch 推理链 | CPU 或 CUDA 上的 compile/FlashAttention | Android 端没有现成 CUDA 路径，不能直接复用当前 ONNX AAR |
| ExecuTorch XNNPACK | 理论上可导出 | ARM CPU | 仍受算子分区和 kernel 覆盖限制，不能提供 Qualcomm GPU/NPU |
| ExecuTorch Vulkan | 理论上可导出 | Vulkan GPU | 当前模型的动态索引、ScatterND、Einsum 和输出后处理需要逐算子验证，不能保证整图委派 |
| ExecuTorch Qualcomm | 可作为独立部署路线 | Adreno GPU 或 Hexagon | 需要 Qualcomm AI Engine Direct/QNN SDK；partitioner 不支持的节点会留在 CPU |
| ORT QNN EP | 可作为独立部署路线 | Adreno GPU 或 HTP | 需要定制 ORT/QNN 运行库；当前 AAR 不包含该 EP |

### ExecuTorch 的现实边界

ExecuTorch Qualcomm backend 通过 Qualcomm AI Engine Direct 委派到 Adreno GPU 和 Hexagon，具备真实硬件路径，但要求在 Linux/WSL 上构建、安装匹配版本的 QNN SDK，并针对具体 Snapdragon 芯片生成 `.pte`。它的 partitioner 只会委派已实现 builder 的算子；未覆盖节点保留在 ExecuTorch CPU delegate。当前 FP16 固定 LightGlue 图有约 2946 个节点，仍包括 204 个 `MatMul`、28 个 `Einsum`、36 个 `Softmax`、90 个 `Sqrt`、3 个 `ScatterND`、大量 `Gather/Where/Cast` 和最终索引后处理。仅有模型固定形状不足以证明 Qualcomm backend 能完整接管这些节点。

ExecuTorch Vulkan 适合验证 GPU kernel 覆盖，但当前 Android 工程没有 ExecuTorch runtime、`.pte` 资产、Vulkan delegate 或内存绑定代码。Vulkan 后端即使成功委派矩阵乘法，也可能因 `Einsum`、动态 Gather/Scatter 和 int64 匹配索引形成多个 CPU 分区；跨 delegate 的张量复制可能抵消局部 GPU 收益。XNNPACK 路线同样只能作为 CPU 优化，不能满足全硬件覆盖。

### 验证优先级

不重构模型和不训练模型的前提下，唯一值得投入的硬件验证是 Qualcomm backend 或 ORT QNN GPU 路径。验证必须先做 AOT partition report，统计每个算子的 delegate/CPU 归属，再运行端到端 P50/P95；只要存在大量 CPU 分区或跨设备复制，就不能称为全加速。FP16 固定模型可以作为 GPU 浮点输入候选，但当前导出图的 `Sqrt`、`Einsum`、`ScatterND`、int64 索引和 Cast 链必须以目标 SDK 的实际 partitioner 结果为准。

PyTorch `torch.compile`、FlashAttention 和 mixed precision 适合桌面 CUDA 性能实验，不适合直接解决本 Android 部署问题。ExecuTorch Vulkan 可作为无 Qualcomm SDK 时的探索性实验；ExecuTorch Qualcomm 与 ORT QNN 都属于需要额外 SDK、原生库和运行时集成的独立产品路径，不能通过修改现有 `LightGlueEngine` 的 provider 枚举完成。
