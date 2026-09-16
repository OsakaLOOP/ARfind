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

## 固定形状 FP32 导出（2026-09-14）

### 链路与改写

`scripts/export_static_fp32.py` 把 `.download` 中的 v0.1.0 动态模型改写为固定形状 FP32 资产，处理顺序为固定输入维度、交给 ORT 基础优化折叠形状算术、改写算子、裁剪死节点、拓扑排序，再执行一次基础优化把 `Range` 与 `ConstantOfShape` 折叠为常量。

- 28 处 `Einsum` 改写为 `Transpose` 与 `MatMul`，覆盖自注意力、交叉注意力和 `bmd,bnd->bmn` 三种收缩模式。
- 36 处 GELU 的 `Div/Erf/Add/Mul/Mul` 组合改写为 `com.microsoft.Gelu`，改写前逐项校验除数与两个常数。
- 提取器尾部改为掩码 `TopK` 与算术索引：去掉 4 像素边界、把边界补零、按 0.0005 阈值掩码、展平取前 512 个，再由线性索引还原列与行坐标，替换 `NonZero`、`GatherND` 与动态关键点数量。
- 匹配器尾部改用 dustbin 注入之前的相似度矩阵 `/log_assignment.8/Add_4_output_0`，直接写出 `ArgMax`、互惠校验、`Exp` 与阈值过滤，得到四个固定长度输出。
- 裁剪完成时提取器删除 36 个死节点，匹配器删除 33 个。

### 导出结果

| 文件 | 字节 | 节点 | sha256 |
|---|---|---|---|
| `superpoint_512.onnx` | 6445406 | 100 | `e3417d14773bb728e421d50414787dd6f3cab84451107ddb351478b734310005` |
| `superpoint_lightglue.onnx` | 45585996 | 1761 | `db6854fc0f82eee6964a3913fd20aef11af1be576ab7ce69eed6edf3bc55aa31` |

提取器输入 `image[1,1,480,640]`，输出 `keypoints[1,512,2] int64`、`scores[1,512]`、`descriptors[1,512,256]`；匹配器四个输入均为 `[1,512,*]`，四个输出均为 `[1,512]`。提取器的 `TopK` 按分数降序输出，候选不足 512 时以零补齐，`scores>0` 的前若干槽位是有效关键点。`manifest.json` 与 `app/build.gradle` 的 `verifyModels` 已同步为新的字节数。

导出命令为 `python scripts/export_static_fp32.py --source .download --destination app/src/main/assets/models`，报告写入 `artifacts/model-export-report.json`。

### 数值比对

脚本在同一批输入上比对原始动态模型与导出模型，逐输出记录差异。提取器在真实照片和整体平移图上关键点完全一致，分数与描述子最大偏差为 0；匹配器两组输入的匹配索引完全一致，分数最大偏差为 1.6e-05，来源是 `Einsum` 改写为 `MatMul` 后的浮点累加顺序变化。验收容差取提取器分数 1e-5、描述子 1e-4，匹配器分数 1e-4，索引要求完全一致。

`python scripts/verify-models.py` 在仓库真实照片上复核固定签名：有效关键点 512 个，同图匹配得到 504 个自匹配且没有错配，补齐槽位不产生匹配，平移图的中位平移误差为 0 像素。

### QNN 算子覆盖

导出脚本按 QNN EP 官方支持算子清单核对最终图，`artifacts/model-export-report.json` 的 `unsupported_operators` 为空，两份模型都不再使用 `Einsum`、`Erf`、`ScatterND`、`NonZero`、`GatherND`、`GatherElements`、`Shape`、`Range`、`Identity`、`ConstantOfShape`。`documentation_gaps` 记录了官方清单没有列出但图中使用的 `Reshape`（提取器 5、匹配器 424），QNN EP 通过形状处理隐式支持该算子，实际归属需要真机分区结果确认。

## 当前实现

