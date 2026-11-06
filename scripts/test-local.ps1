# Run repeatable Android TV checks on disposable, explicitly targeted emulators on Windows
$ErrorActionPreference = "Stop"
$BookwormsRoot = Resolve-Path "$PSScriptRoot\.."
Set-Location $BookwormsRoot

if (-not $env:JAVA_HOME) {
    if (Test-Path 'C:\Program Files\Eclipse Adoptium\jdk-17.0.20.101-hotspot') {
        $env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-17.0.20.101-hotspot'
    } elseif (Test-Path 'C:\Program Files\Android\Android Studio\jbr') {
        $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
    }
}

python "$BookwormsRoot\scripts\test-local.py" $args
