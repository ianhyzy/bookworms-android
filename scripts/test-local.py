#!/usr/bin/env python3
"""Run repeatable Android TV checks on disposable, explicitly targeted emulators."""
from __future__ import annotations

import argparse
import contextlib
try:
    import fcntl
except ImportError:
    fcntl = None
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shlex
import shutil
import signal
import socket
import subprocess
import sys
import time
import uuid

from local_test_report import write_reports
from local_test_validation import ValidationError, discover_tests, validate_captures, validate_junit
from private_fixture import PrivateFixtureError, load_private_fixture

ROOT = Path(__file__).resolve().parent.parent


class Blocked(RuntimeError):
    """A required tool or runtime is unavailable; this is not a passing test."""


def now():
    return dt.datetime.now(dt.timezone.utc).isoformat(timespec="seconds")


def source_identity(root=ROOT):
    paths = subprocess.check_output(
        ["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z"], cwd=root
    ).split(b"\0")
    digest = hashlib.sha256()
    for name in sorted(set(filter(None, paths))):
        path = root / os.fsdecode(name)
        digest.update(name + b"\0")
        digest.update(path.read_bytes() if path.is_file() else b"<deleted>")
        digest.update(b"\0")
    return {
        "commit": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
        "fingerprint": digest.hexdigest(),
        "dirty": bool(subprocess.check_output(["git", "status", "--porcelain"], cwd=root)),
    }


def validate_matrix(config, abi, ui):
    if not isinstance(config, dict) or type(config.get("schemaVersion")) is not int or config["schemaVersion"] != 1:
        raise Blocked("Unsupported runtime matrix schema")
    runtimes = config.get("runtimes")
    if not isinstance(runtimes, list) or not runtimes:
        raise Blocked("The runtime matrix must not be empty")
    result, identifiers = [], set()
    for original in runtimes:
        if not isinstance(original, dict):
            raise Blocked("Invalid runtime entry")
        runtime = dict(original)
        key = runtime.get("id")
        if not isinstance(key, str) or not re.fullmatch(r"[a-z0-9_-]+", key) or key in identifiers:
            raise Blocked("Runtime IDs must be unique safe filenames")
        identifiers.add(key)
        for field in ("api", "width", "height", "density", "pageSize"):
            if type(runtime.get(field)) is not int or runtime[field] <= 0:
                raise Blocked(f"Invalid runtime {field}: {key}")
        if (runtime["width"], runtime["height"]) not in {(1920, 1080), (3840, 2160)}:
            raise Blocked("The runtime must use a supported landscape TV resolution")
        if runtime["api"] < 31 or runtime["pageSize"] not in (4096, 16384):
            raise Blocked("Invalid TV API or memory page size")
        image = runtime.get("image")
        if not isinstance(image, str) or not re.fullmatch(r"system-images;android-[0-9]+;[a-z0-9_-]+;\{abi\}", image):
            raise Blocked("Invalid TV system image package")
        if f";android-{runtime['api']};" not in image:
            raise Blocked("Image package and requested API disagree")
        runtime_abi = abi
        if abi == "x86_64" and runtime["api"] == 31:
            runtime_abi = "x86"
        runtime.update(abi=runtime_abi, image=image.format(abi=runtime_abi), status="pending", screenshots=[])
        runtime["label"] = str(runtime.get("label", key))
        runtime["resolution"] = f"{runtime['width']}×{runtime['height']}"
        result.append(runtime)
    return result[:1] if ui else result


def combined_exit_code(current, new):
    return 1 if 1 in (current, new) else max(current, new)


def available_port_pair():
    for port in range(5580, 5682, 2):
        try:
            with socket.socket() as console, socket.socket() as adb:
                console.bind(("127.0.0.1", port))
                adb.bind(("127.0.0.1", port + 1))
                return port
        except OSError:
            continue
    raise Blocked("No free emulator port pair. Close an unused emulator and retry.")


GOOGLE_TV_LAUNCHER = "com.google.android.apps.tv.launcherx"