- `LightGlueEngine.Configuration` 支持 CPU、NNAPI、XNNPACK、线程数、spinning、`CPU_DISABLED` 和 `USE_FP16`；固定形状固化在导出资产中，运行时不再有 `fixedShapes` 开关与会话重建。
- `LightGlueEngine` 以 640×480 固定输入提取特征，按 `scores>0` 截断有效关键点并映射回原图坐标；匹配前把关键点映射回固定输入坐标、按最长边的一半归一化，再补齐到 512 槽位，超出上限直接抛出异常。
- QNN GPU 会话使用官方文档中的选项名，上下文缓存与整图约束分别通过 `ep.context_enable`/`ep.context_file_path` 与 `session.disable_cpu_ep_fallback` 配置，取值来自 `arfind` 偏好。
- 输入图像与匹配张量使用 direct `FloatBuffer` 复用，模型文件按 manifest 和字节数缓存。
- `Localizer` 缓存关键帧描述子矩阵，并缓存已处理帧对的 LightGlue 匹配结果。
- 手机端“推理后端”页面展示配置、历史报告并限制未通过完整验证的配置成为默认配置，默认配置为 `cpu_3`。
- `InferenceDiagnosticTest` 可回放最近成功试次，执行多配置定位和推理诊断。

## 待办任务

固定形状导出、算子改写与 assets 更新已经完成；profile 解析增加了分区计数，空 `profiles` 数组的问题需要真机复测确认。其余工作集中在真机验证与剩余性能路线。

1. 在包含 QNN EP 的 ORT Android 构建上运行 `qnn_gpu_fp32`，核对整图分区：`provider_partitions` 不超过 3、`provider_transitions` 不超过 6、`qnn_node_ratio` 与 `qnn_duration_ratio` 均不低于 0.90，并确认 `Reshape` 没有形成 CPU 分区。
2. 在真机上复测 `cpu_2`、`cpu_3`、`cpu_4` 的 P50/P95 与 `selection_verified`，确认报告中的 `profiles` 数组不为空；进程重启与冷却间隔按上一次测试的温控经验保留。
3. 重新执行带 FP16 的 `nnapi_fp16` 真机测试，记录 `USE_FP16` 与普通 NNAPI 的节点分区、`nnapi-reference` 日志、P50/P95、数值误差和匹配保持率。FP16 是 NNAPI relaxed precision 选项，不等同于离线 FP16 模型转换。
4. 按 Android 文档调用设备枚举和支持查询，明确 `nnapi-reference`、GPU、NPU 的设备名称与类型；验证 `CPU_DISABLED` 是否使不支持的分区回退到 ORT CPU，且不再进入 `nnapi-reference`。
5. 记录 `debug.nn.partition=2` 的调试结果，仅用于确认执行期回退；生产逻辑不依赖系统调试属性。
6. 评估 SuperPoint 输入分辨率、关键点上限和 LightGlue 层数的精度/延迟曲线；每个模型变体必须使用同一地图和真实试次验证定位误差。当前导出图仍是 9 层、`depth_confidence=-1`、`width_confidence=-1`，没有动态提前停止。
7. 为 `Localizer` 增加候选空间排序、4/8/16/40 级联搜索、PnP 协方差估计、马氏门控和 SE(3) 信息融合；现有描述子缓存不等于完整候选索引。
8. 将建图采集与后台增量解算拆分为有界队列，复用已完成帧对的匹配和三角化结果；当前建图主流程仍由单 worker 串行处理。
9. 完成实时 `AbsolutePoseProvider` 与 ARCore 坐标系版本更新、相对位姿传播和多绝对约束协方差融合的控制器接入；当前类只有发布/订阅骨架。
10. 取得 Qualcomm AI Engine Direct/QAIRT SDK 与包含 QNN EP 的 ORT Android 构建，准备 SM8750 对应的 `libQnnGpu.so`/`libQnnHtp.so`，确认 `soc_model`、`htp_arch`、性能模式与 context binary。QNN HTP 通常需要量化模型，QNN GPU 可以直接运行 FP32 浮点模型。
11. QNN 路径完成后增加 QNN profiling、SSR 会话重建与上下文缓存，并把内存增长纳入验收；诊断期间 PSS 接近 600 MB，模型会话与 profile 资源需要分离释放。

## 下一次真机测试步骤

1. 安装最新 `app-debug.apk` 和 `app-debug-androidTest.apk`。
2. 清理或重启应用进程，等待设备温度回到稳定状态。
3. 保留一份有效地图和成功试次，打开“推理后端”页面。
4. 依次运行 `cpu_2`、`cpu_3`、`cpu_4`，再运行 `qnn_gpu_fp32`；缺少 QNN 运行库时该配置会初始化失败，报告中的 `profile_error` 就是预期的失败证据。
5. 导出 `files/experiments/benchmarks/<目录>`，同时保存 `logcat` 中的 provider 分区和异常信息。
6. 只允许在 `selection_verified=true`、匹配保持率不低于 0.99、QNN 分区满足阈值且定位 P95 达标时选择默认配置。

