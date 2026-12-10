"""Launch real dev clients and check death messages, the heart bar and HUD commands, and live config file edits.

Run: python tools/check_client_settings_runtime.py [module ...]

Per module, runClient opens a copy of the KnockdownQA world (made by tools/check_knockdown_runtime.py) as SettingsQA and
tools/ClientSettingsRuntimeProbe.java drives the game: lethal /damage, /kill and fall damage must each show one death
message; /firstaid hud and /firstaid sounds are typed through the client's command path and the heart bar is read back
from screenshots in normal, highlight_critical_path and hide mode; the armor tooltip modes are read from a real item
tooltip; and the client and server config files are edited on disk while the game runs.
Requires a JDK with java/javac/jar on PATH. Logs and results go to each module's build/, screenshots to its run
screenshots/. Both First Aid config files of the run directory are restored afterwards.
"""
from pathlib import Path
import json
import os
import shutil
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
MODULES = ("forge1.20.1", "fabric1.21.1", "neoforge1.21.1", "fabric26.2",
           "neoforge26.2", "fabric26.3", "neoforge26.3",
           "fabric26.4", "neoforge26.4")
SOURCE_WORLD, WORLD = "KnockdownQA", "SettingsQA"
CLIENT = r"devlaunchinjector.Main|net.neoforged.DevLaunch|forgeclientuserdev"
selected = [arg for arg in sys.argv[1:] if not arg.startswith("--")] or MODULES
if any(module not in MODULES for module in selected):
    raise SystemExit("Choose maintained modules: " + ", ".join(MODULES))

probe = ROOT / "neoforge26.3/build/settings-probe"
probe.mkdir(parents=True, exist_ok=True)
subprocess.run(["javac", "--release", "17", "-d", str(probe), str(ROOT / "tools/ClientSettingsRuntimeProbe.java")], check=True)
(probe / "MANIFEST.MF").write_text("Manifest-Version: 1.0\nAgent-Class: ClientSettingsRuntimeProbe\n\n", encoding="utf-8")
probe_jar = probe / "probe.jar"
subprocess.run(["jar", "cfm", str(probe_jar), str(probe / "MANIFEST.MF"), "-C", str(probe), "."], check=True)


def java_pids(module):
    env = dict(os.environ, FIRSTAID_PROBE_MODULE=module, FIRSTAID_PROBE_PATTERN=CLIENT)
    command = r"""
    @(Get-CimInstance Win32_Process -Filter "Name='java.exe'" |
      Where-Object { $_.CommandLine -and $_.CommandLine.Contains('\' + $env:FIRSTAID_PROBE_MODULE + '\') -and
                     ($_.CommandLine -match $env:FIRSTAID_PROBE_PATTERN) } |
      ForEach-Object { $_.ProcessId }) | ConvertTo-Json -Compress
    """
    output = subprocess.check_output(["powershell", "-NoProfile", "-Command", command], env=env, text=True).strip()
    value = json.loads(output) if output else []
    return value if isinstance(value, list) else [value]


def run_module(name):
    root = ROOT / name
    build = root / "build"
    build.mkdir(exist_ok=True)
    fabric = name.startswith("fabric")
    run_dir = root / ("run/client" if name.startswith("forge") else "run")
    config_dir = run_dir / ("config/firstaid" if fabric else "config")
    suffix = "json" if fabric else "toml"
    configs = [config_dir / f"firstaid-client.{suffix}", config_dir / f"firstaid-server.{suffix}"]
    source = run_dir / "saves" / SOURCE_WORLD
    if not source.exists():
        raise SystemExit(f"{name}: {source} is missing; run tools/check_knockdown_runtime.py {name} first")
    world = run_dir / "saves" / WORLD
    shutil.rmtree(world, ignore_errors=True)
    shutil.copytree(source, world, ignore=shutil.ignore_patterns("session.lock", "firstaid", "serverconfig"))
    saved = {config: config.read_bytes() if config.exists() else None for config in configs}
    result = build / "settings-runtime-result.txt"
    result.unlink(missing_ok=True)
    log_path = build / "settings-runtime-client.log"
    # Fabric Loom keeps its launch arguments with --args, so quick play opens the world; NeoForge and Forge replace
    # them, so the probe opens the world itself.
    command = ["cmd", "/c", r".\gradlew.bat", "runClient", "--console=plain"]
    if fabric:
        command.append(f"--args=--quickPlaySingleplayer {WORLD} --username {WORLD}")
    join = "" if fabric else "sp:" + WORLD
    env = {key: value for key, value in os.environ.items() if key.lower() != "nodefaultcurrentdirectoryinexepath"}
    if java_pids(name):
        raise SystemExit(f"{name}: a dev client is already running; close it first")
    before = set(java_pids(name))
    log = log_path.open("w", encoding="utf-8")
    process = subprocess.Popen(command, cwd=root, stdout=log, stderr=subprocess.STDOUT, env=env,
                               stdin=subprocess.DEVNULL, creationflags=subprocess.CREATE_NO_WINDOW)
    try:
        deadline = time.monotonic() + 600
        pid = None
        while time.monotonic() < deadline and pid is None:
            if process.poll() is not None:
                raise SystemExit(f"{name}: client exited during startup; see {log_path}")
            text = log_path.read_text(encoding="utf-8", errors="replace")
            if "Sound engine started" in text or "Sound engine initialized" in text:
                fresh = [p for p in java_pids(name) if p not in before]
                if len(fresh) == 1:
                    pid = fresh[0]
            time.sleep(1)
        if pid is None:
            raise SystemExit(f"{name}: client startup timed out; see {log_path}")
        options = "|".join((str(result), str(configs[0]), str(configs[1]), join))
        subprocess.run(["java", "-cp", str(probe), "ClientSettingsRuntimeProbe", str(pid), str(probe_jar), options], check=True)
        deadline = time.monotonic() + 900
        while not result.exists() and time.monotonic() < deadline:
            if process.poll() is not None and not result.exists():
                raise SystemExit(f"{name}: client exited before the probe finished; see {log_path}")
            time.sleep(0.5)
        if not result.exists():
            raise SystemExit(f"{name}: probe timed out")
        output = result.read_text(encoding="utf-8")
        try:
            process.wait(timeout=120)
        except subprocess.TimeoutExpired:
            pass
    finally:
        if process.poll() is None:
            subprocess.run(["taskkill", "/F", "/T", "/PID", str(process.pid)], capture_output=True)
        log.close()
        for config, data in saved.items():
            if data is None:
                config.unlink(missing_ok=True)
            else:
                config.write_bytes(data)
    client_log = log_path.read_text(encoding="utf-8", errors="replace")
    problems = [line for line in client_log.splitlines()
                if ("Exception" in line or "ERROR" in line) and "firstaid" in line.lower()]
    for line in output.splitlines():
        if line.startswith(("DATA", "FAIL")):
            print("  " + line, flush=True)
    if not output.startswith("PASS"):
        raise SystemExit(f"{name}:\n{output}")
    if problems:
        raise SystemExit(f"{name}: First Aid errors in the client log:\n" + "\n".join(problems[:20]))
    print(f"PASS {name}: {output.count(chr(10) + 'PASS')} client settings runtime checks", flush=True)


for module in selected:
    run_module(module)
