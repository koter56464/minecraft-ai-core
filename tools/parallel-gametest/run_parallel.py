#!/usr/bin/env python3
"""Parallel isolated Fabric Client GameTest runner for Minecraft AI Core.

Compiles `gametestClasses` once via Gradle, exports Fabric Loom's launch spec,
and spawns N fully isolated Minecraft Client GameTest JVMs in parallel
(isolated working directory, saves, config, logs, Baritone cache, flight journals,
java.io.tmpdir, filtered fabric.mod.json, and launch.cfg).
"""
from __future__ import annotations

import argparse
from contextlib import ExitStack
import ctypes
from ctypes import wintypes
from datetime import datetime
import json
import math
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time
from typing import Any


REPO_ROOT = Path(__file__).resolve().parents[2]
INIT_SCRIPT = Path(__file__).resolve().parent / "export-launch-spec.gradle"
DEFAULT_SPEC = REPO_ROOT / "fabric" / "build" / "tmp" / "client-gametest-spec.json"

# Approximate historical relative weights (seconds) for LPT bin-packing so heavy
# tests start first and avoid a single straggler worker.
DEFAULT_WEIGHTS: dict[str, float] = {
    "NaturalDiamondPickaxeGameTest": 1200.0,
    "AutonomyCapabilitiesGameTest": 180.0,
    "StationaryMiningGameTest": 105.0,
    "OakReturnGameTest": 95.0,
    "BuriedResourceReturnGameTest": 75.0,
    "DiamondPickaxeFurnaceGameTest": 70.0,
    "MiningPickupGameTest": 65.0,
    "FoodAcquisitionGameTest": 45.0,
    "SurvivalBlockersGameTest": 40.0,
    "UniversalGoalRecoveryGameTest": 35.0,
    "LateFoodRecoveryGameTest": 35.0,
    "NativeNavigationGameTest": 35.0,
    "StationaryOakGameTest": 30.0,
    "TerracePickupGameTest": 25.0,
    "GatherMergeGameTest": 25.0,
    "PickupReplacementGameTest": 25.0,
    "QuarryContactGameTest": 25.0,
    "MovingHuntSmoothnessGameTest": 25.0,
    "MeleeGameTest": 25.0,
    "CreeperEscapeGameTest": 25.0,
    "CraftingWorkstationGameTest": 25.0,
    "PreviewLifecycleGameTest": 25.0,
    "PickupHandoffGameTest": 20.0,
    "DelayedBreakGameTest": 20.0,
    "ChunkResidencyGameTest": 20.0,
    "HomeBoundaryGameTest": 20.0,
    "HumanControlGameTest": 20.0,
    "OpenScreenAutonomyGameTest": 20.0,
    "AiCoreGuiGameTest": 20.0,
}

# Windows memory/CPU sampling via kernel32 & psapi (stdlib ctypes, zero external deps).
class _PROCESS_MEMORY_COUNTERS(ctypes.Structure):
    _fields_ = [
        ("cb", wintypes.DWORD),
        ("PageFaultCount", wintypes.DWORD),
        ("PeakWorkingSetSize", ctypes.c_size_t),
        ("WorkingSetSize", ctypes.c_size_t),
        ("QuotaPeakPagedPoolUsage", ctypes.c_size_t),
        ("QuotaPagedPoolUsage", ctypes.c_size_t),
        ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t),
        ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
        ("PagefileUsage", ctypes.c_size_t),
        ("PeakPagefileUsage", ctypes.c_size_t),
    ]


class _FILETIME(ctypes.Structure):
    _fields_ = [("dwLowDateTime", wintypes.DWORD), ("dwHighDateTime", wintypes.DWORD)]


def _filetime_to_seconds(ft: _FILETIME) -> float:
    return ((ft.dwHighDateTime << 32) | ft.dwLowDateTime) / 1e7


