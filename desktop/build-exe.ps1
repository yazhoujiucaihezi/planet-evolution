param(
    [switch]$RebuildRuntime,
    [string]$WebView2Version = '1.0.4443.33'
)

$ErrorActionPreference = 'Stop'

$DesktopDir = $PSScriptRoot
$RootDir = Split-Path -Parent $DesktopDir
$DistDir = Join-Path $RootDir 'dist\PlanetEvolution'
$AppDir = Join-Path $DistDir 'app'
$LibDir = Join-Path $AppDir 'lib'
$RuntimeDir = Join-Path $DistDir 'runtime'
$CacheDir = Join-Path $DesktopDir '.cache\webview2'
$TargetClasses = Join-Path $RootDir 'target\classes'
$CpFile = Join-Path $RootDir 'target\cp.txt'
$PomFile = Join-Path $RootDir 'pom.xml'

$JavaHome = $env:JAVA_HOME
if (-not $JavaHome -or -not (Test-Path (Join-Path $JavaHome 'bin\jar.exe'))) {
    if (Test-Path 'D:\JAVA\JDK\bin\jar.exe') {
        $JavaHome = 'D:\JAVA\JDK'
    } else {
        $javaCmd = Get-Command 'java.exe' -ErrorAction SilentlyContinue
        if ($javaCmd) {
            $JavaHome = Split-Path -Parent (Split-Path -Parent $javaCmd.Source)
        }
    }
}
$JarExe = Join-Path $JavaHome 'bin\jar.exe'
$JlinkExe = Join-Path $JavaHome 'bin\jlink.exe'
$CscExe = 'C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe'

function Find-Maven {
    $cmd = Get-Command 'mvn.cmd' -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $cmd2 = Get-Command 'mvn' -ErrorAction SilentlyContinue
    if ($cmd2) { return $cmd2.Source }
    if ($env:MAVEN_HOME) {
        $cand = Join-Path $env:MAVEN_HOME 'bin\mvn.cmd'
        if (Test-Path $cand) { return $cand }
    }
    $candidates = @(
        'D:\JAVA\IDEA\IntelliJ IDEA 2026.1\plugins\maven\lib\maven3\bin\mvn.cmd',
        'C:\Program Files\JetBrains\IntelliJ IDEA\plugins\maven\lib\maven3\bin\mvn.cmd'
    )
    foreach ($c in $candidates) {
        if (Test-Path $c) { return $c }
    }
    return $null
}

