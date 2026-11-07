# Run lint, JVM tests, and debug APK build on Windows
$ErrorActionPreference = "Stop"
$BookwormsRoot = Resolve-Path "$PSScriptRoot\.."
Set-Location $BookwormsRoot

if (-not $env:JAVA_HOME -and (Test-Path 'C:\Program Files\Eclipse Adoptium\jdk-17.0.20.101-hotspot')) {
    $env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-17.0.20.101-hotspot'
}

& "$BookwormsRoot\gradlew.bat" lint testDebugUnitTest assembleDebug $args
