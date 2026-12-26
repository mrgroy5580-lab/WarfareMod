# Запуск Gradle от имени JDK 17+ (ForgeGradle 7 не работает на Java 8/11).
# Ищет установленный JDK 17/21 в стандартных местах, выставляет JAVA_HOME
# только для этого запуска и вызывает gradlew.bat. Установленную Java 8 не трогает.
#
# Использование:
#   .\dev.ps1                 # runClient (по умолчанию)
#   .\dev.ps1 runClient
#   .\dev.ps1 build
#   .\dev.ps1 runServer

$ErrorActionPreference = 'Stop'

function Get-JavaMajor([string]$jdkHome) {
    if (-not $jdkHome) { return 0 }
    $exe = Join-Path $jdkHome 'bin\java.exe'
    if (-not (Test-Path $exe)) { return 0 }
    # Нужен именно JDK (с javac), голый JRE не подойдёт.
    if (-not (Test-Path (Join-Path $jdkHome 'bin\javac.exe'))) { return 0 }
    $first = (& $exe -version 2>&1 | Select-Object -First 1)
    if ($first -match '"(\d+)') { return [int]$Matches[1] }
    return 0
}

$task = 'runClient'
if ($args.Count -gt 0) { $task = $args[0] }

$candidates = @()
if ((Get-JavaMajor $env:JAVA_HOME) -ge 17) {
    $candidates += [pscustomobject]@{ Path = $env:JAVA_HOME; Major = (Get-JavaMajor $env:JAVA_HOME) }
}
$roots = @(
    "$env:ProgramFiles\Java",
    "$env:ProgramFiles\Eclipse Adoptium",
    "$env:ProgramFiles\Microsoft",
    "$env:ProgramFiles\Amazon Corretto",
    "$env:ProgramFiles\Zulu",
    "$env:ProgramFiles\BellSoft",
    "${env:ProgramFiles(x86)}\Java"
)
foreach ($root in $roots) {
    if (Test-Path $root) {
        foreach ($dir in Get-ChildItem $root -Directory -ErrorAction SilentlyContinue) {
            $major = Get-JavaMajor $dir.FullName
            if ($major -ge 17) {
                $candidates += [pscustomobject]@{ Path = $dir.FullName; Major = $major }
            }
        }
    }
}

# Предпочтение: JDK 17, затем 21, затем любая старшая.
$found = $null
foreach ($want in @(17, 21)) {
    $c = $candidates | Where-Object { $_.Major -eq $want } | Select-Object -First 1
    if ($c) { $found = $c.Path; break }
}
if (-not $found -and $candidates.Count -gt 0) {
    $found = ($candidates | Sort-Object Major -Descending | Select-Object -First 1).Path
}

if (-not $found) {
    Write-Host ''
    Write-Host 'JDK 17+ не найден. Gradle и ForgeGradle 7 требуют Java 17 или новее.' -ForegroundColor Red
    Write-Host 'Установите Adoptium Temurin 17 (это бесплатно) и запустите скрипт ещё раз:'
    Write-Host '  https://adoptium.net/temurin/releases/?version=17'
    Write-Host 'Старую Java 8 удалять не нужно - скрипт сам выберет JDK 17.'
    Write-Host ''
    exit 1
}

$env:JAVA_HOME = $found
$env:PATH = "$found\bin;$env:PATH"
Write-Host "JAVA_HOME = $found"
Write-Host "Задача Gradle: $task"
if (-not (Test-Path '.\gradlew.bat')) {
    Write-Host 'gradlew.bat не найден: wrapper генерируется локально один раз командой:' -ForegroundColor Yellow
    Write-Host '  gradle wrapper --gradle-version 8.8'
    exit 1
}
& '.\gradlew.bat' $task
exit $LASTEXITCODE