def _sample_windows_process(pid: int) -> tuple[float | None, float | None]:
    """Return (working_set_mb, cpu_seconds) for a Windows PID, or (None, None)."""
    if os.name != "nt":
        return None, None
    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    PROCESS_VM_READ = 0x0010
    handle = ctypes.windll.kernel32.OpenProcess(
        PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_VM_READ, False, pid
    )
    if not handle:
        return None, None
    try:
        pmc = _PROCESS_MEMORY_COUNTERS()
        pmc.cb = ctypes.sizeof(pmc)
        mem_mb = None
        if ctypes.windll.psapi.GetProcessMemoryInfo(handle, ctypes.byref(pmc), pmc.cb):
            mem_mb = pmc.WorkingSetSize / (1024 * 1024)
        c_t, e_t, k_t, u_t = _FILETIME(), _FILETIME(), _FILETIME(), _FILETIME()
        cpu_s = None
        if ctypes.windll.kernel32.GetProcessTimes(
            handle, ctypes.byref(c_t), ctypes.byref(e_t), ctypes.byref(k_t), ctypes.byref(u_t)
        ):
            cpu_s = _filetime_to_seconds(k_t) + _filetime_to_seconds(u_t)
        return mem_mb, cpu_s
    finally:
        ctypes.windll.kernel32.CloseHandle(handle)


def _quote_argfile(arg: str) -> str:
    """Escape an argument for a Java @argfile (whitespace and backslashes)."""
    if any(ch in arg for ch in (' ', '\t', '"', '\\', '\n', '#')):
        escaped = arg.replace("\\", "\\\\").replace('"', '\\"')
        return f'"{escaped}"'
    return arg


def _detect_java25_home() -> str | None:
    env_home = os.environ.get("JAVA_HOME")
    if env_home and (Path(env_home) / "bin" / "java.exe").exists():
        try:
            out = subprocess.check_output(
                [str(Path(env_home) / "bin" / "java.exe"), "-version"],
                stderr=subprocess.STDOUT,
                text=True,
                timeout=10,
            )
            if '"25.' in out or "openjdk 25" in out.lower():
                return env_home
        except Exception:
            pass
    # Common local JDK 25 staging location on this workstation
    candidates = [
        Path(r"C:\Users\user\Documents\Codex\2026-11-19\java-17-21-25-27-windows\java-update-staging\microsoft-jdk-25.0.5.1\jdk-25.0.5.1+2"),
    ]
    for cand in candidates:
        if (cand / "bin" / "java.exe").exists():
            return str(cand)
    return env_home


def export_spec(spec_path: Path, offline: bool) -> float:
    t0 = time.monotonic()
    gradlew = REPO_ROOT / "fabric" / ("gradlew.bat" if os.name == "nt" else "gradlew")
    cmd = [
        str(gradlew),
        "-p",
        str(REPO_ROOT / "fabric"),
        "--no-daemon",
        "-I",
        str(INIT_SCRIPT),
        f"-Dmcaicore.specOut={spec_path}",
        "exportClientGameTestSpec",
    ]
    if offline:
        cmd.insert(3, "--offline")
    env = os.environ.copy()
    java25 = _detect_java25_home()
    if java25:
        env["JAVA_HOME"] = java25
    print(f"[build] Exporting ClientGameTest launch spec via Gradle...", flush=True)
    proc = subprocess.run(cmd, cwd=REPO_ROOT, env=env)
    if proc.returncode != 0:
        raise RuntimeError(f"Gradle exportClientGameTestSpec failed with exit code {proc.returncode}")
    return time.monotonic() - t0


