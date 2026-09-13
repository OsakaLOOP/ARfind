# 第三方组件

| 组件 | 版本 | 许可与用途 |
|---|---|---|
| ARCore | 1.56.0 | Google ARCore SDK，遵循 SDK 附带条款；相机、VIO 与云端锚点 |
| LightGlue | v0.1_arxiv 权重，经 LightGlue-ONNX v0.1.0 导出 | Apache 2.0 |
| LightGlue-ONNX | v0.1.0 | Apache 2.0；模型输入输出与预处理依据 |
| SuperPoint | 512 关键点 ONNX | Magic Leap 非商业内部研究许可，完整许可随包保存 |
| ONNX Runtime | 1.23.2 | MIT |
| OpenCV | 4.12.0 | Apache 2.0 |
| JUnit | 4.13.2 | EPL 1.0，仅测试 |
| 测试场景图像 | LightGlue-ONNX 示例 sacre_coeur1.jpg | 仅用于开发设备上的模型验证 |

本包面向用户的内部非商业实验。SuperPoint 许可对分发与商业使用有限制，后续若需发布产品，应评估具有相应授权的特征提取器与配套 LightGlue 权重。

许可文件位于 `app/src/main/assets/licenses`，随 APK 提供。
