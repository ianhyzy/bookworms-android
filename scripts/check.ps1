# Run lint, JVM tests, and debug APK build on Windows
$ErrorActionPreference = "Stop"
$BookwormsRoot = Resolve-Path "$PSScriptRoot\.."
python "$PSScriptRoot\android_env.py" "$BookwormsRoot\gradlew.bat" lint testDebugUnitTest assembleDebug $args
exit $LASTEXITCODE