def stop_process(process):
    """Only terminate the process group that this runner created."""
    if process.poll() is None:
        if sys.platform == "win32":
            subprocess.run(["taskkill", "/F", "/T", "/PID", str(process.pid)],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            try:
                process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                pass
        else:
            os.killpg(process.pid, signal.SIGTERM)
            try:
                process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                os.killpg(process.pid, signal.SIGKILL)
                process.wait(timeout=10)


def win_extended_path(path):
    if sys.platform == "win32":
        resolved = str(Path(path).resolve())
        if not resolved.startswith("\\\\?\\"):
            return Path("\\\\?\\" + resolved)
    return Path(path)


def safe_copytree(src, dst, **kwargs):
    shutil.copytree(win_extended_path(src), win_extended_path(dst), **kwargs)


def remove_generated(path):
    # Callers only pass fixed build-result paths or this run's disposable AVD directory.
    if not path.exists():
        return
    target = win_extended_path(path)
    for attempt in range(10):
        try:
            shutil.rmtree(target)
            return
        except OSError:
            if attempt == 9:
                raise
            time.sleep(0.5)


class Run:
    def __init__(self, args):
        self.args = args
        self.private = bool(getattr(args, "private", False))
        self.private_fixture = None
        if self.private:
            os.umask(0o077)
        self.run_id = dt.datetime.now().strftime("%Y%m%d-%H%M%S-") + uuid.uuid4().hex[:8]
        self.output = ROOT / ".local/test-runs" / self.run_id
        self.output.mkdir(parents=True)
        (self.output / "logs").mkdir()
        self.env = dict(os.environ)
        if "ANDROID_HOME" not in os.environ:
            local_props = ROOT / "local.properties"
            if local_props.is_file():
                for line in local_props.read_text(encoding="utf-8").splitlines():
                    if line.startswith("sdk.dir="):
                        sdk_val = line.split("=", 1)[1].strip().replace(r"\:", ":")
                        self.env["ANDROID_HOME"] = sdk_val
                        break
        self.env.setdefault("ANDROID_HOME", str(ROOT / ".local/sdk"))
        self.env.setdefault("GRADLE_USER_HOME", str(ROOT / ".local/gradle"))
        studio_java = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home")
        if studio_java.exists():
            self.env.setdefault("JAVA_HOME", str(studio_java))
        if sys.platform == "win32":
            win_studio_jbr = Path("C:/Program Files/Android/Android Studio/jbr")
            if win_studio_jbr.exists():
                self.env.setdefault("JAVA_HOME", str(win_studio_jbr))
            temurin = Path("C:/Program Files/Eclipse Adoptium/jdk-17.0.20.101-hotspot")
            if temurin.exists():
                self.env.setdefault("JAVA_HOME", str(temurin))
        if self.env.get("JAVA_HOME"):
            path_sep = ";" if sys.platform == "win32" else ":"
            self.env["PATH"] = str(Path(self.env["JAVA_HOME"]) / "bin") + path_sep + self.env["PATH"]
        # Target the local ADB server and our serial, never an inherited physical-TV target.
        for key in ("ANDROID_SERIAL", "ADB_SERVER_SOCKET", "ANDROID_ADB_SERVER_ADDRESS"):
            self.env.pop(key, None)
        self.env["ANDROID_ADB_SERVER_PORT"] = "5037"
        self.sdk = Path(self.env["ANDROID_HOME"]).resolve()
        def find_tool(relative):
            for suffix in ("", ".exe", ".bat", ".cmd"):
                target = self.sdk / f"{relative}{suffix}"
                if target.is_file():
                    return str(target)
            return str(self.sdk / relative)
        self.adb = find_tool("platform-tools/adb")
        self.emulator = find_tool("emulator/emulator")
        self.avdmanager = find_tool("cmdline-tools/latest/bin/avdmanager")
        self.avd_home = self.output / "avds"
        self.avd_home.mkdir()
        self.env["ANDROID_AVD_HOME"] = str(self.avd_home)
        self.report = {
            "schemaVersion": 1, "runId": self.run_id, "mode": "ui" if args.ui else "full",
            "status": "running", "startedAt": now(), "finishedAt": None,
            "source": source_identity(), "steps": [], "runtimes": [], "errors": [],
            "visualReview": "pending", "physicalDevice": "not run",
            "dataset": "private" if self.private else "fictional",
        }
        self.save()

    def save(self):
        temporary = self.output / "report.json.tmp"
        temporary.write_text(json.dumps(self.report, indent=2) + "\n", encoding="utf-8")
        temporary.replace(self.output / "report.json")
        write_reports(self.report, self.output)

    def command(self, command, log, timeout=120, env=None, input_text=None):
        path = self.output / log
        path.parent.mkdir(parents=True, exist_ok=True)
        cmd = list(map(str, command))
        if sys.platform == "win32":
            if cmd[0] == "./gradlew":
                cmd[0] = str(ROOT / "gradlew.bat")
            if cmd[0].lower().endswith(".bat") or cmd[0].lower().endswith(".cmd"):
                cmd = ["cmd.exe", "/c", *cmd]
        with path.open("a", encoding="utf-8") as stream:
            stream.write("$ " + shlex.join(cmd) + "\n")
            stream.flush()
            process = subprocess.Popen(
                cmd, cwd=ROOT, env=env or self.env,
                stdin=subprocess.PIPE if input_text is not None else subprocess.DEVNULL,
                stdout=stream, stderr=subprocess.STDOUT, text=True, start_new_session=True,
            )
            try:
                process.communicate(input=input_text, timeout=timeout)
            except BaseException:
                stop_process(process)
                raise
        if process.returncode:
            raise RuntimeError(f"Command exited {process.returncode}; see {log}")

    def adb_text(self, serial, *arguments, timeout=15):
        return subprocess.check_output(
            [self.adb, "-s", serial, *arguments], env=self.env, text=True,
            stderr=subprocess.DEVNULL, timeout=timeout,
        ).strip()

    @contextlib.contextmanager
    def step(self, name, log):
        (self.output / log).parent.mkdir(parents=True, exist_ok=True)
        (self.output / log).touch(exist_ok=True)
        item = {"name": name, "status": "running", "log": log}
        self.report["steps"].append(item)
        self.save()
        print(f"[{self.run_id}] {name}", flush=True)
        started = time.monotonic()
        try:
            yield item
            item["status"] = "passed"
        except BaseException as error:
            item["status"] = "blocked" if isinstance(error, Blocked) else "failed"
            item["detail"] = str(error) or type(error).__name__
            raise
        finally:
            item["seconds"] = round(time.monotonic() - started, 2)
            self.save()

    def preflight(self):
        if self.private:
            storage = ROOT / ".local/private-hardcover"
            pointer = storage / "current.txt"
            try:
                if pointer.is_symlink():
                    raise PrivateFixtureError("Private fixture pointer must not be a symbolic link")
                name = pointer.read_text(encoding="utf-8").strip()
                if not re.fullmatch(r"snapshot-[A-Za-z0-9_-]+", name):
                    raise PrivateFixtureError("Invalid private snapshot pointer")
                original = storage / name
                summary = load_private_fixture(original, ROOT)
                destination = storage / ("run-" + self.run_id)
                destination.mkdir(mode=0o700)
                self.private_fixture = destination  # Cleanup only a directory reserved by this run.
                safe_copytree(original, self.private_fixture, dirs_exist_ok=True)
                copied = load_private_fixture(self.private_fixture, ROOT)
                if copied != summary:
                    raise PrivateFixtureError("Private snapshot changed while copying")
                self.report["privateFixture"] = copied
            except (OSError, PrivateFixtureError) as error:
                raise Blocked("Prepare the private snapshot first with scripts/prepare-private-hardcover.sh. " + str(error)) from None
        abi = {"arm64": "arm64-v8a", "aarch64": "arm64-v8a", "x86_64": "x86_64", "AMD64": "x86_64"}.get(platform.machine())
        if not abi:
            raise Blocked(f"Unsupported emulator host architecture: {platform.machine()}")
        config = json.loads((ROOT / "TestPlans/runtime-matrix.json").read_text(encoding="utf-8"))
        runtimes = validate_matrix(config, abi, self.args.ui)
        for tool in (self.adb, self.emulator, self.avdmanager):
            if not Path(tool).is_file():
                raise Blocked(f"Missing {tool}. Install Android SDK command-line tools, platform-tools and emulator; see docs/TESTING.md.")
        for runtime in runtimes:
            image = self.sdk.joinpath(*runtime["image"].split(";"))
            if not (image / "package.xml").is_file():
                raise Blocked(f"Missing {runtime['image']}. Install with sdkmanager {shlex.quote(runtime['image'])}; no runtime substitution is permitted.")
            runtime["resolution"] = f"{runtime['width']}×{runtime['height']}"
            runtime["status"] = "pending"
            runtime["screenshots"] = []
        self.report["runtimes"] = runtimes
        self.save()
        return runtimes

    def verify_private_fixture(self):
        if self.private:
            if self.private_fixture is None or load_private_fixture(self.private_fixture, ROOT) != self.report.get("privateFixture"):
                raise PrivateFixtureError("Private snapshot changed after validation")

    def check_host(self):
        with self.step("Test the local runner", "logs/runner-tests.log"):
            self.command([sys.executable, "-m", "unittest", "discover", "-s", "scripts", "-p", "test_local*.py"], "logs/runner-tests.log")
        tasks = [":app:assembleDebug", ":app:assembleDebugAndroidTest"]
        results = ROOT / "app/build/test-results/testDebugUnitTest"
        if not self.args.ui:
            remove_generated(results)
            tasks = [":app:lint", ":app:testDebugUnitTest", "--rerun"] + tasks
        with self.step("Build UI tests" if self.args.ui else "Lint, JVM tests, and debug build", "logs/build.log") as step:
            try:
                self.command(["./gradlew", "--console=plain", *tasks], "logs/build.log", timeout=1200)
            finally:
                if not self.args.ui and results.exists():
                    safe_copytree(results, self.output / "jvm-results")
                    html_report = ROOT / "app/build/reports/tests/testDebugUnitTest"
                    if html_report.exists():
                        safe_copytree(html_report, self.output / "jvm-report")
            if not self.args.ui:
                step["tests"] = validate_junit(self.output / "jvm-results", discover_tests(ROOT / "app/src/test"))
                for name in ("lint-results-debug.html", "lint-results-debug.xml", "lint-results-release.html", "lint-results-release.xml"):
                    path = ROOT / "app/build/reports" / name
                    if path.exists():
                        shutil.copy2(path, self.output / name)

    def verify_owned(self, serial, avd_name, runtime):
        name_lines = self.adb_text(serial, "emu", "avd", "name").splitlines()
        actual_name = name_lines[0] if name_lines else ""
        props = {key: self.adb_text(serial, "shell", "getprop", key) for key in (
            "ro.kernel.qemu", "ro.build.characteristics", "ro.build.version.sdk", "ro.product.cpu.abi")}
        television = self.adb_text(serial, "shell", "pm", "has-feature", "android.software.leanback") == "true"
        if actual_name != avd_name or props["ro.kernel.qemu"] != "1" or not television:
            raise Blocked(f"Device identity check failed ({actual_name!r}, {props}); refusing to run fixture tests on an unowned device")
        if props["ro.build.version.sdk"] != str(runtime["api"]) or props["ro.product.cpu.abi"] != runtime["abi"]:
            raise Blocked(f"Emulator API or ABI does not match the requested runtime: {props}")
        try:
            page_size = int(self.adb_text(serial, "shell", "getconf", "PAGE_SIZE"))
        except ValueError as error:
            raise Blocked("Could not verify emulator page size") from error
        resolution = self.adb_text(serial, "shell", "wm", "size")
        expected_size = f"{runtime['width']}x{runtime['height']}"
        size_lines = resolution.splitlines()
        if page_size != runtime["pageSize"] or not size_lines or size_lines[-1].split(": ")[-1] != expected_size:
            raise Blocked(f"Runtime page size/display mismatch: {page_size}, {resolution}")
        return props

    def run_runtime(self, runtime):
        key = runtime["id"]
        runtime["status"] = "running"
        avd_name = f"bookworms-test-{key}-{self.run_id}"
        avd_path = self.avd_home / f"{avd_name}.avd"
        serial = f"emulator-{available_port_pair()}"
        environment = self.env | {"ANDROID_SERIAL": serial}
        process = None
        owned = False
        try:
            with self.step(f"Start {runtime['label']}", f"logs/{key}-setup.log"):
                self.command([
                    self.avdmanager, "create", "avd", "--name", avd_name, "--package", runtime["image"],
                    "--device", "tv_1080p", "--path", avd_path,
                ], f"logs/{key}-setup.log", input_text="no\n")
                with (avd_path / "config.ini").open("a") as config:
                    config.write(f"\nhw.lcd.width={runtime['width']}\nhw.lcd.height={runtime['height']}\nhw.lcd.density={runtime['density']}\nhw.ramSize=2048\nhw.cpu.ncore=4\nhw.keyboard=no\ndisk.dataPartition.size=2048M\n")
                command = [self.emulator, "-avd", avd_name, "-port", serial.split("-")[1], "-no-audio", "-no-boot-anim", "-gpu", "swiftshader_indirect", "-no-snapshot-load", "-no-snapshot-save"]
                if not self.args.show_emulator:
                    command.append("-no-window")
                with (self.output / f"logs/{key}-emulator.log").open("w") as log:
                    process = subprocess.Popen(command, env=environment, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
                deadline = time.monotonic() + 240
                while time.monotonic() < deadline:
                    if process.poll() is not None:
                        raise Blocked(f"Emulator exited during boot; see logs/{key}-emulator.log")
                    try:
                        if self.adb_text(serial, "shell", "getprop", "sys.boot_completed", timeout=5) == "1":
                            break
                    except (subprocess.SubprocessError, OSError):
                        pass
                    time.sleep(2)
                else:
                    raise Blocked(f"Emulator boot timed out; see logs/{key}-emulator.log")
                runtime["deviceProperties"] = self.verify_owned(serial, avd_name, runtime)
                owned = True
                for namespace, setting, value in [
                    ("global", "device_provisioned", "1"), ("secure", "user_setup_complete", "1"),
                    ("system", "screen_off_timeout", "1800000"),
                ]:
                    self.adb_text(serial, "shell", "settings", "put", namespace, setting, value)
                # Google TV's launcher still offers "Set up Google TV" on an unsigned device and can
                # open that prompt over a test, taking its remote keys. Instrumentation never needs
                # the home screen, so turn the launcher off on this run's own disposable emulator.
                if "package:" + GOOGLE_TV_LAUNCHER in self.adb_text(serial, "shell", "pm", "list", "packages", GOOGLE_TV_LAUNCHER).splitlines():
                    self.adb_text(serial, "shell", "pm", "disable-user", "--user", "0", GOOGLE_TV_LAUNCHER)
                self.adb_text(serial, "shell", "input", "keyevent", "KEYCODE_WAKEUP")
                self.adb_text(serial, "shell", "wm", "dismiss-keyguard")
            test_results = ROOT / "app/build/outputs/androidTest-results/connected/debug"
            remove_generated(test_results)
            command = ["./gradlew", "--console=plain", ":app:connectedDebugAndroidTest", "--rerun",
                       "-Pandroid.testInstrumentationRunnerArguments.captureUiReview=true",
                       f"-Pandroid.testInstrumentationRunnerArguments.uiReviewRunId={self.run_id}"]
            expected = discover_tests(ROOT / "app/src/androidTest")
            if self.args.ui:
                command.append("-Pandroid.testInstrumentationRunnerArguments.package=gay.ian.bookworms.ui")
                expected = {name for name in expected if name.startswith("gay.ian.bookworms.ui.")}
            with self.step(f"Test {runtime['label']}", f"logs/{key}-tests.log") as step:
                owned = False
                self.verify_owned(serial, avd_name, runtime)
                owned = True
                if self.private:
                    self.verify_private_fixture()
                    self.adb_text(serial, "shell", "mkdir", "-p", "/sdcard/bookworms-private-fixture")
                    self.command([self.adb, "-s", serial, "push", self.private_fixture,
                                  f"/sdcard/bookworms-private-fixture/{self.run_id}"], f"logs/{key}-tests.log")
                    command.append(f"-Pandroid.testInstrumentationRunnerArguments.privateFixtureRunId={self.run_id}")
                capture_error = None
                command_error = None
                try:
                    self.command(command, f"logs/{key}-tests.log", env=environment, timeout=900)
                except (RuntimeError, OSError, subprocess.SubprocessError) as error:
                    command_error = error
                finally:
                    if test_results.exists():
                        safe_copytree(test_results, self.output / key / "test-results", dirs_exist_ok=True)
                        runtime.setdefault("artifacts", []).append({"file": f"{key}/test-results/", "label": "JUnit results and per-test logs"})
                    html_report = ROOT / "app/build/reports/androidTests/connected/debug"
                    if (html_report / "index.html").exists():
                        safe_copytree(html_report, self.output / key / "android-test-report", dirs_exist_ok=True)
                        runtime.setdefault("artifacts", []).append({"file": f"{key}/android-test-report/index.html", "label": "Android test report"})
                    # A failed test must not discard a fresh, completed screenshot gallery.
                    try:
                        captures = self.output / key / "screenshots"
                        self.command([self.adb, "-s", serial, "pull", f"/sdcard/bookworms-ui-review/{self.run_id}/api-{runtime['api']}", captures], f"logs/{key}-tests.log")
                        names = json.loads((ROOT / "scripts" / ("private-review-captures.json" if self.private else "ui-review-captures.json")).read_text(encoding="utf-8"))
                        entries = validate_captures(captures, self.run_id, runtime["api"], names)
                        for entry in entries:
                            if (entry["width"], entry["height"]) != (runtime["width"], runtime["height"]):
                                raise ValidationError("Screenshot dimensions do not match the configured runtime")
                            entry["file"] = f"{key}/screenshots/{entry['file']}"
                        runtime["screenshots"] = entries
                    except (RuntimeError, OSError, subprocess.SubprocessError) as error:
                        capture_error = error
                count = validate_junit(self.output / key / "test-results", expected, serial)
                runtime["tests"] = step["tests"] = count
                if command_error:
                    raise command_error
                if capture_error:
                    raise capture_error
            runtime["status"] = "passed"
        except BaseException as error:
            runtime["status"] = "blocked" if isinstance(error, Blocked) else "failed"
            # Private-mode artifacts may contain account data; every output remains under ignored .local.
            if owned and process and process.poll() is None:
                for args, name in [(["logcat", "-d", "-t", "1000"], "logcat.txt"), (["exec-out", "screencap", "-p"], "failure-screen.png")]:
                    try:
                        evidence = self.output / key / name
                        evidence.parent.mkdir(parents=True, exist_ok=True)
                        with evidence.open("wb") as stream:
                            subprocess.run([self.adb, "-s", serial, *args], env=self.env, stdout=stream, stderr=subprocess.DEVNULL, timeout=15, check=True)
                        runtime.setdefault("artifacts", []).append({"file": f"{key}/{name}", "label": name})
                    except (OSError, subprocess.SubprocessError):
                        pass
            raise
        finally:
            with self.step(f"Stop disposable {key} emulator", f"logs/{key}-cleanup.log"):
                if process:
                    stop_process(process)
                remove_generated(avd_path)
                (self.avd_home / f"{avd_name}.ini").unlink(missing_ok=True)

    def execute(self):
        exit_code = 0
        try:
            with self.step("Check required tools and TV images", "logs/preflight.log"):
                runtimes = self.preflight()
            self.check_host()
            for runtime in runtimes:
                try:
                    self.run_runtime(runtime)
                except (RuntimeError, ValidationError, OSError, subprocess.SubprocessError) as error:
                    self.report["errors"].append(str(error))
                    exit_code = combined_exit_code(exit_code, 2 if isinstance(error, Blocked) else 1)
            if source_identity() != self.report["source"]:
                raise RuntimeError("Source files changed during this run. Results are retained, but rerun to verify one consistent source state.")
            self.report["status"] = "passed" if not exit_code else ("blocked" if exit_code == 2 else "failed")
        except BaseException as error:
            exit_code = 2 if isinstance(error, Blocked) else 1
            self.report["status"] = "blocked" if exit_code == 2 else "failed"
            self.report["errors"].append(str(error) or type(error).__name__)
        finally:
            if self.private_fixture:
                try:
                    remove_generated(self.private_fixture)
                except OSError:
                    exit_code = 1
                    self.report["status"] = "failed"
                    self.report["errors"].append("Could not remove this run's temporary private fixture copy")
            self.report["finishedAt"] = now()
            self.save()
            (self.output.parent / "latest.txt").write_text(str(self.output) + "\n", encoding="utf-8")
            print(f"\n{self.report['status'].upper()}: {self.output / 'report.html'}", flush=True)
            for error in self.report["errors"]:
                print(error, file=sys.stderr)
            if self.args.open:
                import webbrowser
                webbrowser.open((self.output / "report.html").as_uri())
        return exit_code


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ui", action="store_true", help="Fast UI iteration: API 31 remote/UI tests and screenshots; skip lint, JVM and API 36")
    parser.add_argument("--private", action="store_true", help="Use the prepared private Hardcover snapshot for UI screenshots, without credentials or network")
    parser.add_argument("--show-emulator", action="store_true", help="Show the disposable emulator while tests run")
    parser.add_argument("--open", action="store_true", help="Open the completed HTML report in your default browser")
    args = parser.parse_args()
    signal.signal(signal.SIGTERM, lambda *_: (_ for _ in ()).throw(KeyboardInterrupt("Interrupted by SIGTERM")))
    results = ROOT / ".local/test-runs"
    results.mkdir(parents=True, exist_ok=True)
    with (results / ".lock").open("w") as lock:
        try:
            if fcntl:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            else:
                import msvcrt
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
        except (BlockingIOError, OSError):
            print("Another local suite is running. Wait for it to finish; no devices were changed.", file=sys.stderr)
            return 2
        return Run(args).execute()


if __name__ == "__main__":
    sys.exit(main())
