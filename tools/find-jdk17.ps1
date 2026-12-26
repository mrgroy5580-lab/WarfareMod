# Prints exactly one line telling gradlew.bat what to do with JAVA_HOME:
#   KEEP          - JAVA_HOME already points to JDK 17+, leave it alone
#   UNSET         - JAVA_HOME is stale (< 17) but `java` on PATH is 17+, clear JAVA_HOME
#   <path>        - full path of a JDK 17/21 found in a standard install location
# Used by gradlew.bat so that plain `.\gradlew runClient` also works when
# JAVA_HOME still points at an old Java 8 installation.
$ErrorActionPreference = 'SilentlyContinue'

function Get-JavaMajor([string]$jdkHome) {
    if (-not $jdkHome) { return 0 }
    $exe = Join-Path $jdkHome 'bin\java.exe'
    if (-not (Test-Path $exe)) { return 0 }
    if (-not (Test-Path (Join-Path $jdkHome 'bin\javac.exe'))) { return 0 }
    $first = (& $exe -version 2>&1 | Select-Object -First 1)
    if ($first -match '"(\d+)') { return [int]$Matches[1] }
    return 0
}

function Get-PathJavaMajor {
    if (-not (Get-Command java -ErrorAction SilentlyContinue)) { return 0 }
    $first = (& java -version 2>&1 | Select-Object -First 1)
    if ($first -match '"(\d+)') { return [int]$Matches[1] }
    return 0
}

if ((Get-JavaMajor $env:JAVA_HOME) -ge 17) {
    Write-Output 'KEEP'
    exit 0
}

$candidates = @()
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

foreach ($want in @(17, 21)) {
    $c = $candidates | Where-Object { $_.Major -eq $want } | Select-Object -First 1
    if ($c) { Write-Output $c.Path.Trim(); exit 0 }
}
if ($candidates.Count -gt 0) {
    Write-Output (($candidates | Sort-Object Major -Descending | Select-Object -First 1).Path.Trim())
    exit 0
}

if ((Get-PathJavaMajor) -ge 17) {
    Write-Output 'UNSET'
    exit 0
}

Write-Output 'KEEP'
