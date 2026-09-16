# 数据模型

`Location` 保存地点元数据、地图坐标位姿、协方差、坐标版本、来源、置信度和状态。`Item` 通过 `locationId` 归属地点；`ItemEvent` 为后续取用、移动和归还事件保留 schema。地点采用软删除，避免物品失去归属。

`SpatialMap` 标识地图版本和扫描质量。地图版本变化后引用旧版本的地点进入 `NEEDS_RELOCALIZATION`。
