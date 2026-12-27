# 启动「星球演化」后端（动态解析 classpath，兼容任意机器与 Maven 环境）
#
# 说明：离线环境若无 fat jar，这里通过 Maven 自动生成并缓存 target\cp.txt，
# 仅在 cp.txt 不存在或 pom.xml 比 cp.txt 新时重新生成。

$ErrorActionPreference = 'Stop'

$classes = Join-Path $PSScriptRoot 'target\classes'
$pom = Join-Path $PSScriptRoot 'pom.xml'
$cpFile = Join-Path $PSScriptRoot 'target\cp.txt'

function Find-Maven {
    $cmd = Get-Command 'mvn.cmd' -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $cmd2 = Get-Command 'mvn' -ErrorAction SilentlyContinue
    if ($cmd2) { return $cmd2.Source }
    if ($env:MAVEN_HOME) {
        $cand = Join-Path $env:MAVEN_HOME 'bin\mvn.cmd'
        if (Test-Path $cand) { return $cand }
    }
    $ideaCandidates = @(
        'D:\JAVA\IDEA\IntelliJ IDEA 2026.1\plugins\maven\lib\maven3\bin\mvn.cmd',
        'C:\Program Files\JetBrains\IntelliJ IDEA\plugins\maven\lib\maven3\bin\mvn.cmd'
    )
    foreach ($c in $ideaCandidates) {
        if (Test-Path $c) { return $c }
    }
    return $null
}

if (-not (Test-Path $classes)) {
    $mvn = Find-Maven
    if (-not $mvn) {
        throw "未找到 $classes 且未能定位 Maven，请先执行 mvn compile 或配置 PATH/MAVEN_HOME。"
    }
    Push-Location $PSScriptRoot
    try {
        & $mvn -o -B compile
        if ($LASTEXITCODE -ne 0) { & $mvn -B compile }
        if ($LASTEXITCODE -ne 0) { throw 'Maven 编译失败。' }
    } finally {
        Pop-Location
    }
}

$needCp = (-not (Test-Path $cpFile)) -or ((Get-Item $pom).LastWriteTimeUtc -gt (Get-Item $cpFile).LastWriteTimeUtc)
if ($needCp) {
    $mvn = Find-Maven
    if (-not $mvn) {
        throw '未找到 Maven（请加入 PATH 或设置 MAVEN_HOME），无法生成 target\cp.txt。'
    }
    Write-Host '正在生成运行时 classpath 缓存 (target\cp.txt)...'
    Push-Location $PSScriptRoot
    try {
        & $mvn -o -B dependency:build-classpath -DincludeScope=runtime "-Dmdep.outputFile=$cpFile"
        if ($LASTEXITCODE -ne 0) {
            & $mvn -B dependency:build-classpath -DincludeScope=runtime "-Dmdep.outputFile=$cpFile"
        }
        if ($LASTEXITCODE -ne 0 -or -not (Test-Path $cpFile)) {
            throw '生成 target\cp.txt 失败。'
        }
    } finally {
        Pop-Location
    }
}

$deps = (Get-Content -Raw -LiteralPath $cpFile).Trim()
$classpath = if ($deps) { "$classes;$deps" } else { $classes }
$count = ($classpath -split ';').Count
Write-Host ("classpath 条目数：{0}" -f $count)
& java -cp $classpath com.planet.evolution.PlanetEvolutionApplication
exit $LASTEXITCODE
