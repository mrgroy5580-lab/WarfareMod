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
    # Wrapper в репозиторий не коммитится - генерируем его локально.
    # Важно: генерируем во ВРЕМЕННОЙ ПУСТОЙ папке, а не в папке проекта:
    # `gradle wrapper` в проекте сначала конфигурирует проект и тащит плагины
    # ForgeGradle/renamer, которым нужен уже Java 17 + свежий Gradle.
    Write-Host 'gradlew.bat не найден - генерирую wrapper 8.1.1 во временной папке...'
    if (-not (Get-Command gradle -ErrorAction SilentlyContinue)) {
        Write-Host 'Команда gradle не найдена в PATH. Установите Gradle 8.1.1+ (https://gradle.org/install/) или сгенерируйте wrapper вручную.' -ForegroundColor Red
        exit 1
    }
    $wrapTmp = Join-Path $env:TEMP ('warfare-wrapgen-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $wrapTmp | Out-Null
    Push-Location $wrapTmp
    & gradle wrapper --gradle-version 8.1.1 --distribution-type bin
    $genCode = $LASTEXITCODE
    Pop-Location
    if ($genCode -ne 0) {
        Write-Host "Генерация wrapper не удалась (код $genCode). Установленный Gradle должен запускаться на JVM 17+ (JAVA_HOME выше уже выставлен скриптом)." -ForegroundColor Red
        Remove-Item $wrapTmp -Recurse -Force -ErrorAction SilentlyContinue
        exit $genCode
    }
    Copy-Item (Join-Path $wrapTmp 'gradlew.bat') '.\gradlew.bat' -Force
    Copy-Item (Join-Path $wrapTmp 'gradlew') '.\gradlew' -Force -ErrorAction SilentlyContinue
    Copy-Item (Join-Path $wrapTmp 'gradle') '.\gradle' -Recurse -Force
    Remove-Item $wrapTmp -Recurse -Force -ErrorAction SilentlyContinue
    Write-Host 'Wrapper 8.1.1 сгенерирован и скопирован в проект.'
}
& '.\gradlew.bat' $task
exit $LASTEXITCODE