function New-PlanetIcon {
    param([string]$OutPath)

    Add-Type -AssemblyName System.Drawing
    $sizes = @(32, 64, 256)
    $pngList = New-Object System.Collections.Generic.List[byte[]]

    foreach ($size in $sizes) {
        $bmp = New-Object System.Drawing.Bitmap($size, $size, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
        $g = [System.Drawing.Graphics]::FromImage($bmp)
        $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
        $g.Clear([System.Drawing.Color]::Transparent)

        $pad = $size * 0.06
        $bgRect = New-Object System.Drawing.RectangleF($pad, $pad, ($size - 2 * $pad), ($size - 2 * $pad))
        $bgPath = New-Object System.Drawing.Drawing2D.GraphicsPath
        $r = $size * 0.22
        $d = $r * 2
        $bgPath.AddArc($bgRect.X, $bgRect.Y, $d, $d, 180, 90)
        $bgPath.AddArc($bgRect.Right - $d, $bgRect.Y, $d, $d, 270, 90)
        $bgPath.AddArc($bgRect.Right - $d, $bgRect.Bottom - $d, $d, $d, 0, 90)
        $bgPath.AddArc($bgRect.X, $bgRect.Bottom - $d, $d, $d, 90, 90)
        $bgPath.CloseFigure()

        $bgBrush = New-Object System.Drawing.Drawing2D.LinearGradientBrush(
            (New-Object System.Drawing.PointF(0, 0)),
            (New-Object System.Drawing.PointF($size, $size)),
            [System.Drawing.Color]::FromArgb(255, 19, 31, 56),
            [System.Drawing.Color]::FromArgb(255, 7, 11, 20)
        )
        $g.FillPath($bgBrush, $bgPath)

        $borderPen = New-Object System.Drawing.Pen([System.Drawing.Color]::FromArgb(220, 212, 175, 55), [Math]::Max(1.0, $size * 0.025))
        $g.DrawPath($borderPen, $bgPath)

        # Back half of gold orbital ring
        $state = $g.Save()
        $g.TranslateTransform($size * 0.5, $size * 0.5)
        $g.RotateTransform(-22)
        $ringPenBack = New-Object System.Drawing.Pen([System.Drawing.Color]::FromArgb(150, 212, 175, 55), [Math]::Max(1.5, $size * 0.055))
        $g.DrawArc($ringPenBack, [float](-$size * 0.38), [float](-$size * 0.13), [float]($size * 0.76), [float]($size * 0.26), 180, 180)
        $g.Restore($state)

        # Planet sphere
        $pSize = $size * 0.48
        $pX = ($size - $pSize) * 0.5
        $pY = ($size - $pSize) * 0.5
        $planetPath = New-Object System.Drawing.Drawing2D.GraphicsPath
        $planetPath.AddEllipse([float]$pX, [float]$pY, [float]$pSize, [float]$pSize)
        $pBrush = New-Object System.Drawing.Drawing2D.PathGradientBrush($planetPath)
        $pBrush.CenterPoint = New-Object System.Drawing.PointF([float]($pX + $pSize * 0.34), [float]($pY + $pSize * 0.30))
        $pBrush.CenterColor = [System.Drawing.Color]::FromArgb(255, 108, 178, 240)
        $pBrush.SurroundColors = @([System.Drawing.Color]::FromArgb(255, 16, 46, 92))
        $g.FillPath($pBrush, $planetPath)

        # Stylized golden continent arcs
        $contBrush = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(165, 106, 186, 114))
        $g.SetClip($planetPath)
        $g.FillEllipse($contBrush, [float]($pX + $pSize * 0.12), [float]($pY + $pSize * 0.26), [float]($pSize * 0.42), [float]($pSize * 0.28))
        $g.FillEllipse($contBrush, [float]($pX + $pSize * 0.52), [float]($pY + $pSize * 0.48), [float]($pSize * 0.38), [float]($pSize * 0.30))
        $g.ResetClip()

        # Planet rim light
        $rimPen = New-Object System.Drawing.Pen([System.Drawing.Color]::FromArgb(110, 170, 215, 255), [Math]::Max(1.0, $size * 0.015))
        $g.DrawEllipse($rimPen, [float]$pX, [float]$pY, [float]$pSize, [float]$pSize)

        # Front half of gold orbital ring
        $state2 = $g.Save()
        $g.TranslateTransform([float]($size * 0.5), [float]($size * 0.5))
        $g.RotateTransform(-22)
        $ringPenFront = New-Object System.Drawing.Pen([System.Drawing.Color]::FromArgb(255, 244, 206, 92), [Math]::Max(1.5, $size * 0.055))
        $g.DrawArc($ringPenFront, [float](-$size * 0.38), [float](-$size * 0.13), [float]($size * 0.76), [float]($size * 0.26), 0, 180)
        $g.Restore($state2)

        $ms = New-Object System.IO.MemoryStream
        $bmp.Save($ms, [System.Drawing.Imaging.ImageFormat]::Png)
        $pngList.Add($ms.ToArray())

        $ms.Dispose()
        $ringPenFront.Dispose()
        $rimPen.Dispose()
        $contBrush.Dispose()
        $pBrush.Dispose()
        $planetPath.Dispose()
        $ringPenBack.Dispose()
        $borderPen.Dispose()
        $bgBrush.Dispose()
        $bgPath.Dispose()
        $g.Dispose()
        $bmp.Dispose()
    }

    $fs = [System.IO.File]::Create($OutPath)
    $bw = New-Object System.IO.BinaryWriter($fs)
    try {
        # ICONDIR header
        $bw.Write([uint16]0)
        $bw.Write([uint16]1)
        $bw.Write([uint16]$sizes.Count)

        $offset = 6 + (16 * $sizes.Count)
        for ($i = 0; $i -lt $sizes.Count; $i++) {
            $s = $sizes[$i]
            $bytes = $pngList[$i]
            $dim = if ($s -ge 256) { [byte]0 } else { [byte]$s }
            $bw.Write($dim)
            $bw.Write($dim)
            $bw.Write([byte]0)
            $bw.Write([byte]0)
            $bw.Write([uint16]1)
            $bw.Write([uint16]32)
            $bw.Write([uint32]$bytes.Length)
            $bw.Write([uint32]$offset)
            $offset += $bytes.Length
        }
        for ($i = 0; $i -lt $sizes.Count; $i++) {
            $bw.Write($pngList[$i])
        }
    } finally {
        $bw.Dispose()
        $fs.Dispose()
    }
}

