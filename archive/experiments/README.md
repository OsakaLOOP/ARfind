# 实验归档

本目录保存 ARfind 的单帧定位实验实现、实验协议、同步与审计脚本，以及真机验证材料。归档内容保持只读语义，历史试次使用 `schema_version=2`，应用运行时不依赖实验界面。

## 内容

- `src/`：实验应用源码快照（`com.arfind.lab`）。
- `docs/`：实验协议、定位方案、优化记录、构建与验证文档。
- `scripts/`：ADB 同步、模型导出与离线审计工具。
- `artifacts/`：模型报告、设备截图和实验快照索引。

新应用从 `app/src/main/java/com/arfind/lab/domain`、`data` 和 `spatial` 开始实现；实验地图通过适配器读取，实验记录保持只读。
