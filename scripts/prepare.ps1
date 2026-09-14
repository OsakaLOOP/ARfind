param([string]$DownloadDirectory)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$root = Split-Path $PSScriptRoot -Parent
if (!$DownloadDirectory) {
    $DownloadDirectory = Join-Path $root '.download'
    if (!(Test-Path $DownloadDirectory)) { $DownloadDirectory = Join-Path $root '.downloads' }
}
$downloadRoot = (Resolve-Path -LiteralPath $DownloadDirectory).Path
$toolRoot = Join-Path $root '.tooling'
$sdkRoot = Join-Path $toolRoot 'android-sdk'
$packages = @(
    @{ File='commandlinetools-win-11479570_latest.zip'; Top='cmdline-tools'; Dest='android-sdk/cmdline-tools/13.0' },
    @{ File='platform-36_r02.zip'; Top='android-36'; Dest='android-sdk/platforms/android-36'; Sha1='2c1a80dd4d9f7d0e6dd336ec603d9b5c55a6f576' },
    @{ File='build-tools_r36_windows.zip'; Top='android-16'; Dest='android-sdk/build-tools/36.0.0'; Sha1='f16ccffd34de8790dede813a6c7d8e2c11a27b50' },
    @{ File='platform-tools_r37.0.1-win.zip'; Top='platform-tools'; Dest='android-sdk/platform-tools'; Sha1='e03e78b1d80b396f1c3358e31251cb31740e1110' },
    @{ File='gradle-8.13-bin.zip'; Top='gradle-8.13'; Dest='gradle-8.13'; Sha256='20f1b1176237254a6fc204d8434196fa11a4cfb387567519c61556e8710aed78' }
)
foreach ($p in $packages) {
    $archive = Join-Path $downloadRoot $p.File
    if (!(Test-Path -LiteralPath $archive)) { throw "缺少下载文件：$archive" }
    if ($p.Sha1 -and (Get-FileHash $archive -Algorithm SHA1).Hash -ne $p.Sha1) { throw "校验失败：$archive" }
    if ($p.Sha256 -and (Get-FileHash $archive -Algorithm SHA256).Hash -ne $p.Sha256) { throw "校验失败：$archive" }
    $destination = Join-Path $toolRoot $p.Dest
    if (!(Test-Path -LiteralPath $destination)) {
        $stage = Join-Path $toolRoot ('extract-' + [guid]::NewGuid().ToString('N'))
        New-Item -ItemType Directory -Force -Path $stage | Out-Null
        Expand-Archive -LiteralPath $archive -DestinationPath $stage
        New-Item -ItemType Directory -Force -Path (Split-Path $destination -Parent) | Out-Null
        $source = [System.IO.Path]::GetFullPath((Join-Path $stage $p.Top))
        $resolvedDestination = [System.IO.Path]::GetFullPath($destination)
        if (!$source.StartsWith($toolRoot + [System.IO.Path]::DirectorySeparatorChar) -or !$resolvedDestination.StartsWith($toolRoot + [System.IO.Path]::DirectorySeparatorChar)) { throw '安装路径超出项目工具目录' }
        Move-Item -LiteralPath $source -Destination $resolvedDestination
    }
    Write-Output ('已准备：' + $p.File)
}
# 原始动态模型改写为固定形状的 FP32 资产，由导出脚本负责一致性检查与 manifest.json。
$python = Get-Command python -ErrorAction SilentlyContinue
if (!$python) { throw '未找到 python，无法导出固定形状 ONNX 模型' }
$exporter = Join-Path $root 'scripts/export_static_fp32.py'
$modelRoot = Join-Path $root 'app/src/main/assets/models'
& $python.Source $exporter --source $downloadRoot --destination $modelRoot
if ($LASTEXITCODE -ne 0) { throw '模型导出未通过一致性检查' }
$utf8 = [System.Text.UTF8Encoding]::new($false)
[System.IO.File]::WriteAllText((Join-Path $root 'local.properties'), ('sdk.dir=' + $sdkRoot.Replace('\','/') + "`n"), $utf8)
Write-Output '准备完成。首次使用 SDK 请执行许可证确认：'
Write-Output (Join-Path $sdkRoot 'cmdline-tools/13.0/bin/sdkmanager.bat')
Write-Output '.\gradlew.bat testDebugUnitTest assembleDebug lintDebug'