Write-Host '=== [1/6] 编译后端与准备 classpath ===' -ForegroundColor Cyan
if (-not (Test-Path $JarExe)) { throw "未找到 $JarExe" }
if (-not (Test-Path $JlinkExe)) { throw "未找到 $JlinkExe" }
if (-not (Test-Path $CscExe)) { throw "未找到 $CscExe" }

$mvn = Find-Maven
if ($mvn) {
    Push-Location $RootDir
    try {
        & $mvn -o -B compile
        if ($LASTEXITCODE -ne 0) {
            throw 'Maven 离线编译失败。'
        }
        $needCp = (-not (Test-Path $CpFile)) -or ((Get-Item $PomFile).LastWriteTimeUtc -gt (Get-Item $CpFile).LastWriteTimeUtc)
        if ($needCp) {
            & $mvn -o -B dependency:build-classpath -DincludeScope=runtime "-Dmdep.outputFile=$CpFile"
            if ($LASTEXITCODE -ne 0) {
                throw '生成 target\cp.txt 失败。'
            }
        }
    } finally {
        Pop-Location
    }
} elseif (-not (Test-Path $TargetClasses) -or -not (Test-Path $CpFile)) {
    throw '未找到 Maven 且缺少 target\classes 或 target\cp.txt。'
}

Write-Host "=== [2/6] 获取 Microsoft.Web.WebView2 ($WebView2Version) ===" -ForegroundColor Cyan
$extractDir = Join-Path $CacheDir $WebView2Version
if (-not (Test-Path $extractDir)) {
    New-Item -ItemType Directory -Force -Path $CacheDir | Out-Null
    $zipPath = Join-Path $CacheDir "microsoft.web.webview2.$WebView2Version.zip"
    if (-not (Test-Path $zipPath)) {
        $url = "https://api.nuget.org/v3-flatcontainer/microsoft.web.webview2/$WebView2Version/microsoft.web.webview2.$WebView2Version.nupkg"
        Write-Host "下载: $url"
        Invoke-WebRequest -Uri $url -OutFile $zipPath -UseBasicParsing -TimeoutSec 60
    }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [System.IO.Compression.ZipFile]::ExtractToDirectory($zipPath, $extractDir)
}

$coreDll = Join-Path $extractDir 'lib\net462\Microsoft.Web.WebView2.Core.dll'
$winFormsDll = Join-Path $extractDir 'lib\net462\Microsoft.Web.WebView2.WinForms.dll'
if (-not (Test-Path $coreDll)) {
    $coreDll = Join-Path $extractDir 'lib\net45\Microsoft.Web.WebView2.Core.dll'
    $winFormsDll = Join-Path $extractDir 'lib\net45\Microsoft.Web.WebView2.WinForms.dll'
}
$loaderDll = Join-Path $extractDir 'runtimes\win-x64\native\WebView2Loader.dll'
foreach ($req in @($coreDll, $winFormsDll, $loaderDll)) {
    if (-not (Test-Path $req)) { throw "WebView2 包缺少必要文件: $req" }
}

Write-Host '=== [3/6] 生成应用图标 PlanetEvolution.ico ===' -ForegroundColor Cyan
$icoPath = Join-Path $DesktopDir 'PlanetEvolution.ico'
New-PlanetIcon -OutPath $icoPath

Write-Host '=== [4/6] 打包 Java 应用与依赖 JAR ===' -ForegroundColor Cyan
Get-Process -Name 'PlanetEvolution' -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Milliseconds 300

if (Test-Path $AppDir) { Remove-Item -Recurse -Force $AppDir }
$outExe = Join-Path $DistDir 'PlanetEvolution.exe'
if (Test-Path $outExe) { Remove-Item -Force $outExe }
New-Item -ItemType Directory -Force -Path $LibDir | Out-Null

