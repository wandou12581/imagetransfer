# 图片传输测试监控：同时跟踪客户端/服务端日志与缓存目录
$ErrorActionPreference = 'SilentlyContinue'
$clientLog = 'C:\Users\lenovo\AppData\Roaming\.minecraft\versions\1.21.1-Fabric 0.17.3\logs\latest.log'
$serverLog = 'C:\Users\lenovo\Desktop\1.21.1 fabric server\logs\latest.log'
$clientCache = 'C:\Users\lenovo\AppData\Roaming\.minecraft\versions\1.21.1-Fabric 0.17.3\imagetransfer\client\cache'
$serverMedia = 'C:\Users\lenovo\Desktop\1.21.1 fabric server\imagetransfer\server\media'

$pattern = '图传|ImageTransfer|ImageCache|ImageRelay|入库|预览|preview|mediaKbps|Exception|ERROR|@Mixin|Mixin apply|Disconnect|disconnect|kicked|Kicked'

$pos = @{}
foreach ($p in @($clientLog, $serverLog)) { $pos[$p] = 0L }

function Read-NewLines($path, $tag) {
    if (-not (Test-Path $path)) { return }
    try {
        $fs = [System.IO.File]::Open($path, 'Open', 'Read', 'ReadWrite')
    } catch { return }
    try {
        $len = $fs.Length
        if ($pos[$path] -gt $len) { $pos[$path] = 0L }   # 日志被轮转/覆盖
        if ($len -le $pos[$path]) { return }
        $fs.Seek($pos[$path], 'Begin') | Out-Null
        $reader = New-Object System.IO.StreamReader($fs)
        while (-not $reader.EndOfStream) {
            $line = $reader.ReadLine()
            if ($line -match $pattern) { Write-Output ("[$tag] " + $line) }
        }
        $pos[$path] = $fs.Position
        $reader.Dispose()
    } finally { $fs.Dispose() }
}

$lastCache = ''
while ($true) {
    Read-NewLines $clientLog 'client'
    Read-NewLines $serverLog 'server'
    $files = @(Get-ChildItem $clientCache -Recurse -File 2>$null)
    $sig = "$($files.Count)/$(($files | Measure-Object Length -Sum).Sum)"
    if ($sig -ne $lastCache) {
        $lastCache = $sig
        $names = ($files | Sort-Object LastWriteTime -Descending | Select-Object -First 3 | ForEach-Object { $_.Name + '(' + $_.Length + ')' }) -join ', '
        Write-Output ("[cache] 文件数=" + $files.Count + " 最近: " + $names)
    }
    Start-Sleep -Milliseconds 800
}
