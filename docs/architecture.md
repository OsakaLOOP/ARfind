# 应用架构

应用采用 `ui`、`domain`、`data`、`spatial`、`vision` 和 `feature` 分层。`ui` 只订阅用例状态；业务坐标统一来自 `AbsolutePoseService`；实验定位实现位于归档目录并通过适配器提供只读地图。

首版数据写入由仓储接口承载，Room 接入可替换实现。领域对象不依赖 Android 类，便于 JVM 单元测试。