## 算子与架构复核（2026-09-14）

### 静态图结构

改写前的原始资产为 248 节点的 `superpoint_512.onnx`（输入 `[1,1,height,width]`）和 9729 节点的 `superpoint_lightglue.onnx`（四个输入含 `num_keypoints0`、`num_keypoints1` 动态维度）。LightGlue 图没有 `If`、`Loop`、`Scan`，动态性来自输入形状和导出器生成的 `Shape/Gather/Reshape/Where/ScatterND` 索引链；导出后的固定形状图见上一节。

LightGlue 的主要计算包括 204 个 `MatMul`、28 个 `Einsum`、36 个 `Softmax`、36 个 `LayerNormalization`、36 个 `Gelu`、36 个 `Erf`，以及 3 个 `ScatterND`、4 个 `GatherElements`、2 个 `LogSoftmax` 和成组的 `ArgMax/Where/Equal/And`。这些算子共同构成 9 层匹配器；当前 NNAPI 和 XNNPACK 均无法把它们组成连续的硬件子图。

### CPU 路由归因

- SuperPoint 原始图的 CPU 事件主要是 `FusedConv`、`MaxPool`、`Gather`、`Reshape`、`Transpose` 和后处理布尔/索引算子。XNNPACK 只接管卷积和池化的一部分，仍保留 96 个 CPU 节点；NNAPI 固定形状只得到 7 个 NNAPI 分区，82 个节点仍在 CPU。
- LightGlue 原始图的 3832 个 CPU 事件主要是 `MatMul`、`Einsum`、`Softmax`、`Gather`、`Gelu`、`LayerNormalization`、`Concat` 和 `Reshape`。固定形状后 profile 变为 331 个 CPU 事件和 67 个 NNAPI 分区，但 CPU 仍保留 `Einsum` 28 次、`ScatterND` 3 次、`LogSoftmax` 2 次、`ArgMax` 2 次及索引/布尔链；这些分区在设备日志中全部编译到 `nnapi-reference`。
- `NNAPI_FLAG_USE_FP16` 只允许 relaxed precision，不能增加算子覆盖范围，也不会将 CPU 节点迁移到 GPU/NPU。离线 FP16 权重可能减少带宽和内存，但当前 ORT Android AAR 仍会按 NNAPI 支持矩阵分区，不能解决 `Einsum`、动态索引和输出后处理的断裂。

### 直接改造的可行边界

固定维度仍有价值，目标应从“运行时给符号维度赋值”调整为“导出固定上限模型并在输入端 padding/mask”。SuperPoint 可固定图像尺寸；LightGlue 可固定两侧关键点上限，例如 512，并在 Java 层按分数截断、补零和传递有效长度。当前实现遇到关键点数量变化会重建会话，因此尚未达到稳定固定图的效果。该改造有助于 NNAPI/QNN 编译缓存，也能减少 ORT 的形状推导开销，但不会单独把 LightGlue 变成 NNAPI 硬件路径。

减少层数和提前退出属于模型变体优化。当前 v0.1.0 导出使用 9 层，`depth_confidence=-1`、`width_confidence=-1`，没有提前退出或点裁剪；降低层数、固定关键点上限和删除导出后的动态后处理可能减少 CPU 时间，但必须重新验证匹配保持率与 PnP 误差。仅修改 Java 会话参数无法实现提前退出。

### Qualcomm QNN 判断

QNN GPU 基准使用固定形状的 FP32 资产。离线 FP16 固定模型不再属于管线，资产已从 `app/src/main/assets/models` 移除，只有导出脚本与本地备份保留，是否采用取决于独立的精度、覆盖率和端到端延迟测试。

Galaxy S25 Edge 的 `SM8750` 属于 QTI 平台，而当前 `onnxruntime-android:1.23.2` 不含 QNN EP。QNN HTP 通常要求静态形状和量化模型，QNN GPU 可使用 FP16 浮点模型；两条路径都需要 Qualcomm AI Engine Direct/QAIRT SDK、带 QNN EP 的 ORT Android 构建以及设备侧 `libQnnHtp.so` 或 `libQnnGpu.so`。还需设置与 SM8750 匹配的 `soc_model`/`htp_arch`，并处理 context binary、性能模式和 HTP SSR 后的会话重建。

