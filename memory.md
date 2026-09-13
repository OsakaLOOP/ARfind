# 项目记忆

- 仓库从空目录建立，应用包名为 `com.arfind.lab`，Android 16 / API 36。
- `docs/design.md` 是方案入口；建图时长独立于前后各 3 秒测量窗口。
- 本机系统变量 `ANDROID_HOME` 指向失效的 `D:\Android`；项目 SDK 位于 `.tooling/android-sdk`。
- `app/src/main/assets/models` 存放实际 ONNX 模型，模型原始文件由 `.downloads` 准备，Git 忽略二进制权重。
- 所有实验输出采用米、弧度内部计算；UI 显示厘米、度。位姿记作 `T_A_B`，矩阵列优先。
- 独立参考位置由用户在应用外对照；应用记录位姿、质量和时间，不输入参考位置参与解算。
- 用户实际下载目录为 `.download`；准备脚本同时识别 `.download` 与 `.downloads`。