def select_tests(
    all_entrypoints: list[str],
    gametest_classes_dirs: list[str],
    tests_arg: str | None,
    cases_regex: str | None,
    exclude_regex: str | None,
    preset: str | None,
) -> list[str]:
    selected = list(all_entrypoints)
    if preset == "fast":
        selected = [
            ep
            for ep in selected
            if ep.rsplit(".", 1)[-1] not in ("NaturalDiamondPickaxeGameTest", "AutonomyCapabilitiesGameTest")
        ]
    elif preset == "milestones":
        if tests_arg:
            raise ValueError("Choose either --preset milestones or --tests")
        tests_arg = ("HomeChestFullDiamondArmorGameTest,NetherSafeHomeReturnGameTest,"
                     "CraftThreeTntCombatGameTest")
    elif preset == "all":
        pass
    if tests_arg:
        wanted = [t.strip() for t in tests_arg.split(",") if t.strip()]
        by_simple = {ep.rsplit(".", 1)[-1]: ep for ep in all_entrypoints}
        resolved: list[str] = []
        missing: list[str] = []
        for name in wanted:
            if name in by_simple:
                resolved.append(by_simple[name])
            elif name in all_entrypoints:
                resolved.append(name)
            else:
                # Allow running compiled but unregistered GameTest classes (e.g. HomeBoundaryGameTest)
                fqcn = name if "." in name else f"dev.mcaicore.fabric.{name}"
                rel_class = fqcn.replace(".", os.sep) + ".class"
                if any((Path(d) / rel_class).exists() for d in gametest_classes_dirs):
                    resolved.append(fqcn)
                else:
                    missing.append(name)
        if missing:
            raise ValueError(f"Unknown test(s) not in fabric.mod.json or gametestClasses: {sorted(missing)}")
        selected = resolved
    if cases_regex:
        rx = re.compile(cases_regex)
        selected = [ep for ep in selected if rx.fullmatch(ep.rsplit(".", 1)[-1]) or rx.search(ep.rsplit(".", 1)[-1])]
    if exclude_regex:
        rx = re.compile(exclude_regex)
        selected = [ep for ep in selected if not (rx.fullmatch(ep.rsplit(".", 1)[-1]) or rx.search(ep.rsplit(".", 1)[-1]))]
    if not selected:
        raise ValueError("No Client GameTest entrypoints matched the given filters.")
    if len(set(selected)) != len(selected):
        raise ValueError("Duplicate GameTest entrypoint")
    if len(selected) > 1 and any(x.endswith((".PaperRangeGameTest", ".BackgroundSprintProbe")) for x in selected):
        raise ValueError("Shared-server and focus probes must run alone")
    return selected


def shard_lpt(entrypoints: list[str], workers: int) -> list[list[str]]:
    """Longest-Processing-Time-first bin packing into `workers` buckets."""
    k = max(1, min(workers, len(entrypoints)))
    ordered = sorted(
        entrypoints,
        key=lambda ep: (-DEFAULT_WEIGHTS.get(ep.rsplit(".", 1)[-1], 30.0), ep),
    )
    buckets: list[list[str]] = [[] for _ in range(k)]
    loads = [0.0] * k
    for ep in ordered:
        idx = min(range(k), key=lambda i: loads[i])
        buckets[idx].append(ep)
        loads[idx] += DEFAULT_WEIGHTS.get(ep.rsplit(".", 1)[-1], 30.0)
    return buckets