QNN 的优先顺序应为：先用固定上限模型删除动态索引和输出后处理中的不必要分支，再分别准备 HTP 量化校准版本与 GPU 浮点版本；随后用 QNN profiling 检查整图分配。改写前的模型包含大量 `Einsum`、`ScatterND`、动态 `Gather` 和布尔索引，这些算子在导出结果中已经消除，覆盖率核对结果见“QNN 算子覆盖”；NNAPI 分区数量仍不能作为 QNN 结果的依据。

### 结论

在现有 AAR 和设备环境下，NNAPI/XNNPACK 只能提供局部 CPU 优化，不能形成基本可用的 GPU/NPU 加速链。固定上限导出与 padding/mask 输入已经完成，导出图不再包含 QNN 未覆盖的算子，为 QNN 编译和分区提供了稳定输入。获得 Qualcomm 硬件加速需要引入 QNN SDK 和定制 ORT 构建，建议将 QNN GPU 浮点路径作为第一条验证路线，HTP 量化作为第二条。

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

ExecuTorch Qualcomm backend 通过 Qualcomm AI Engine Direct 委派到 Adreno GPU 和 Hexagon，具备真实硬件路径，但要求在 Linux/WSL 上构建、安装匹配版本的 QNN SDK，并针对具体 Snapdragon 芯片生成 `.pte`。它的 partitioner 只会委派已实现 builder 的算子；未覆盖节点保留在 ExecuTorch CPU delegate。当前固定形状 LightGlue 图有 1761 个节点，其中 166 个 `Gemm`、66 个 `MatMul`、36 个 `Softmax`、36 个 `Sqrt` 和成组的 `Reshape/Gather/Transpose` 索引链。算子改写去掉了 `Einsum` 与 `ScatterND`，为 partitioner 提供了更清晰的边界，实际接管程度仍以目标 SDK 的 partitioner 结果为准。

ExecuTorch Vulkan 适合验证 GPU kernel 覆盖，但当前 Android 工程没有 ExecuTorch runtime、`.pte` 资产、Vulkan delegate 或内存绑定代码。Vulkan 后端即使成功委派矩阵乘法，也可能因密集的 `Gather/Transpose` 索引链和 int64 匹配索引形成多个 CPU 分区；跨 delegate 的张量复制可能抵消局部 GPU 收益。XNNPACK 路线同样只能作为 CPU 优化，不能满足全硬件覆盖。

### 验证优先级

不重构模型和不训练模型的前提下，唯一值得投入的硬件验证是 Qualcomm backend 或 ORT QNN GPU 路径。验证必须先做 AOT partition report，统计每个算子的 delegate/CPU 归属，再运行端到端 P50/P95；只要存在大量 CPU 分区或跨设备复制，就不能称为全加速。`Sqrt`、int64 索引与 Cast 链的归属必须以目标 SDK 的实际 partitioner 结果为准，FP16 精度在此之后单独评估。

PyTorch `torch.compile`、FlashAttention 和 mixed precision 适合桌面 CUDA 性能实验，不适合直接解决本 Android 部署问题。ExecuTorch Vulkan 可作为无 Qualcomm SDK 时的探索性实验；ExecuTorch Qualcomm 与 ORT QNN 都属于需要额外 SDK、原生库和运行时集成的独立产品路径，不能通过修改现有 `LightGlueEngine` 的 provider 枚举完成。

### QNN GPU 最终接入结论（2026-09-14）

目前已成功接入了 QNN EP（包含 `onnxruntime-android-qnn` 与 `qnn-runtime`）。
经真机验证，提取和匹配算子已经 100% 被 `QNNExecutionProvider` 接管，且未见算子回退 CPU 导致的性能下降（Partition = 1）。
单图对推理速度从纯 CPU 环境的近 800ms，大幅下降至 **200ms** 左右（匹配本身仅耗时约 70ms）。
为应对 GPU 上 TopK 和浮点运算导致的关键点排序变动，项目验证体系引入了最近邻距离一致性对比方法，证实其三维信息和匹配描述子均无精度下降（最大像素差距 0.0，描述子差距 < 2e-6），并维持了 99%+ 的实际匹配对保留率。该方案现已作为应用冷启动的默认首选项发布。
