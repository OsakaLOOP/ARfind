#Requires -Version 7.4
# 从已连接设备同步 ARfind 实验文件，供本地审计脚本分析。
[CmdletBinding()]
param(
    [string]$Output = "artifacts/arcore-sync-$(Get-Date -Format yyyyMMdd-HHmmss)",
    [string]$Package = "com.arfind.lab",
    [string]$Serial,
    [switch]$Analyze,
    [string]$Python = "python"
)

$ErrorActionPreference = "Stop"
$adb = Join-Path $PSScriptRoot "..\.tooling\android-sdk\platform-tools\adb.exe"
if (-not (Test-Path -LiteralPath $adb)) { throw "找不到项目内 ADB：$adb" }
$deviceLines = @(& $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match "\tdevice$" })
if ($LASTEXITCODE -ne 0) { throw "ADB 设备查询失败" }
if (-not $Serial) {
    if ($deviceLines.Count -ne 1) { throw "请连接一台已授权设备，或使用 -Serial 指定设备" }
    $Serial = ($deviceLines[0] -split "\s+")[0]
}
if ($Package -notmatch '^[A-Za-z][A-Za-z0-9_.]+$') { throw "应用包名格式无效" }
$target = [IO.Path]::GetFullPath($Output, (Get-Location).Path)
if (Test-Path -LiteralPath $target) { throw "输出目录已存在，请指定新的 -Output：$target" }
New-Item -ItemType Directory -Path $target | Out-Null
$archive = Join-Path $target "experiments.tar"
& $adb -s $Serial exec-out run-as $Package tar -cf - files/experiments > $archive
if ($LASTEXITCODE -ne 0) { throw "ADB 导出实验目录失败，退出码 $LASTEXITCODE" }
& tar -tf $archive | Out-Null
if ($LASTEXITCODE -ne 0) { throw "导出的 TAR 文件校验失败" }
& tar -xf $archive -C $target
if ($LASTEXITCODE -ne 0) { throw "实验目录解包失败" }
& $adb -s $Serial logcat -d -v threadtime -s ARfind AndroidRuntime | Set-Content -Encoding UTF8 (Join-Path $target "logcat.txt")
if ($LASTEXITCODE -ne 0) { throw "Logcat 导出失败" }
$records = @(Get-ChildItem -LiteralPath (Join-Path $target "files/experiments/trials") -Filter result.json -Recurse | ForEach-Object {
    Get-Content -Raw -Encoding UTF8 -LiteralPath $_.FullName | ConvertFrom-Json
})
$manifest = [ordered]@{
    collected_at = (Get-Date).ToString("o")
    serial = $Serial
    package = $Package
    archive_sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $archive).Hash
    trial_count = $records.Count
    arcore_trial_count = @($records | Where-Object { $_.arcore_comparison_status }).Count
}
$manifest | ConvertTo-Json | Set-Content -Encoding UTF8 (Join-Path $target "manifest.json")
if ($Analyze) {
    & $Python (Join-Path $PSScriptRoot "audit-arcore.py") $target
    if ($LASTEXITCODE -ne 0) { throw "实验数据已同步，本地分析失败：$target" }
}
Write-Output "同步完成：$target"
