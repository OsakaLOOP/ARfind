# 空间服务

`AbsolutePoseService` 封装 ARCore、视觉地图和 Cloud Anchor 观测，发布带时间戳、协方差、来源、置信度和坐标版本的快照。业务层通过 `latest()`、`at()` 和订阅接口读取地图坐标，不直接使用 ARCore 世界坐标。
