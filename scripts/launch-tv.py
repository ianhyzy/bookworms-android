#!/usr/bin/env python3
"""Launch Bookworms on a visible Android TV emulator for interactive test driving."""

import os
import sys
import time
import shlex
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

def find_sdk():
    candidates = []
    if "ANDROID_HOME" in os.environ:
        candidates.append(Path(os.environ["ANDROID_HOME"]))
    local_props = ROOT / "local.properties"
    if local_props.is_file():
        for line in local_props.read_text(encoding="utf-8").splitlines():
            if line.startswith("sdk.dir="):
                candidates.append(Path(line.split("=", 1)[1].strip().replace(r"\:", ":")))
    candidates.extend([
        Path.home() / "AppData/Local/Android/Sdk",
        Path.home() / "Library/Android/sdk",
        ROOT / ".local/sdk",
    ])
    for candidate in candidates:
        if candidate.is_dir():
            return candidate.resolve()
    sys.exit("Could not locate Android SDK.")

def find_tool(sdk: Path, relative: str):
    for suffix in ("", ".exe", ".bat", ".cmd"):
        target = sdk / f"{relative}{suffix}"
        if target.is_file():
            return str(target)
    return str(sdk / relative)

def run_cmd(cmd, input_text=None):
    if sys.platform == "win32" and (cmd[0].lower().endswith(".bat") or cmd[0].lower().endswith(".cmd")):
        cmd = ["cmd.exe", "/c", *cmd]
    return subprocess.run(
        cmd, input=input_text, text=True, capture_output=True, check=True
    )

def main():
    sdk = find_sdk()
    adb = find_tool(sdk, "platform-tools/adb")
    emulator = find_tool(sdk, "emulator/emulator")
    avdmanager = find_tool(sdk, "cmdline-tools/latest/bin/avdmanager")
    
    env = dict(os.environ)
    env["ANDROID_HOME"] = str(sdk)
    
    # Check Java Home
    if "JAVA_HOME" not in env:
        for candidate_jdk in [
            Path("C:/Program Files/Android/Android Studio/jbr"),
            Path("C:/Program Files/Eclipse Adoptium/jdk-17.0.20.101-hotspot"),
        ]:
            if candidate_jdk.is_dir():
                env["JAVA_HOME"] = str(candidate_jdk)
                break
        if "JAVA_HOME" not in env and sys.platform == "darwin":
            mac_jbr = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home")
            if mac_jbr.is_dir():
                env["JAVA_HOME"] = str(mac_jbr)

    print("Locating Android tools...")
    print(f"  SDK: {sdk}")
    print(f"  ADB: {adb}")
    print(f"  Emulator: {emulator}")

    # 1. Check / create AVD
    avd_name = "Bookworms_TV"
    avd_dir = Path.home() / f".android/avd/{avd_name}.avd"
    
    list_avds = subprocess.run([emulator, "-list-avds"], capture_output=True, text=True).stdout
    if avd_name not in list_avds.splitlines():
        print(f"Creating Android TV AVD '{avd_name}'...")
        image = "system-images;android-31;android-tv;x86"
        run_cmd([avdmanager, "create", "avd", "--name", avd_name, "--package", image, "--device", "tv_1080p", "--force"], input_text="no\n")
        
        # Configure config.ini for 1080p and physical keyboard
        config_path = avd_dir / "config.ini"
        if config_path.is_file():
            with config_path.open("a", encoding="utf-8") as f:
                f.write("\nhw.lcd.width=1920\nhw.lcd.height=1080\nhw.lcd.density=320\nhw.ramSize=2048\nhw.cpu.ncore=4\nhw.keyboard=yes\ndisk.dataPartition.size=2048M\n")
        print(f"AVD '{avd_name}' created successfully.")
    else:
        print(f"AVD '{avd_name}' already exists.")

    # 2. Check if emulator is already running
    devices_out = subprocess.run([adb, "devices"], capture_output=True, text=True).stdout
    running_serial = None
    for line in devices_out.splitlines()[1:]:
        parts = line.strip().split()
        if len(parts) >= 2 and parts[1] == "device" and parts[0].startswith("emulator-"):
            running_serial = parts[0]
            break

    if not running_serial:
        print("Launching Android TV emulator in visible window...")
        # Note: Do NOT use -no-window so the GUI window is displayed!
        emu_cmd = [
            emulator, "-avd", avd_name,
            "-gpu", "auto",
            "-no-boot-anim",
        ]
        # Explicitly launch on the interactive desktop so the window is visible on the user's monitor
        startupinfo = None
        if sys.platform == "win32":
            startupinfo = subprocess.STARTUPINFO()
            startupinfo.lpDesktop = r"WinSta0\Default"

        emu_proc = subprocess.Popen(emu_cmd, env=env, startupinfo=startupinfo)

        print("Waiting for emulator to connect to ADB...")
        deadline = time.time() + 180
        while time.time() < deadline:
            dev_check = subprocess.run([adb, "devices"], capture_output=True, text=True).stdout
            for line in dev_check.splitlines()[1:]:
                parts = line.strip().split()
                if len(parts) >= 2 and parts[0].startswith("emulator-"):
                    running_serial = parts[0]
                    break
            if running_serial:
                break
            time.sleep(2)

        if not running_serial:
            sys.exit("Timeout waiting for emulator to appear in ADB.")
    else:
        emu_proc = None

    print(f"Connected to emulator ({running_serial}). Waiting for system boot...")
    deadline = time.time() + 180
    while time.time() < deadline:
        res = subprocess.run([adb, "-s", running_serial, "shell", "getprop", "sys.boot_completed"], capture_output=True, text=True).stdout.strip()
        if res == "1":
            break
        time.sleep(2)

    print("Emulator booted! Dismissing keyguard and waking display...")
    subprocess.run([adb, "-s", running_serial, "shell", "settings", "put", "global", "device_provisioned", "1"])
    subprocess.run([adb, "-s", running_serial, "shell", "settings", "put", "secure", "user_setup_complete", "1"])
    subprocess.run([adb, "-s", running_serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP"])
    subprocess.run([adb, "-s", running_serial, "shell", "wm", "dismiss-keyguard"])

    # 3. Assemble and install debug APK
    apk = ROOT / "app/build/outputs/apk/debug/app-debug.apk"
    if not apk.is_file():
        print("Building debug APK...")
        gradlew = ROOT / ("gradlew.bat" if sys.platform == "win32" else "gradlew")
        run_cmd([str(gradlew), ":app:assembleDebug"])

    print(f"Installing {apk.name}...")
    subprocess.run([adb, "-s", running_serial, "install", "-r", str(apk)], check=True)

    # 4. Launch Bookworms MainActivity
    print("Starting Bookworms...")
    subprocess.run([adb, "-s", running_serial, "shell", "am", "start", "-n", "gay.ian.bookworms/.MainActivity"], check=True)

    print("\n" + "=" * 60)
    print("  Bookworms is now running in the visible TV emulator!")
    print("=" * 60)
    print("\nKeyboard Controls for Remote Navigation:")
    print("  • Arrow Keys (Up / Down / Left / Right) : D-Pad navigation")
    print("  • Enter / Return                        : Select / D-Pad Center")
    print("  • Escape or Backspace                   : Back button")
    print("  • Home key                              : Android TV Home")
    print("=" * 60 + "\n")

    if emu_proc:
        try:
            emu_proc.wait()
        except KeyboardInterrupt:
            emu_proc.terminate()
    else:
        while True:
            time.sleep(5)

if __name__ == "__main__":
    main()