$appJar = Join-Path $AppDir 'planet-evolution.jar'
& $JarExe cf $appJar -C $TargetClasses .
if ($LASTEXITCODE -ne 0) { throw '打包 planet-evolution.jar 失败。' }

$cpRaw = (Get-Content -Raw -LiteralPath $CpFile).Trim()
$cpItems = $cpRaw -split ';' | Where-Object { $_ -and $_.Trim().Length -gt 0 }
$copiedCount = 0
foreach ($item in $cpItems) {
    $trimmed = $item.Trim()
    if (-not (Test-Path $trimmed)) {
        throw "依赖 JAR 不存在: $trimmed"
    }
    Copy-Item -LiteralPath $trimmed -Destination $LibDir -Force
    $copiedCount++
}
Write-Host "已打包 planet-evolution.jar 并复制 $copiedCount 个依赖 JAR。"

Write-Host '=== [5/6] 构建精简 Java 25 运行时 (jlink) ===' -ForegroundColor Cyan
if ($RebuildRuntime -and (Test-Path $RuntimeDir)) {
    Remove-Item -Recurse -Force $RuntimeDir
}
if (-not (Test-Path (Join-Path $RuntimeDir 'bin\javaw.exe'))) {
    $modules = 'java.base,java.compiler,java.desktop,java.instrument,java.logging,java.management,java.naming,java.net.http,java.prefs,java.rmi,java.scripting,java.security.jgss,java.security.sasl,java.sql,java.xml,jdk.charsets,jdk.crypto.ec,jdk.localedata,jdk.unsupported,jdk.zipfs'
    & $JlinkExe --add-modules $modules --strip-debug --no-header-files --no-man-pages --compress=zip-6 --output $RuntimeDir
    if ($LASTEXITCODE -ne 0) { throw 'jlink 构建运行时失败。' }
} else {
    Write-Host '复用已有 runtime\（传入 -RebuildRuntime 可强制重建）。'
}

Write-Host '=== [6/6] 编译原生桌面壳 PlanetEvolution.exe ===' -ForegroundColor Cyan
Copy-Item -LiteralPath $coreDll -Destination $DistDir -Force
Copy-Item -LiteralPath $winFormsDll -Destination $DistDir -Force
Copy-Item -LiteralPath $loaderDll -Destination $DistDir -Force

$dstCore = Join-Path $DistDir 'Microsoft.Web.WebView2.Core.dll'
$dstWinForms = Join-Path $DistDir 'Microsoft.Web.WebView2.WinForms.dll'
$manifest = Join-Path $DesktopDir 'app.manifest'
$csFile = Join-Path $DesktopDir 'PlanetEvolutionDesktop.cs'

& $CscExe /nologo /optimize+ /platform:x64 /target:winexe /codepage:65001 `
    "/win32manifest:$manifest" `
    "/win32icon:$icoPath" `
    "/out:$outExe" `
    /r:System.dll /r:System.Drawing.dll /r:System.Windows.Forms.dll /r:System.Net.Http.dll `
    "/r:$dstCore" `
    "/r:$dstWinForms" `
    "$csFile"
if ($LASTEXITCODE -ne 0) { throw '编译 PlanetEvolution.exe 失败。' }

$guideSrc = Join-Path $DesktopDir '操作指南.txt'
if (Test-Path $guideSrc) {
    Copy-Item -LiteralPath $guideSrc -Destination (Join-Path $DistDir '操作指南.txt') -Force
}

$totalBytes = (Get-ChildItem -LiteralPath $DistDir -Recurse -File | Measure-Object -Property Length -Sum).Sum
$totalMb = [Math]::Round($totalBytes / 1MB, 1)
$exeKb = [Math]::Round((Get-Item -LiteralPath $outExe).Length / 1KB, 1)

Write-Host ''
Write-Host "打包完成！" -ForegroundColor Green
Write-Host "  可执行文件 : $outExe ($exeKb KB)"
Write-Host "  分发目录   : $DistDir (总大小约 $totalMb MB)"
Write-Host '  说明       : 直接双击 PlanetEvolution.exe 启动，整个 PlanetEvolution 目录可拷到其他 Win10/11 电脑运行。'
