# 构建与依赖

## 手动下载

所有文件放入项目 `.downloads` 目录，保留下载文件名。

| 文件 | 来源 |
|---|---|
| commandlinetools-win-11479570_latest.zip | https://dl.google.com/android/repository/commandlinetools-win-11479570_latest.zip |
| platform-36_r02.zip | https://dl.google.com/android/repository/platform-36_r02.zip |
| build-tools_r36_windows.zip | https://dl.google.com/android/repository/build-tools_r36_windows.zip |
| platform-tools_r37.0.1-win.zip | https://dl.google.com/android/repository/platform-tools_r37.0.1-win.zip |
| gradle-8.13-bin.zip | https://services.gradle.org/distributions/gradle-8.13-bin.zip |
| superpoint_512.onnx | https://github.com/fabio-sim/LightGlue-ONNX/releases/download/v0.1.0/superpoint_512.onnx |
| superpoint_lightglue.onnx | https://github.com/fabio-sim/LightGlue-ONNX/releases/download/v0.1.0/superpoint_lightglue.onnx |

准备脚本采用项目内 SDK，避免修改系统环境变量，并在复制模型后调用 `scripts/export_static_fp32.py`，把下载的原始动态模型改写为固定形状 FP32 资产，同时写出 `manifest.json`。导出过程会与原始模型逐输出比对，并把报告写入 `artifacts/model-export-report.json`；模型改动后可用 `python scripts/verify-models.py` 在仓库真实照片上复核匹配结果。JDK 17 可使用本机 `C:\Program Files\Java\jdk-17`。Maven 依赖在首次构建时下载，需访问 Google Maven 和 Maven Central。

```powershell
pwsh -File scripts/prepare.ps1
.\gradlew.bat testDebugUnitTest assembleDebug lintDebug
```

## Cloud Anchors 配置

在 `secrets.properties` 中设置 `ARCORE_API_KEY=你的Key`，然后重新编译。空值保留本地模式，界面会提示云端配置状态。Google Cloud 项目需要启用 ARCore API；Android 应用限制应匹配包名 `com.arfind.lab` 和当前签名证书 SHA-1。

```powershell
.\gradlew.bat signingReport
```

API Key 会作为 Android Manifest 元数据随 APK 发布，按 Google Cloud 应用限制配置使用范围。`secrets.properties` 已加入 Git 忽略。

## 安装

```powershell
.tooling/android-sdk/platform-tools/adb.exe devices -l
.tooling/android-sdk/platform-tools/adb.exe install -r app/build/outputs/apk/debug/app-debug.apk
```

Debug APK 使用 Android 调试证书签名，可直接用于实验安装。正式签名包需要使用用户自己的 keystore；项目不保存私钥。
