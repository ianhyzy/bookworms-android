# Run repeatable Android TV checks on disposable, explicitly targeted emulators on Windows
$ErrorActionPreference = "Stop"
python "$PSScriptRoot\test-local.py" $args
exit $LASTEXITCODE
