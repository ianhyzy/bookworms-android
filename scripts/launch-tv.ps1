# PowerShell wrapper to launch the interactive TV emulator
$env:ANDROID_HOME = "C:\Users\ianhy\AppData\Local\Android\Sdk"
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-17.0.20.101-hotspot"
python scripts\launch-tv.py