def prepare_worker(
    worker_id: int,
    entrypoints: list[str],
    spec: dict[str, Any],
    out_dir: Path,
    xmx: str,
    extra_jvm_props: list[str],
) -> tuple[Path, Path, Path, list[str]]:
    w_dir = out_dir / f"worker-{worker_id}"
    run_dir = w_dir / "run"
    res_dir = w_dir / "gametest-resources"
    tmp_dir = w_dir / "tmp"
    run_dir.mkdir(parents=True, exist_ok=True)
    res_dir.mkdir(parents=True, exist_ok=True)
    tmp_dir.mkdir(parents=True, exist_ok=True)

    # 1. Copy gametest resources (mixins JSON, etc.) and write filtered fabric.mod.json
    src_res_dir = Path(spec["gametestResourcesDir"])
    if src_res_dir.exists():
        for item in src_res_dir.iterdir():
            dest = res_dir / item.name
            if item.name == "fabric.mod.json":
                continue
            if item.is_dir():
                shutil.copytree(item, dest, dirs_exist_ok=True)
            else:
                shutil.copy2(item, dest)

    mod_json = json.loads(Path(spec["sourceModJson"]).read_text(encoding="utf-8"))
    mod_json.setdefault("languageAdapters", {})["reporting"] = "dev.mcaicore.fabric.ReportingGameTestAdapter"
    mod_json["entrypoints"]["fabric-client-gametest"] = [
        {"adapter": "reporting", "value": name} for name in entrypoints
    ]
    (res_dir / "fabric.mod.json").write_text(json.dumps(mod_json, indent=2), encoding="utf-8")

    # 2. Rewrite launch.cfg with isolated gametest-resources in fabric.classPathGroups
    dli_cfg_src: Path | None = None
    for arg in spec["jvmArgs"]:
        if arg.startswith("-Dfabric.dli.config="):
            dli_cfg_src = Path(arg.split("=", 1)[1])
            break
    if not dli_cfg_src or not dli_cfg_src.exists():
        raise RuntimeError(f"Could not locate launch.cfg from spec: {dli_cfg_src}")

    src_res_str = str(src_res_dir)
    res_dir_str = str(res_dir)
    cfg_text = dli_cfg_src.read_text(encoding="utf-8")
    # Replace both exact and forward-slash variants if present
    cfg_text = cfg_text.replace(src_res_str, res_dir_str)
    cfg_text = cfg_text.replace(src_res_str.replace("\\", "/"), res_dir_str)
    if res_dir_str not in cfg_text:
        raise RuntimeError("Missing isolated resource path in launch.cfg")
    worker_cfg = w_dir / "launch.cfg"
    worker_cfg.write_text(cfg_text, encoding="utf-8")

    # 3. Build isolated classpath replacing gametestResourcesDir with worker's res_dir
    cp_entries = []
    src_res_norm = os.path.normcase(os.path.normpath(src_res_str))
    for entry in spec["classpath"]:
        if os.path.normcase(os.path.normpath(entry)) == src_res_norm:
            cp_entries.append(res_dir_str)
        else:
            cp_entries.append(entry)
    if cp_entries.count(res_dir_str) != 1:
        raise RuntimeError("Expected exactly one isolated GameTest resource root")
    cp_str = os.pathsep.join(cp_entries)

    # 4. Build isolated JVM args via @argfile (avoids Windows 32K cmdline limit)
    jvm_args: list[str] = [f"-Xmx{xmx}", f"-Djava.io.tmpdir={tmp_dir}"]
    for arg in spec["jvmArgs"]:
        if arg.startswith(("-Xmx", "-Djava.io.tmpdir=")):
            continue
        if arg.startswith("-Dfabric.dli.config="):
            jvm_args.append(f"-Dfabric.dli.config={worker_cfg}")
        elif arg.startswith("-Dfabric.client.gametest.testModResourcesPath="):
            jvm_args.append(f"-Dfabric.client.gametest.testModResourcesPath={res_dir}")
        else:
            jvm_args.append(arg)
    for prop in extra_jvm_props:
        key = prop.removeprefix("-D")
        if not re.fullmatch(r"mcaicore\.[\w.\-]+=[^\r\n]*", key):
            raise ValueError("Only mcaicore.* JVM properties are supported")
        jvm_args.append("-D" + key)

    argfile = w_dir / "jvm.args"
    lines = [_quote_argfile(a) for a in jvm_args]
    lines.append("-cp")
    lines.append(_quote_argfile(cp_str))
    argfile.write_text("\n".join(lines) + "\n", encoding="utf-8")

    cmd = [spec["javaExecutable"], f"@{argfile}", spec["mainClass"], *spec.get("args", [])]
    log_path = w_dir / "client.log"
    return w_dir, run_dir, log_path, cmd


def parse_worker_log(log_path: Path, expected_tests: list[str]) -> dict[str, Any]:
    text = log_path.read_text(encoding="utf-8", errors="replace") if log_path.exists() else ""
    events = re.findall(r"MCAICORE_TEST (START|DONE) ([\w.$]+)\s*$", text, re.MULTILINE)
    expected = [(event, name) for name in expected_tests for event in ("START", "DONE")]
    errors = re.findall(r"(?:java\.lang\.AssertionError|Uncaught exception|Failed to run client gametest|"
                        r"Encountered an unexpected exception|Exception in thread \"Test thread\").*", text)
    return {
        "expected": [ep.rsplit(".", 1)[-1] for ep in expected_tests],
        "startedInLog": [name for event, name in events if event == "START"],
        "completedInLog": [name for event, name in events if event == "DONE"],
        "verified": bool(expected) and events == expected and not errors,
        "errorSnippets": errors[:5],
        "logBytes": log_path.stat().st_size if log_path.exists() else 0,
    }


