# 来源与文档索引

## 新应用需求

- [差距分析](C:/Users/WRH/.gemini/antigravity/brain/67b2bc55-78ff-4f5f-be15-49718800420b/gap_analysis.md)：架构层、数据模型（Location、Item、ItemEvent、SpatialMap）、空间服务、UI（导航、列表、详情、AR、我的、状态）、产品功能、其他发现（已有问题、依赖、缺失模块）、汇总。已完整读取，并按所引仓库文档核对。

核查日期：2026-09-13。以下链接用于接口、模型及构建依赖核查。

## Android 与 ARCore

1. [Android 16 SDK 设置](https://developer.android.com/about/versions/16/setup-sdk)：安装 SDK、更新构建配置、兼容性。
2. [Android SDK 软件包索引](https://dl.google.com/android/repository/repository2-3.xml)：Platform 36、Build Tools 36.0.0、Command-line Tools 13.0、Platform Tools 37.0.1 的版本、下载地址和校验值。
3. [ARCore 设备列表](https://developers.google.com/ar/devices)：认证设备、Android、iOS、深度支持说明。具体手机能力以应用运行时检测为准。
4. [ARCore Java 总览](https://developers.google.com/ar/develop/java)：开发环境、会话、相机、锚点、深度、云端锚点、录制与回放。
5. [ARCore Java API](https://developers.google.com/ar/reference/java/com/google/ar/core/package-summary)：Session、Frame、Camera、CameraIntrinsics、Pose、Anchor、Config、PointCloud、异步 Future。
6. [Cloud Anchors 开发指南](https://developers.google.com/ar/develop/java/cloud-anchors/developer-guide)：配置、托管、解析、状态处理。
7. [Cloud Anchors 授权](https://developers.google.com/ar/develop/authorization)：API Key、无 Key 授权、服务启用与应用限制。
8. [Depth 开发指南](https://developers.google.com/ar/develop/java/depth/developer-guide)：支持检查、深度启用、深度图读取、坐标映射。当前算法采用多视图三角化。
9. [ARCore 官方 Java 示例](https://github.com/google-ar/arcore-android-sdk/tree/master/samples/hello_ar_java)：构建配置、相机会话、GL 渲染、生命周期。
10. [ARCore Maven 版本索引](https://dl.google.com/dl/android/maven2/com/google/ar/core/maven-metadata.xml)：固定使用 1.56.0。
11. [Android SDK Platform-Tools 发行说明](https://developer.android.com/tools/releases/platform-tools)：当前最新发行版本 37.0.1（2026年7月），包括 mDNS 后端整合、ADB_TRACE 格式、kill-server 溯源及 Windows libadbusb 支持。

## LightGlue 与 SuperPoint

12. [LightGlue](https://github.com/cvg/LightGlue)：安装、特征提取、匹配、性能配置、许可与论文。
13. [LightGlue 论文](https://arxiv.org/abs/2306.13643)：方法、训练、实验和附录。
14. [SuperPoint 论文](https://arxiv.org/abs/1712.07629)：关键点检测、描述子与自监督训练。
15. [LightGlue-ONNX 文档](https://github.com/fabio-sim/LightGlue-ONNX)：ONNX Export & Inference、Installation、GPU Prerequisites、Example Commands、Browser WebGPU demo、Inference Speedup & Output Quality、Credits；Example Commands 包括 ONNX Export、ONNX Runtime Inference、FP8 Quantization、OpenVINO。
16. [固定模型版本 v0.1.0](https://github.com/fabio-sim/LightGlue-ONNX/releases/tag/v0.1.0)：Individual Models、End-to-end Pipelines、动态尺寸与 opset 16。采用独立 SuperPoint 512 与 LightGlue 模型，便于缓存地图描述子。
17. [固定版本推理实现](https://github.com/fabio-sim/LightGlue-ONNX/blob/v0.1.0/onnx_runner/lightglue.py)：模型输入输出、关键点归一化、像素中心缩放。
18. [固定版本导出实现](https://github.com/fabio-sim/LightGlue-ONNX/blob/v0.1.0/export.py)：输入 `image`、`kpts0/1`、`desc0/1`；输出 `keypoints`、`scores`、`descriptors`、`matches0/1`、`mscores0/1`。
19. [固定版本预处理](https://github.com/fabio-sim/LightGlue-ONNX/blob/v0.1.0/onnx_runner/utils.py)：灰度、缩放、归一化。
20. [ONNX 项目许可](https://github.com/fabio-sim/LightGlue-ONNX/blob/v0.1.0/LICENSE)：Apache 2.0，保留版权声明；SuperPoint 权重许可另查原始来源。

## 数值与构建

21. [OpenCV 相机几何](https://docs.opencv.org/4.12.0/d9/d0c/group__calib3d.html)：相机模型、Rodrigues、triangulatePoints、solvePnPRansac、solvePnPRefineLM、projectPoints。
22. [ONNX Runtime Java API](https://onnxruntime.ai/docs/api/java/ai/onnxruntime/package-summary.html)：OrtEnvironment、OrtSession、SessionOptions、OnnxTensor、资源关闭。
23. [ONNX Runtime Android](https://onnxruntime.ai/docs/tutorials/mobile/deploy-android.html)：Android 部署、执行提供程序、模型兼容性。
24. [Gradle 8.13](https://docs.gradle.org/8.13/release-notes.html)：发行信息与构建环境。
25. [ONNX Runtime Maven 索引](https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/maven-metadata.xml)：固定 1.23.2。
26. [OpenCV Maven 索引](https://repo.maven.apache.org/maven2/org/opencv/opencv/maven-metadata.xml)：固定 4.12.0。
27. [SuperPoint 许可](https://github.com/magicleap/SuperPointPretrainedNetwork/blob/master/LICENSE)：非商业内部研究、所有权、允许用途、分发限制、免责声明。
28. [真实图像测试素材](https://github.com/fabio-sim/LightGlue-ONNX/blob/v0.1.0/assets/sacre_coeur1.jpg)：模型输入与同图匹配检查。
29. [ARCore Pose](https://developers.google.cn/ar/reference/java/com/google/ar/core/Pose?hl=en)：World Coordinate Space 明确说明世界坐标会随环境理解调整，跨帧参考应采用 Anchor；用于本次 ARCore 对比修复。
30. [ARCore 锚点指南](https://developers.google.cn/ar/develop/anchors?hl=en)：锚点更新、复用、有效距离与释放。
31. [ARCore Camera](https://developers.google.com/ar/reference/java/com/google/ar/core/Camera)：getPose 的物理相机轴与图像曝光时刻；getDisplayOrientedPose 的屏幕旋转区别。已读取本地缓存。

## 已读取子文档索引

官方网页原文缓存于 `research/cache`，本地缓存不进入 Git。

- ARCore supported devices：Supported device models；Android device emulators；Android (Google Play)；Device list (CSV file)；Device list (table)；Android (China)；iOS。
- Cloud Anchors developer guide：Prerequisites；Enable the ARCore API；Enable Cloud Anchor capabilities in the session configuration（Java、Kotlin）；Host a Cloud Anchor；Check the mapping quality of feature points；Resolve a previously hosted anchor；Cancel an operation or remove a Cloud Anchor；Check the result state of a Cloud Anchor operation；API quotas for host and resolve requests；Best practices for a good user experience；Deprecation policy；What’s next。
- Use the ARCore API on Google Cloud：Create a new Google Cloud project or use an existing project；Enable the ARCore API；Set up an authorization method；Keyless（Create a service account and signing key、Create tokens on your server、Create tokens on your development machine、Sign the token、Pass the token in the ARCore session）；API Key；What's next。
- Use Depth in your Android app：Prerequisites；Restrict access to Depth-supported devices；Enable Depth；Acquire depth images；Understand depth values；Use depth in shaders；Parse depth information for the current frame；Occlude virtual objects；Extract distance from a depth image；Converting coordinates between camera images and depth images；Depth hit-test；What’s next。
- LightGlue：Installation and demo；Advanced configuration（n_layers、flash、mp、depth_confidence、width_confidence、filter_threshold）；Benchmark（Performance tip）；Training and evaluation；Other links；BibTeX citation；License。
- Pose：World Coordinate Space；Fields（IDENTITY）；Public Constructors（Pose）；Public Methods（compose、extractRotation、extractTranslation、getRotationQuaternion、getTransformedAxis、getTranslation、getXAxis、getYAxis、getZAxis、inverse、makeInterpolated、makeRotation、makeTranslation、qw、qx、qy、qz、rotateVector、toMatrix、toString、transformPoint、tx、ty、tz）；Inherited Methods。
- Working with Anchors：Why use anchors?；How anchors work；Use anchors in your scene（Pick an anchor context、Anchor one or more objects）；Anchor guidelines（Reuse anchors when possible、Keep objects close to anchors、Detach unused anchors）；Types of anchors。
- Camera：Public Methods（equals、getDisplayOrientedPose、getImageIntrinsics、getPose、getProjectionMatrix、getTextureIntrinsics、getTrackingFailureReason、getTrackingState、getViewMatrix、hashCode）；Inherited Methods。

## 推理性能调查（2026-09-13）

31. [NNAPI Execution Provider](https://onnxruntime.ai/docs/execution-providers/NNAPI-ExecutionProvider.html)：默认 NNAPI 可使用 CPU reference；`CPU_DISABLED` 可禁用该设备类型，ORT CPU 对不支持算子的处理仍需单独检查。
32. [固定动态维度](https://onnxruntime.ai/docs/tutorials/mobile/helpers/make-dynamic-shape-fixed.html)：NNAPI 动态输入限制、固定符号维度与完整输入形状的方法。
33. [XNNPACK Execution Provider](https://onnxruntime.ai/docs/execution-providers/Xnnpack-ExecutionProvider.html)：Android Maven 包内提供 XNNPACK；推荐 ORT 单线程、关闭 spinning 并独立设置 XNNPACK 线程数。算子支持范围包含卷积与部分二维矩阵运算。
34. [ORT 线程管理](https://onnxruntime.ai/docs/performance/tune-performance/threading.html)：线程池竞争、spinning、线程数、亲和性。网页可能包含新版本功能，项目仅使用 1.23.2 已存在的配置键。
35. [ORT profiling](https://onnxruntime.ai/docs/performance/tune-performance/profiling-tools.html)：JSON 跟踪记录各算子耗时与线程信息，可由 Perfetto 分析。跟踪采集与性能计时独立执行。
36. [ORT 图优化](https://onnxruntime.ai/docs/performance/model-optimizations/graph-optimizations.html)：Basic、Extended、Layout 优化及离线优化的后端和硬件适用条件。
37. [ORT 1.23.2 Java Session](https://github.com/microsoft/onnxruntime/blob/v1.23.2/java/src/main/java/ai/onnxruntime/OrtSession.java)：核实 `addNnapi`、`addXnnpack`、`setSymbolicDimensionValue`、`enableProfiling`、`endProfiling` 的真实签名。
38. [ORT 1.23.2 NNAPIFlags](https://github.com/microsoft/onnxruntime/blob/v1.23.2/java/src/main/java/ai/onnxruntime/providers/NNAPIFlags.java)：`USE_FP16`、`USE_NCHW`、`CPU_DISABLED`、`CPU_ONLY`。
39. [LightGlue-ONNX v0.1.0 模型代码](https://github.com/fabio-sim/LightGlue-ONNX/blob/v0.1.0/lightglue_onnx/lightglue.py)：默认 9 层，`depth_confidence=-1`、`width_confidence=-1`，关闭提前退出与点裁剪；不能直接套用 PyTorch 自适应版本的性能结论。
40. [QNN Execution Provider](https://onnxruntime.ai/docs/execution-providers/QNN-ExecutionProvider.html)：Qualcomm GPU/HTP 后端、Android 编译、模型形状、量化与校准、上下文缓存、`soc_model`/`htp_arch`、`ep.context_*`、`session.disable_cpu_ep_fallback`。页面中的支持算子清单已逐项转录到 `scripts/export_static_fp32.py` 的 `QNN_SUPPORTED_OPERATORS`，用于导出后的整图核对；该清单没有列出 `Reshape`。当前 Android AAR 的实际 provider 集合为 CPU、NNAPI、XNNPACK，QNN 需要额外运行库与构建工作。
41. [Android NNAPI CPU fallback（中文）](https://developer.android.com/ndk/guides/neuralnetworks?hl=zh-cn#cpu-fallback)：NNAPI 设备分配、CPU fallback、`nnapi-reference` 与设备选择行为。
42. [ONNX Runtime NNAPI Execution Provider（中文）](https://runtime.onnx.org.cn/docs/execution-providers/NNAPI-ExecutionProvider.html)：FP16 relaxed precision、`CPU_DISABLED`、动态形状和支持算子说明。

### 本次完整标题索引

- NNAPI：Requirements；Install；Build；Usage；Configuration Options（NNAPI_FLAG_USE_FP16、NNAPI_FLAG_USE_NCHW、NNAPI_FLAG_CPU_DISABLED、NNAPI_FLAG_CPU_ONLY）；Supported ops。
- Making dynamic input shapes fixed：Usage；Making a symbolic dimension fixed；Making an input shape fixed。
- XNNPACK：Install；Build；Usage；Configuration Options（Recommended configuration、Available Options）；Supported ops。
- Thread management：Set number of intra-op threads；Thread spinning behavior（Spin duration、Spin backoff）；Set number of inter-op threads；Set intra-op thread affinity；Numa support and performance tuning；Custom threading callbacks；Usage in custom ops。
- Profiling Tools：In-code performance profiling；Execution Provider Profiling；Qualcomm QNN EP（Cross-Platform CSV Tracing、TraceLogging ETW Profiling）；GPU Profiling。
- Graph Optimizations：Graph Optimization Levels（Basic、Extended、Layout）；Online/Offline Mode；Usage（Levels、Offline mode：Python、C、C#、C++ API Example）。
- QNN：Install Pre-requisites（QNN Version Requirements）；Build；Pre-built Packages；Qualcomm AI Hub；Configuration Options（EP Provider Options、Run Options）；Supported ONNX operators；Running a model with HTP（Model requirements、Generating a quantized model、Running a quantized model on Windows ARM64）；Running a model with GPU；QNN context binary cache feature（Dump context、Configure path、Enable embed mode）；QNN EP Profiling（General Usage、Optrace-Level Profiling、Optrace Setup、Generating QHAS Data、Additional References）；QNN EP weight sharing；Usage（C++、Python、Inference example）；Error handling（HTP SSR）；Add new operator support（Example PRs）；Mixed precision support；LoRAv2 support。
