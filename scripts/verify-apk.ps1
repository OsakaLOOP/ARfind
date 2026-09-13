param([string]$Apk = 'app/build/outputs/apk/debug/app-debug.apk')
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$apkPath = (Resolve-Path -LiteralPath $Apk).Path
& (Join-Path $root '.tooling/android-sdk/build-tools/36.0.0/zipalign.exe') -c -P 16 4 $apkPath
if ($LASTEXITCODE -ne 0) { throw 'APK ZIP 对齐检查失败' }
& (Join-Path $root '.tooling/android-sdk/build-tools/36.0.0/apksigner.bat') verify --verbose --print-certs $apkPath
if ($LASTEXITCODE -ne 0) { throw 'APK 签名验证失败' }
$zip = [System.IO.Compression.ZipFile]::OpenRead($apkPath)
try {
    foreach ($entry in $zip.Entries | Where-Object { $_.FullName -like 'lib/arm64-v8a/*.so' }) {
        $stream = $entry.Open()
        $buffer = [System.IO.MemoryStream]::new()
        try { $stream.CopyTo($buffer); $bytes = $buffer.ToArray() } finally { $stream.Dispose(); $buffer.Dispose() }
        if ($bytes[4] -ne 2 -or $bytes[5] -ne 1) { throw ('不支持的 ELF 格式：' + $entry.FullName) }
        $offset = [BitConverter]::ToUInt64($bytes,32)
        $size = [BitConverter]::ToUInt16($bytes,54)
        $count = [BitConverter]::ToUInt16($bytes,56)
        for ($i=0; $i -lt $count; $i++) {
            $position = [int]($offset + $i*$size)
            if ([BitConverter]::ToUInt32($bytes,$position) -eq 1) {
                $alignment = [BitConverter]::ToUInt64($bytes,$position+48)
                if ($alignment -lt 16384) { throw ('ELF LOAD 段对齐不足：' + $entry.FullName + ' / ' + $alignment) }
            }
        }
        Write-Output ('16 KB ELF 检查通过：' + $entry.FullName)
    }
    foreach ($model in @('superpoint_512.onnx','superpoint_lightglue.onnx')) {
        if (!$zip.GetEntry('assets/models/' + $model)) { throw ('APK 缺少模型：' + $model) }
    }
} finally { $zip.Dispose() }
Get-FileHash -LiteralPath $apkPath -Algorithm SHA256