def stop_worker(proc: subprocess.Popen[Any]) -> None:
    """Only direct JVM children launched by this run, never kill by image name."""
    if proc.poll() is None:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait(timeout=10)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--workers", "-w", type=int, default=4, help="Number of parallel Minecraft JVMs (default: 4)")
    parser.add_argument("--preset", choices=["fast", "all", "milestones"], help="Fast regression suite, all registered tests or survival milestones")
    parser.add_argument("--cases", help="Regex matching test simple class names to include")
    parser.add_argument("--exclude", help="Regex matching test simple class names to exclude")
    parser.add_argument("--tests", help="Comma-separated list of test simple class names")
    parser.add_argument("--out", type=Path, help="Output directory for isolated worker runs and summary")
    parser.add_argument("--spec", type=Path, default=DEFAULT_SPEC, help="Path to exported client-gametest-spec.json")
    parser.add_argument("--skip-build", action="store_true", help="Reuse existing spec without running Gradle")
    parser.add_argument("--offline", action="store_true", help="Pass --offline to Gradle")
    parser.add_argument("--xmx", default="2G", help="Per-worker JVM max heap (default: 2G)")
    parser.add_argument("--stagger", type=float, default=1.5, help="Seconds between starting consecutive JVMs (default: 1.5)")
    parser.add_argument("--timeout", type=int, default=900, help="Per-worker timeout in seconds (default: 900)")
    parser.add_argument("--jvm-prop", action="append", default=[], help="Extra JVM property (e.g. mcaicore.flight=true)")
    args = parser.parse_args()

    if not 1 <= args.workers <= 4 or args.timeout <= 0 or args.stagger < 0 or not math.isfinite(args.stagger):
        parser.error("Use 1..4 workers, positive timeout and nonnegative stagger")
    args.spec = args.spec.resolve()
    if args.preset is None and not args.tests and not args.cases:
        args.preset = "fast"

    build_seconds = 0.0
    if not args.skip_build or not args.spec.exists():
        build_seconds = export_spec(args.spec, args.offline)

    spec = json.loads(args.spec.read_text(encoding="utf-8"))
    mod_json = json.loads(Path(spec["sourceModJson"]).read_text(encoding="utf-8"))
    all_entrypoints: list[str] = mod_json["entrypoints"]["fabric-client-gametest"]

    selected = select_tests(
        all_entrypoints,
        spec.get("gametestClassesDirs", []),
        args.tests,
        args.cases,
        args.exclude,
        args.preset,
    )
    shards = shard_lpt(selected, args.workers)

    stamp = datetime.now().strftime("%Y%m%d-%H%M%S-%f")
    out_dir = (
        args.out.resolve()
        if args.out
        else (REPO_ROOT / "fabric" / "build" / "parallel-gametest" / f"w{len(shards)}-{stamp}").resolve()
    )
    out_dir.mkdir(parents=True, exist_ok=False)

    print(
        f"[plan] Selected {len(selected)} tests across {len(shards)} isolated worker(s) "
        f"(Xmx={args.xmx}, stagger={args.stagger}s, out={out_dir})",
        flush=True,
    )
    for i, shard in enumerate(shards):
        names = [s.rsplit(".", 1)[-1] for s in shard]
        print(f"  worker-{i} ({len(names)}): {', '.join(names)}", flush=True)

    workers_state: list[dict[str, Any]] = []
    wall_start = time.monotonic()

    with ExitStack() as cleanup:
        peak_total_rss_mb = 0.0
        next_start = wall_start
        while True:
            i = len(workers_state)
            if i < len(shards) and time.monotonic() >= next_start:
                shard = shards[i]
                w_dir, run_dir, log_path, cmd = prepare_worker(
                    i, shard, spec, out_dir, args.xmx, args.jvm_prop
                )
                log_fh = cleanup.enter_context(log_path.open("w", encoding="utf-8", errors="replace"))
                t0 = time.monotonic()
                proc = subprocess.Popen(
                    cmd,
                    cwd=run_dir,
                    env={**os.environ, **dict.fromkeys(("TMP", "TEMP", "TMPDIR"), str(w_dir / "tmp"))},
                    stdout=log_fh,
                    stderr=subprocess.STDOUT,
                    creationflags=subprocess.CREATE_NEW_PROCESS_GROUP if os.name == "nt" else 0,
                )
                cleanup.callback(stop_worker, proc)
                workers_state.append(
                    {
                        "id": i,
                        "tests": shard,
                        "proc": proc,
                        "log_fh": log_fh,
                        "log_path": log_path,
                        "start": t0,
                        "end": None,
                        "exit_code": None,
                        "timed_out": False,
                        "peak_rss_mb": 0.0,
                        "cpu_seconds": 0.0,
                    }
                )

                next_start = t0 + args.stagger
            alive = 0
            cur_total_rss = 0.0
            for st in workers_state:
                proc: subprocess.Popen[Any] = st["proc"]
                if st["end"] is not None:
                    continue
                # A late zero exit is not evidence that the deadline was met.
                now = time.monotonic()
                if now - st["start"] >= args.timeout:
                    st["timed_out"] = True
                    stop_worker(proc)
                    st["end"] = time.monotonic()
                    st["exit_code"] = proc.returncode
                    st["log_fh"].close()
                    print(f"[worker-{st['id']}] TIMEOUT after {args.timeout}s", flush=True)
                    continue
                rc = proc.poll()
                if rc is None:
                    rss, cpu = _sample_windows_process(proc.pid)
                    if rss is not None:
                        st["peak_rss_mb"] = max(st["peak_rss_mb"], rss)
                        cur_total_rss += rss
                    if cpu is not None:
                        st["cpu_seconds"] = max(st["cpu_seconds"], cpu)
                    alive += 1
                else:
                    st["end"] = now
                    st["exit_code"] = rc
                    st["log_fh"].close()
                    dur = st["end"] - st["start"]
                    st["evidence"] = parse_worker_log(st["log_path"], st["tests"])
                    status = "PASS" if rc == 0 and st["evidence"]["verified"] else f"FAIL(exit={rc}, see log)"
                    print(
                        f"[worker-{st['id']}] {status} in {dur:.1f}s "
                        f"(peakRSS={st['peak_rss_mb']:.0f} MB, cpu={st['cpu_seconds']:.1f}s)",
                        flush=True,
                    )
            peak_total_rss_mb = max(peak_total_rss_mb, cur_total_rss)
            if alive == 0 and len(workers_state) == len(shards):
                break
            time.sleep(0.2)

    wall_seconds = time.monotonic() - wall_start
    for st in workers_state:
        if "evidence" not in st:
            st["evidence"] = parse_worker_log(st["log_path"], st["tests"])
        st["passed"] = st["exit_code"] == 0 and not st["timed_out"] and st["evidence"]["verified"]
    all_passed = all(st["passed"] for st in workers_state)

    summary = {
        "timestamp": stamp,
        "workers": len(shards),
        "xmx": args.xmx,
        "staggerSeconds": args.stagger,
        "buildSeconds": round(build_seconds, 2),
        "wallSeconds": round(wall_seconds, 2),
        "totalSeconds": round(build_seconds + wall_seconds, 2),
        "peakCombinedRssMb": round(peak_total_rss_mb, 1),
        "allPassed": all_passed,
        "selectedCount": len(selected),
        "workerResults": [
            {
                "worker": st["id"],
                "pid": st["proc"].pid,
                "exitCode": st["exit_code"],
                "timedOut": st["timed_out"],
                "durationSeconds": round((st["end"] or time.monotonic()) - st["start"], 2),
                "peakRssMb": round(st["peak_rss_mb"], 1),
                "cpuSeconds": round(st["cpu_seconds"], 2),
                "logPath": str(st["log_path"]),
                "passed": st["passed"],
                **st["evidence"],
            }
            for st in workers_state
        ],
    }

    (out_dir / "summary.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")

    md_lines = [
        f"# Parallel Client GameTest Summary (workers={len(shards)})",
        "",
        f"- **Result:** {'PASS' if all_passed else 'FAIL'}",
        f"- **Tests:** {len(selected)}",
        f"- **Build time:** {build_seconds:.1f}s",
        f"- **Execution wall time:** {wall_seconds:.1f}s",
        f"- **Peak combined RSS:** {peak_total_rss_mb:.0f} MB (Xmx={args.xmx})",
        "",
        "| Worker | Result | Duration (s) | Peak RSS (MB) | CPU (s) | Tests |",
        "| --- | --- | ---: | ---: | ---: | --- |",
    ]
    for wr in summary["workerResults"]:
        res = "TIMEOUT" if wr["timedOut"] else ("PASS" if wr["passed"] else f"FAIL({wr['exitCode']})")
        md_lines.append(
            f"| worker-{wr['worker']} | {res} | {wr['durationSeconds']:.1f} | {wr['peakRssMb']:.0f} | {wr['cpuSeconds']:.1f} | {', '.join(wr['expected'])} |"
        )
    (out_dir / "summary.md").write_text("\n".join(md_lines) + "\n", encoding="utf-8")

    print(
        f"[done] {'PASS' if all_passed else 'FAIL'} | workers={len(shards)} | "
        f"wall={wall_seconds:.1f}s | peakRSS={peak_total_rss_mb:.0f} MB | summary={out_dir / 'summary.md'}",
        flush=True,
    )
    return 0 if all_passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
