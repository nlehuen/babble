#!/usr/bin/env python3
"""End-to-end Babble LLM vs. llama.cpp benchmark runner and Markdown report generator (BIP092).

Benchmarks all three babble-llm GGUF presets across six execution modes:
  1. Babble (Java pure java.base)    : -Dbabble.tensor.backend=cpu -Dbabble.llm.native=false
  2. Babble (Java FFM VNNI)          : -Dbabble.tensor.backend=cpu -Dbabble.llm.native=force
  3. Babble (Java WGPU Vulkan)       : -Dbabble.tensor.backend=gpu (babble-gpu-wgpu)
  4. llama.cpp (CPU, no reshape)     : -ngl 0 -dev none --no-repack
  5. llama.cpp (CPU, with reshape)   : -ngl 0 -dev none --repack
  6. llama.cpp (GPU Vulkan)          : -dev Vulkan0 -sm none -mg 0 (-ngl 99 / --fit on)

Metrics recorded per (model, mode) cell (best-of-N across process runs):
  - Startup time (s): cold process spawn -> model loaded/repacked/uploaded + warmup complete
  - Prefill throughput (tok/s)
  - Decode throughput (tok/s)
  - Max RAM usage (GiB): Peak Anonymous Heap/Repack RAM (RssAnon) and Peak Total RSS (VmHWM)
  - Max VRAM usage (GiB): Peak dedicated GPU VRAM delta via nvidia-smi / std/gpu telemetry
"""

from __future__ import annotations

import argparse
from dataclasses import asdict, dataclass
import datetime as dt
import json
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
import urllib.request
import xml.etree.ElementTree as ET

LLAMA_CPP_DEFAULT_TAG = "b13743"
LLAMA_CPP_ASSET_TEMPLATE = "llama-{tag}-bin-ubuntu-vulkan-x64.tar.gz"
LLAMA_CPP_URL_TEMPLATE = (
    "https://github.com/ggml-org/llama.cpp/releases/download/{tag}/" + LLAMA_CPP_ASSET_TEMPLATE
)

SEED_PARAGRAPH = (
    "Babble is a statically typed programming language compiling ahead-of-time to JDK 25 "
    "bytecode and WebAssembly 3.0 WasmGC with zero-repack WGSL compute shaders, 2x3 reference "
    "capabilities, verified structured parallelism, and e-graph tensor fusion for quantized GGUF "
    "large language model inference. "
)


@dataclass(frozen=True)
class ModelSpec:
    key: str
    title: str
    preset: str
    filename: str
    arch_desc: str
    prefill_tokens: int
    decode_tokens: int
    max_seq: int
    default_runs: int
    allow_pure_java: bool
    oversized_vram: bool


MODELS: tuple[ModelSpec, ...] = (
    ModelSpec(
        key="qwen-1.5b",
        title="DeepSeek-R1-Distill-Qwen-1.5B (`Q4_K_M`, 1.04 GiB)",
        preset="deepseek-r1-1.5b",
        filename="DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M.gguf",
        arch_desc="Qwen2 · 28 layers · d=1536 · vocab=151,936 · Q4_K_M",
        prefill_tokens=512,
        decode_tokens=128,
        max_seq=2048,
        default_runs=3,
        allow_pure_java=True,
        oversized_vram=False,
    ),
    ModelSpec(
        key="llama-8b",
        title="DeepSeek-R1-Distill-Llama-8B (`Q4_K_M`, 4.58 GiB)",
        preset="deepseek-r1-8b",
        filename="DeepSeek-R1-Distill-Llama-8B-Q4_K_M.gguf",
        arch_desc="Llama 3.1 · 32 layers · d=4096 · vocab=128,256 · Q4_K_M",
        prefill_tokens=512,
        decode_tokens=128,
        max_seq=2048,
        default_runs=3,
        allow_pure_java=True,
        oversized_vram=False,
    ),
    ModelSpec(
        key="nemochonk-95b",
        title="Mistral 5 Nano — NemoChonk-95B-A7B (`MXFP4`, 49.70 GiB)",
        preset="mistral-5-nano",
        filename="NemoChonk-Nano-95B-A7B-Preview-MXFP4.gguf",
        arch_desc="NemoChonk hybrid GDP + Sparse MQA + 512-expert top-10 MoE · 40 layers · d=3072 · MXFP4",
        prefill_tokens=64,
        decode_tokens=32,
        max_seq=512,
        default_runs=3,
        allow_pure_java=False,
        oversized_vram=True,
    ),
)

MODE_SPECS: tuple[tuple[str, str, bool], ...] = (
    ("java-pure", "Babble (`java.base` pure Java)", False),
    ("java-vnni", "Babble (Java FFM `AVX-512 VNNI`)", False),
    ("java-gpu", "Babble (Java `babble-gpu-wgpu` Vulkan)", True),
    ("llama-no-repack", "`llama.cpp` (CPU, no reshape `--no-repack`)", False),
    ("llama-repack", "`llama.cpp` (CPU, with reshape `--repack`)", False),
    ("llama-gpu", "`llama.cpp` (GPU Vulkan)", True),
)


@dataclass
class RunMetrics:
    startup_s: float
    load_ms: float
    prefill_tokens: int
    prefill_tok_s: float
    decode_tokens: int
    decode_tok_s: float
    max_anon_mib: float
    max_rss_mib: float
    max_vram_mib: float


@dataclass
class CellResult:
    model_key: str
    mode_key: str
    mode_label: str
    status: str  # "OK", "N/A", "ERROR"
    note: str = ""
    runs_executed: int = 0
    startup_s: float = 0.0
    load_ms: float = 0.0
    prefill_tokens: int = 0
    prefill_tok_s: float = 0.0
    decode_tokens: int = 0
    decode_tok_s: float = 0.0
    max_anon_mib: float = 0.0
    max_rss_mib: float = 0.0
    max_vram_mib: float = 0.0


def repo_root() -> Path:
    return Path(__file__).resolve().parents[2]


def gguf_cache_dir() -> Path:
    return Path.home() / ".cache" / "babble-gguf"


@dataclass(frozen=True)
class GpuProcessInfo:
    pid: int
    proc_type: str  # "C", "G", or "C+G"
    name: str
    used_mib: float


DESKTOP_GPU_BASENAME_PREFIXES: tuple[str, ...] = (
    "kwin",
    "plasma",
    "gnome-shell",
    "mutter",
    "xorg",
    "xwayland",
    "sway",
    "hyprland",
    "waybar",
    "xdg-desktop-portal",
)


def is_desktop_shell_process(proc_name: str) -> bool:
    base = Path(proc_name).name.lower()
    return any(base.startswith(prefix) for prefix in DESKTOP_GPU_BASENAME_PREFIXES)


def query_gpu_utilization_pct(gpu_index: int) -> float:
    try:
        out = subprocess.check_output(
            [
                "nvidia-smi",
                "-i",
                str(gpu_index),
                "--query-gpu=utilization.gpu",
                "--format=csv,noheader,nounits",
            ],
            stderr=subprocess.DEVNULL,
            text=True,
            timeout=3,
        ).strip()
        return float(out.splitlines()[0].strip())
    except Exception:
        return 0.0


def query_gpu_processes(gpu_index: int) -> list[GpuProcessInfo]:
    try:
        xml_out = subprocess.check_output(
            ["nvidia-smi", "-i", str(gpu_index), "-q", "-x"],
            stderr=subprocess.DEVNULL,
            text=True,
            timeout=4,
        )
        root = ET.fromstring(xml_out)
    except Exception:
        return []
    procs: list[GpuProcessInfo] = []
    for pnode in root.findall(".//processes/process_info"):
        pid_txt = (pnode.findtext("pid") or "").strip()
        ptype = (pnode.findtext("type") or "").strip()
        pname = (pnode.findtext("process_name") or "").strip()
        mem_txt = (pnode.findtext("used_memory") or "").strip()
        if not pid_txt.isdigit():
            continue
        used_mib = 0.0
        m = re.match(r"^([0-9]+(?:\.[0-9]+)?)\s*MiB", mem_txt, re.I)
        if m:
            used_mib = float(m.group(1))
        procs.append(
            GpuProcessInfo(pid=int(pid_txt), proc_type=ptype, name=pname, used_mib=used_mib)
        )
    return procs


def find_gpu_contention_reasons(
    util_samples: tuple[float, float],
    procs: list[GpuProcessInfo],
    self_pid: int,
    max_proc_vram_mib: float = 1024.0,
    max_compute_vram_mib: float = 256.0,
    max_sustained_util_pct: float = 20.0,
) -> list[str]:
    reasons: list[str] = []
    if min(util_samples) >= max_sustained_util_pct:
        reasons.append(
            f"sustained GPU utilization is {util_samples[0]:.0f}%..{util_samples[1]:.0f}% "
            f"(>= {max_sustained_util_pct:.0f}%)"
        )
    for p in procs:
        if p.pid == self_pid:
            continue
        if p.used_mib >= max_proc_vram_mib:
            reasons.append(
                f"PID {p.pid} ({p.name}, type={p.proc_type}) holds {p.used_mib:.0f} MiB VRAM "
                f"(>= {max_proc_vram_mib:.0f} MiB)"
            )
        elif (
            "C" in p.proc_type
            and not is_desktop_shell_process(p.name)
            and p.used_mib >= max_compute_vram_mib
        ):
            reasons.append(
                f"compute PID {p.pid} ({p.name}, type={p.proc_type}) holds {p.used_mib:.0f} MiB VRAM "
                f"(>= {max_compute_vram_mib:.0f} MiB)"
            )
    return reasons


def verify_gpu_uncontended(gpu_index: int) -> None:
    if shutil.which("nvidia-smi") is None:
        return
    u1 = query_gpu_utilization_pct(gpu_index)
    time.sleep(0.15)
    u2 = query_gpu_utilization_pct(gpu_index)
    procs = query_gpu_processes(gpu_index)
    reasons = find_gpu_contention_reasons((u1, u2), procs, os.getpid())
    if not reasons:
        return
    lines = [
        f"[error] Host GPU {gpu_index} is currently contended — refusing to record polluted GPU benchmarks:",
    ]
    for r in reasons:
        lines.append(f"  - {r}")
    if procs:
        lines.append("  Active GPU processes:")
        for p in sorted(procs, key=lambda x: x.used_mib, reverse=True):
            lines.append(
                f"    PID {p.pid:>7d}  [{p.proc_type:<3s}]  {p.used_mib:>7.0f} MiB  {p.name}"
            )
    lines.append(
        "  Close competing GPU workloads (games, servers, renderers) or pass --allow-gpu-contention to override."
    )
    print("\n".join(lines), file=sys.stderr)
    raise SystemExit(2)


def query_total_gpu_vram_used_mib(gpu_index: int) -> float:
    try:
        out = subprocess.check_output(
            [
                "nvidia-smi",
                "-i",
                str(gpu_index),
                "--query-gpu=memory.used",
                "--format=csv,noheader,nounits",
            ],
            stderr=subprocess.DEVNULL,
            text=True,
            timeout=3,
        ).strip()
        return float(out.splitlines()[0].strip())
    except Exception:
        return 0.0


def query_pid_compute_vram_mib(pid: int) -> float:
    try:
        out = subprocess.check_output(
            [
                "nvidia-smi",
                "--query-compute-apps=pid,used_gpu_memory",
                "--format=csv,noheader,nounits",
            ],
            stderr=subprocess.DEVNULL,
            text=True,
            timeout=3,
        )
        total = 0.0
        for line in out.splitlines():
            parts = [p.strip() for p in line.split(",")]
            if len(parts) == 2 and parts[0].isdigit() and int(parts[0]) == pid:
                try:
                    total += float(parts[1])
                except ValueError:
                    pass
        return total
    except Exception:
        return 0.0


def read_proc_memory_mib(pid: int) -> tuple[float, float]:
    """Returns (anon_plus_shmem_mib, peak_rss_vmhwm_mib) from /proc/<pid>/status."""
    status_path = Path(f"/proc/{pid}/status")
    try:
        txt = status_path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return 0.0, 0.0
    anon_kib = 0
    shmem_kib = 0
    hwm_kib = 0
    rss_kib = 0
    for line in txt.splitlines():
        if line.startswith("RssAnon:"):
            anon_kib = int(line.split()[1])
        elif line.startswith("RssShmem:"):
            shmem_kib = int(line.split()[1])
        elif line.startswith("VmHWM:"):
            hwm_kib = int(line.split()[1])
        elif line.startswith("VmRSS:"):
            rss_kib = int(line.split()[1])
    peak_kib = max(hwm_kib, rss_kib)
    return (anon_kib + shmem_kib) / 1024.0, peak_kib / 1024.0


class ResourceSampler:
    """Polls /proc/<pid>/status (15 ms) and nvidia-smi VRAM (60 ms) while a child runs."""

    def __init__(self, pid: int, track_gpu: bool, gpu_index: int, baseline_vram_mib: float) -> None:
        self.pid = pid
        self.track_gpu = track_gpu
        self.gpu_index = gpu_index
        self.baseline_vram_mib = baseline_vram_mib
        self.max_anon_mib = 0.0
        self.max_rss_mib = 0.0
        self.max_vram_mib = 0.0
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._loop, daemon=True)

    def start(self) -> None:
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        self._thread.join(timeout=2.0)

    def _sample_once(self, sample_gpu: bool) -> None:
        anon, rss = read_proc_memory_mib(self.pid)
        if anon > self.max_anon_mib:
            self.max_anon_mib = anon
        if rss > self.max_rss_mib:
            self.max_rss_mib = rss
        if self.track_gpu and sample_gpu:
            dev_used = query_total_gpu_vram_used_mib(self.gpu_index)
            delta = max(0.0, dev_used - self.baseline_vram_mib)
            pid_used = query_pid_compute_vram_mib(self.pid)
            vram = max(delta, pid_used)
            if vram > self.max_vram_mib:
                self.max_vram_mib = vram

    def _loop(self) -> None:
        tick = 0
        while not self._stop.is_set():
            self._sample_once(sample_gpu=(tick % 4 == 0))
            tick += 1
            self._stop.wait(0.015)
        self._sample_once(sample_gpu=True)


def ensure_babble_jars(root: Path, force_build: bool) -> tuple[Path, Path]:
    llm_jar = root / "babble-llm" / "target" / "llm.jar"
    wgpu_jar = root / "babble-gpu-wgpu" / "target" / "babble-gpu-wgpu-1.0-SNAPSHOT.jar"
    if force_build or not llm_jar.is_file() or not wgpu_jar.is_file():
        print("[setup] Building babble-gpu-wgpu and babble-llm (-O2)...", file=sys.stderr)
        subprocess.run(
            ["mvn", "-q", "-T", "1C", "install", "-DskipTests", "-Dspotless.check.skip=true"],
            cwd=root,
            check=True,
        )
        subprocess.run(
            [
                "mvn",
                "-q",
                "-f",
                "babble-gpu-wgpu/pom.xml",
                "package",
                "-DskipTests",
                "-Dspotless.check.skip=true",
            ],
            cwd=root,
            check=True,
        )
        subprocess.run(
            [
                "mvn",
                "-q",
                "-f",
                "babble-llm/pom.xml",
                "package",
                "-DskipTests",
                "-Dspotless.check.skip=true",
            ],
            cwd=root,
            check=True,
        )
    return llm_jar, wgpu_jar


def ensure_llama_cpp(llama_dir_arg: str | None, tag: str) -> Path:
    if llama_dir_arg:
        p = Path(llama_dir_arg).expanduser().resolve()
        if not (p / "llama-completion").is_file():
            raise FileNotFoundError(f"llama-completion not found in --llama-dir {p}")
        return p

    cache_base = Path.home() / ".cache" / "babble-llama-cpp" / f"{tag}-ubuntu-vulkan-x64"
    existing = list(cache_base.rglob("llama-completion")) if cache_base.is_dir() else []
    if existing:
        return existing[0].parent

    cache_base.mkdir(parents=True, exist_ok=True)
    url = LLAMA_CPP_URL_TEMPLATE.format(tag=tag)
    archive = cache_base / "llama-bin.tar.gz"
    print(f"[setup] Downloading {url} -> {cache_base} ...", file=sys.stderr)
    urllib.request.urlretrieve(url, archive)
    with tarfile.open(archive, "r:gz") as tf:
        tf.extractall(cache_base)
    archive.unlink(missing_ok=True)

    found = list(cache_base.rglob("llama-completion"))
    if not found:
        raise RuntimeError(f"Downloaded {url}, but llama-completion was not found inside archive")
    return found[0].parent


def ensure_model_file(spec: ModelSpec, llm_jar: Path, allow_download: bool) -> Path:
    path = gguf_cache_dir() / spec.filename
    if path.is_file():
        return path
    if not allow_download:
        raise FileNotFoundError(
            f"Missing GGUF model {path} (re-run with --download to fetch preset '{spec.preset}')"
        )
    print(f"[setup] Downloading preset '{spec.preset}' -> {path} ...", file=sys.stderr)
    subprocess.run(
        [
            "java",
            "--enable-native-access=ALL-UNNAMED",
            "-Xmx4g",
            "-jar",
            str(llm_jar),
            "--download",
            "--preset",
            spec.preset,
        ],
        check=True,
    )
    return path


def build_calibrated_prompt_file(
    llama_dir: Path, model_path: Path, target_tokens: int, work_dir: Path
) -> Path:
    """Creates a prompt text file that llama-completion tokenizes to `target_tokens` (incl. BOS)."""
    out_file = work_dir / f"prompt_{model_path.stem}_{target_tokens}.txt"
    tokenize_bin = llama_dir / "llama-tokenize"
    env = os.environ.copy()
    env["LC_ALL"] = "C"
    env["LD_LIBRARY_PATH"] = f"{llama_dir}:{env.get('LD_LIBRARY_PATH', '')}"

    words = (SEED_PARAGRAPH * ((target_tokens // 20) + 6)).split()
    if not tokenize_bin.is_file():
        out_file.write_text(" ".join(words[: target_tokens]), encoding="utf-8")
        return out_file

    def count_tokens(word_count: int) -> int:
        candidate = " ".join(words[: max(1, word_count)])
        out_file.write_text(candidate, encoding="utf-8")
        proc = subprocess.run(
            [str(tokenize_bin), "--ids", "-m", str(model_path), "-f", str(out_file)],
            env=env,
            capture_output=True,
            text=True,
            check=True,
        )
        nums = re.findall(r"-?\d+", proc.stdout)
        return len(nums)

    lo, hi = 1, len(words)
    best_words = max(1, int(target_tokens * 0.75))
    best_diff = 10**9
    while lo <= hi:
        mid = (lo + hi) // 2
        cnt = count_tokens(mid)
        diff = abs(cnt - target_tokens)
        if diff < best_diff:
            best_diff = diff
            best_words = mid
        if cnt == target_tokens:
            break
        if cnt < target_tokens:
            lo = mid + 1
        else:
            hi = mid - 1

    # Fine-tune single words around best_words
    for cand in range(max(1, best_words - 4), min(len(words), best_words + 5)):
        cnt = count_tokens(cand)
        if cnt == target_tokens:
            return out_file
        if abs(cnt - target_tokens) < best_diff:
            best_diff = abs(cnt - target_tokens)
            best_words = cand

    base_text = " ".join(words[:best_words])
    out_file.write_text(base_text, encoding="utf-8")
    # Pad with single-token words if a multi-token word boundary left us 1-2 tokens short
    proc = subprocess.run(
        [str(tokenize_bin), "--ids", "-m", str(model_path), "-f", str(out_file)],
        env=env,
        capture_output=True,
        text=True,
        check=True,
    )
    cur_cnt = len(re.findall(r"-?\d+", proc.stdout))
    pad = 0
    while cur_cnt < target_tokens and pad < 8:
        pad += 1
        out_file.write_text(base_text + (" a" * pad), encoding="utf-8")
        proc = subprocess.run(
            [str(tokenize_bin), "--ids", "-m", str(model_path), "-f", str(out_file)],
            env=env,
            capture_output=True,
            text=True,
            check=True,
        )
        cur_cnt = len(re.findall(r"-?\d+", proc.stdout))
    return out_file


def run_babble_once(
    spec: ModelSpec,
    mode_key: str,
    model_path: Path,
    llm_jar: Path,
    wgpu_jar: Path,
    gpu_index: int,
    vram_budget_mib: int,
) -> RunMetrics:
    use_gpu = mode_key == "java-gpu"
    cp = f"{llm_jar}:{wgpu_jar}" if use_gpu else str(llm_jar)
    cmd = [
        "java",
        "--enable-native-access=ALL-UNNAMED",
        "-Xmx4g",
        "-XX:+UseParallelGC",
    ]
    if mode_key == "java-pure":
        cmd += ["-Dbabble.tensor.backend=cpu", "-Dbabble.llm.native=false"]
    elif mode_key == "java-vnni":
        cmd += ["-Dbabble.tensor.backend=cpu", "-Dbabble.llm.native=force"]
    elif mode_key == "java-gpu":
        cmd += ["-Dbabble.tensor.backend=gpu", "-Dbabble.llm.native=force"]
    else:
        raise ValueError(f"Unexpected Babble mode: {mode_key}")

    cmd += [
        "-cp",
        cp,
        "org.babblelang.runtime.jvm.Launcher",
        "--bench",
        "--raw",
        "--model",
        str(model_path),
        "--prompt-tokens",
        str(spec.prefill_tokens),
        "--max-tokens",
        str(spec.decode_tokens),
        "--max-seq",
        str(spec.max_seq),
        "--temp",
        "0.0",
        "--top-k",
        "1",
        "--gpu-layers",
        "-1" if use_gpu else "0",
    ]
    if use_gpu and spec.oversized_vram:
        cmd += ["--vram-budget-mib", str(vram_budget_mib)]

    env = os.environ.copy()
    env["LC_ALL"] = "C"

    baseline_vram = query_total_gpu_vram_used_mib(gpu_index) if use_gpu else 0.0
    t_spawn = time.perf_counter()
    proc = subprocess.Popen(
        cmd,
        env=env,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        bufsize=1,
        start_new_session=True,
    )
    sampler = ResourceSampler(proc.pid, track_gpu=use_gpu, gpu_index=gpu_index, baseline_vram_mib=baseline_vram)
    sampler.start()

    stderr_lines: list[str] = []

    def drain_stderr() -> None:
        assert proc.stderr is not None
        for line in proc.stderr:
            stderr_lines.append(line)

    err_thread = threading.Thread(target=drain_stderr, daemon=True)
    err_thread.start()

    t_ready: float | None = None
    bench_payload: dict | None = None
    assert proc.stdout is not None
    for raw_line in proc.stdout:
        line = raw_line.strip()
        if line == "BENCH_READY" and t_ready is None:
            t_ready = time.perf_counter()
        elif line.startswith("BENCH_JSON|"):
            bench_payload = json.loads(line.split("|", 1)[1])

    rc = proc.wait()
    sampler.stop()
    err_thread.join(timeout=2.0)

    if rc != 0 or bench_payload is None:
        err_tail = "".join(stderr_lines[-30:])
        raise RuntimeError(f"Babble {mode_key} failed (rc={rc}):\n{err_tail}")

    startup_s = (t_ready - t_spawn) if t_ready is not None else (
        float(bench_payload["load_ms"]) + float(bench_payload["warmup_ms"])
    ) / 1000.0
    internal_vram_mib = float(bench_payload.get("vram_bytes", 0)) / (1024.0 * 1024.0)
    max_vram = max(sampler.max_vram_mib, internal_vram_mib) if use_gpu else 0.0

    return RunMetrics(
        startup_s=startup_s,
        load_ms=float(bench_payload["load_ms"]),
        prefill_tokens=int(bench_payload["prefill_tokens"]),
        prefill_tok_s=float(bench_payload["prefill_tok_s"]),
        decode_tokens=int(bench_payload["decode_tokens"]),
        decode_tok_s=float(bench_payload["decode_tok_s"]),
        max_anon_mib=sampler.max_anon_mib,
        max_rss_mib=sampler.max_rss_mib,
        max_vram_mib=max_vram,
    )


def run_llama_cpp_once(
    spec: ModelSpec,
    mode_key: str,
    model_path: Path,
    prompt_file: Path,
    llama_dir: Path,
    gpu_index: int,
    vulkan_device: str,
) -> RunMetrics:
    use_gpu = mode_key == "llama-gpu"
    llama_bin = llama_dir / "llama-completion"
    cmd = [
        str(llama_bin),
        "-no-cnv",
        "--simple-io",
        "--no-display-prompt",
        "-m",
        str(model_path),
        "-f",
        str(prompt_file),
        "-n",
        str(spec.decode_tokens + 1),
        "-c",
        str(spec.max_seq),
        "-ctk",
        "f32",
        "-ctv",
        "f32",
        "-fa",
        "on",
        "--ignore-eos",
        "--temp",
        "0.0",
        "--top-k",
        "1",
    ]
    if mode_key == "llama-no-repack":
        cmd += ["-ngl", "0", "-dev", "none", "--no-repack"]
    elif mode_key == "llama-repack":
        cmd += ["-ngl", "0", "-dev", "none", "--repack"]
    elif mode_key == "llama-gpu":
        cmd += ["-dev", vulkan_device, "-sm", "none", "-mg", "0"]
        if spec.oversized_vram:
            cmd += ["--fit", "on"]
        else:
            cmd += ["-ngl", "99"]
    else:
        raise ValueError(f"Unexpected llama.cpp mode: {mode_key}")

    env = os.environ.copy()
    env["LC_ALL"] = "C"
    env["LD_LIBRARY_PATH"] = f"{llama_dir}:{env.get('LD_LIBRARY_PATH', '')}"

    baseline_vram = query_total_gpu_vram_used_mib(gpu_index) if use_gpu else 0.0
    t_spawn = time.perf_counter()
    proc = subprocess.Popen(
        cmd,
        env=env,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.PIPE,
        text=True,
        bufsize=1,
        start_new_session=True,
    )
    sampler = ResourceSampler(proc.pid, track_gpu=use_gpu, gpu_index=gpu_index, baseline_vram_mib=baseline_vram)
    sampler.start()

    t_ready: float | None = None
    stderr_lines: list[str] = []
    assert proc.stderr is not None
    for line in proc.stderr:
        stderr_lines.append(line)
        if t_ready is None and "generate: n_ctx =" in line:
            t_ready = time.perf_counter()

    rc = proc.wait()
    t_exit = time.perf_counter()
    sampler.stop()

    full_err = "".join(stderr_lines)
    m_load = re.search(r"load time\s*=\s*([0-9.]+)\s*ms", full_err)
    m_pp = re.search(
        r"prompt eval time\s*=\s*([0-9.]+)\s*ms\s*/\s*(\d+)\s*tokens.*?\(\s*[0-9.]+\s*ms per token,\s*([0-9.]+)\s*tokens per second\)",
        full_err,
    )
    m_tg = re.search(
        r"(?<!prompt )eval time\s*=\s*([0-9.]+)\s*ms\s*/\s*(\d+)\s*runs.*?\(\s*[0-9.]+\s*ms per token,\s*([0-9.]+)\s*tokens per second\)",
        full_err,
    )
    m_tot = re.search(r"total time\s*=\s*([0-9.]+)\s*ms", full_err)

    # Note: llama.cpp ggml-vulkan occasionally segfaults (rc=-11) during vkDestroyDevice
    # teardown after printing the full common_perf_print block on 50 GiB hybrid MoE runs.
    if rc != 0 and not (rc == -11 and m_load and m_pp and m_tg and m_tot):
        tail = "".join(stderr_lines[-35:])
        raise RuntimeError(f"llama.cpp {mode_key} failed (rc={rc}):\n{tail}")

    if not (m_load and m_pp and m_tg):
        tail = "".join(stderr_lines[-35:])
        raise RuntimeError(f"Could not parse common_perf_print from llama.cpp {mode_key}:\n{tail}")

    load_ms = float(m_load.group(1))
    pp_tok = int(m_pp.group(2))
    pp_rate = float(m_pp.group(3))
    tg_tok = int(m_tg.group(2))
    tg_rate = float(m_tg.group(3))

    if t_ready is not None:
        startup_s = t_ready - t_spawn
    elif m_tot:
        startup_s = max(load_ms / 1000.0, (t_exit - t_spawn) - float(m_tot.group(1)) / 1000.0)
    else:
        startup_s = load_ms / 1000.0

    return RunMetrics(
        startup_s=startup_s,
        load_ms=load_ms,
        prefill_tokens=pp_tok,
        prefill_tok_s=pp_rate,
        decode_tokens=tg_tok,
        decode_tok_s=tg_rate,
        max_anon_mib=sampler.max_anon_mib,
        max_rss_mib=sampler.max_rss_mib,
        max_vram_mib=sampler.max_vram_mib if use_gpu else 0.0,
    )


def aggregate_best_of_n(
    spec: ModelSpec, mode_key: str, mode_label: str, runs: list[RunMetrics]
) -> CellResult:
    return CellResult(
        model_key=spec.key,
        mode_key=mode_key,
        mode_label=mode_label,
        status="OK",
        runs_executed=len(runs),
        startup_s=min(r.startup_s for r in runs),
        load_ms=min(r.load_ms for r in runs),
        prefill_tokens=runs[0].prefill_tokens,
        prefill_tok_s=max(r.prefill_tok_s for r in runs),
        decode_tokens=runs[0].decode_tokens,
        decode_tok_s=max(r.decode_tok_s for r in runs),
        max_anon_mib=max(r.max_anon_mib for r in runs),
        max_rss_mib=max(r.max_rss_mib for r in runs),
        max_vram_mib=max(r.max_vram_mib for r in runs),
    )


def collect_host_manifest(root: Path, llama_dir: Path, gpu_index: int) -> dict[str, str]:
    cpu_model = platform.processor() or "Unknown CPU"
    try:
        lscpu = subprocess.check_output(
            ["lscpu"], env={**os.environ, "LC_ALL": "C"}, text=True, timeout=3
        )
        for line in lscpu.splitlines():
            if line.startswith("Model name:"):
                cpu_model = line.split(":", 1)[1].strip()
                break
    except Exception:
        pass

    ram_gib = "Unknown"
    try:
        meminfo = Path("/proc/meminfo").read_text(encoding="utf-8")
        for line in meminfo.splitlines():
            if line.startswith("MemTotal:"):
                kib = int(line.split()[1])
                ram_gib = f"{kib / (1024 * 1024):.1f} GiB"
                break
    except Exception:
        pass

    gpu_desc = "None"
    try:
        out = subprocess.check_output(
            [
                "nvidia-smi",
                "-i",
                str(gpu_index),
                "--query-gpu=name,driver_version,memory.total",
                "--format=csv,noheader",
            ],
            text=True,
            timeout=3,
        ).strip()
        gpu_desc = out.splitlines()[0].strip()
    except Exception:
        pass

    java_ver = "Unknown"
    try:
        jv = subprocess.run(
            ["java", "-version"], capture_output=True, text=True, timeout=3, check=False
        )
        java_ver = (jv.stderr or jv.stdout).splitlines()[0].strip()
    except Exception:
        pass

    llama_ver = "Unknown"
    try:
        env = {
            **os.environ,
            "LC_ALL": "C",
            "LD_LIBRARY_PATH": f"{llama_dir}:{os.environ.get('LD_LIBRARY_PATH', '')}",
        }
        lv = subprocess.run(
            [str(llama_dir / "llama-completion"), "--version"],
            env=env,
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        for line in (lv.stderr + "\n" + lv.stdout).splitlines():
            if line.startswith("version:"):
                llama_ver = line.strip()
                break
    except Exception:
        pass

    git_sha = "unknown"
    try:
        git_sha = (
            subprocess.check_output(["git", "rev-parse", "--short", "HEAD"], cwd=root, text=True)
            .strip()
        )
    except Exception:
        pass

    return {
        "date": dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%d"),
        "git_sha": git_sha,
        "os": f"{platform.system()} {platform.release()} ({platform.machine()})",
        "cpu": f"{cpu_model} ({os.cpu_count() or '?'} hardware threads)",
        "ram": ram_gib,
        "gpu": gpu_desc,
        "java": java_ver,
        "llama_cpp": llama_ver,
    }


def fmt_gib(mib: float) -> str:
    if mib <= 0.5:
        return "0.00 GiB"
    return f"{mib / 1024.0:.2f} GiB"


def render_markdown_report(
    manifest: dict[str, str],
    selected_models: list[ModelSpec],
    results: dict[tuple[str, str], CellResult],
    vram_budget_mib: int,
) -> str:
    lines: list[str] = []
    lines.append("# Babble LLM vs. `llama.cpp` Benchmark Report (`BIP092`)")
    lines.append("")
    lines.append(
        "Generated by [`babble-llm/scripts/benchmark_llm.py`](scripts/benchmark_llm.py) across all "
        "three [`babble-llm`](README.md) GGUF presets and six CPU/GPU execution modes."
    )
    lines.append("")
    lines.append("## Hardware & Software Environment")
    lines.append("")
    lines.append("| Property | Value |")
    lines.append("|:---|:---|")
    lines.append(f"| **Date (UTC)** | `{manifest['date']}` (commit `{manifest['git_sha']}`) |")
    lines.append(f"| **OS / Kernel** | `{manifest['os']}` |")
    lines.append(f"| **CPU** | `{manifest['cpu']}` |")
    lines.append(f"| **System RAM** | `{manifest['ram']}` |")
    lines.append(f"| **GPU (Vulkan)** | `{manifest['gpu']}` |")
    lines.append(f"| **JDK Runtime** | `{manifest['java']}` (`-Xmx4g -XX:+UseParallelGC`) |")
    lines.append(
        f"| **`llama.cpp` Baseline** | `{manifest['llama_cpp']}` (`ubuntu-vulkan-x64`, `-ctk f32 -ctv f32 -fa on`) |"
    )
    lines.append("")
    lines.append("## Methodology")
    lines.append("")
    lines.append(
        "- **Best-of-N across fresh processes**: Each cell spawns isolated processes (`N = 3` by "
        "default) and reports best-of-N (`min` startup time, `max` prefill `tok/s`, `max` decode "
        "`tok/s`, and peak observed RAM/VRAM). A single run is misleading on `95B`, because the "
        "first `llama.cpp` Vulkan process is much slower than the next ones even when the whole "
        "checkpoint is already in the OS page cache."
    )
    lines.append(
        "- **Startup time (`s`)**: Cold OS process spawn until the model is memory-mapped, "
        "weights are repacked or uploaded to VRAM, and warmup graph compilation completes "
        "(`BENCH_READY` after `std/gpu.sync()` on Babble; `generate:` ready timestamp after "
        "default `--warmup` on `llama-completion`)."
    )
    lines.append(
        "- **Prefill & Decode (`tok/s`)**: Greedy decoding (`--temp 0.0 --top-k 1`, EOS ignored "
        "for fixed token counts) with matched `f32` KV caches (`--max-seq` / `-c`) and "
        "FlashAttention enabled on both engines (`OP_FLASH_ATTENTION` on Babble, `-fa on` on "
        "`llama.cpp`)."
    )
    lines.append(
        "- **Max RAM (`Anon Heap` / `Total RSS`)**: Sampled at `15 ms` intervals from "
        "`/proc/<pid>/status`. **Anon Heap** (`RssAnon + RssShmem`) isolates actual process heap "
        "and repacked-weight allocations from read-only OS page-cache `mmap` pages included in "
        "**Total RSS** (`VmHWM`)."
    )
    lines.append(
        f"- **Max VRAM**: Peak GPU device memory delta sampled via `nvidia-smi` (and "
        f"`std/gpu.vramUsedBytes()`). On the `49.70 GiB` `NemoChonk-95B` checkpoint (`> 16 GiB` "
        f"VRAM), Babble uses thrash-free prefix residency (`--vram-budget-mib {vram_budget_mib}`) "
        f"and `llama.cpp` uses `--fit on` pinned to discrete `Vulkan0`."
    )
    lines.append("")

    for idx, spec in enumerate(selected_models, start=1):
        first_ok = next(
            (
                results[(spec.key, mk)]
                for mk, _, _ in MODE_SPECS
                if (spec.key, mk) in results and results[(spec.key, mk)].status == "OK"
            ),
            None,
        )
        runs_n = first_ok.runs_executed if first_ok else spec.default_runs
        lines.append(f"## {idx}. {spec.title}")
        lines.append("")
        lines.append(
            f"- **Architecture**: {spec.arch_desc}\n"
            f"- **Workload**: `{spec.prefill_tokens}` prefill tokens → `{spec.decode_tokens}` "
            f"decode tokens · KV window `{spec.max_seq}` · best of `{runs_n}` process run(s)"
        )
        lines.append("")
        lines.append(
            "| Execution Mode | Startup (`s`) | Prefill (`tok/s`) | Decode (`tok/s`) | "
            "Max RAM — Anon Heap | Max RAM — Total RSS | Max VRAM |"
        )
        lines.append("|:---|---:|---:|---:|---:|---:|---:|")
        for mode_key, mode_label, _ in MODE_SPECS:
            cell = results.get((spec.key, mode_key))
            if cell is None or cell.status == "N/A":
                reason = cell.note if (cell and cell.note) else "N/A"
                lines.append(
                    f"| {mode_label} | {reason} | {reason} | {reason} | {reason} | {reason} | {reason} |"
                )
            elif cell.status != "OK":
                lines.append(
                    f"| {mode_label} | ERR | ERR | ERR | ERR | ERR | ERR |"
                )
            else:
                lines.append(
                    f"| {mode_label} | `{cell.startup_s:.2f} s` | `{cell.prefill_tok_s:.1f}` | "
                    f"`{cell.decode_tok_s:.1f}` | `{fmt_gib(cell.max_anon_mib)}` | "
                    f"`{fmt_gib(cell.max_rss_mib)}` | `{fmt_gib(cell.max_vram_mib)}` |"
                )
        lines.append("")

        # Concise per-model factual takeaways computed directly from measured cells
        b_pure = results.get((spec.key, "java-pure"))
        b_vnni = results.get((spec.key, "java-vnni"))
        b_gpu = results.get((spec.key, "java-gpu"))
        l_nr = results.get((spec.key, "llama-no-repack"))
        l_rp = results.get((spec.key, "llama-repack"))
        l_gpu = results.get((spec.key, "llama-gpu"))

        notes: list[str] = []
        if b_gpu and b_vnni and b_gpu.status == "OK" and b_vnni.status == "OK":
            ratio = b_gpu.decode_tok_s / max(0.01, b_vnni.decode_tok_s)
            if spec.oversized_vram:
                pp_ratio = b_gpu.prefill_tok_s / max(0.01, b_vnni.prefill_tok_s)
                vs_llama_pp = (
                    f", **`{b_gpu.prefill_tok_s / max(0.01, l_gpu.prefill_tok_s):.2f}x`** vs. "
                    f"`llama.cpp` Vulkan `--fit on` `{l_gpu.prefill_tok_s:.1f} tok/s`"
                    if l_gpu and l_gpu.status == "OK"
                    else ""
                )
                notes.append(
                    f"With hybrid prefix residency (`--vram-budget-mib {vram_budget_mib}`), Babble GPU "
                    f"reaches **`{b_gpu.prefill_tok_s:.1f} tok/s`** prefill "
                    f"(**`{pp_ratio:.2f}x`** vs. Babble `AVX-512 VNNI` `{b_vnni.prefill_tok_s:.1f} tok/s`"
                    f"{vs_llama_pp}) and **`{b_gpu.decode_tok_s:.1f} tok/s`** decode "
                    f"(`{ratio:.2f}x` vs. `AVX-512 VNNI` `{b_vnni.decode_tok_s:.1f} tok/s`)."
                )
            else:
                notes.append(
                    f"Babble GPU reaches **`{b_gpu.decode_tok_s:.1f} tok/s`** decode "
                    f"(**`{ratio:.2f}x`** vs. Babble `AVX-512 VNNI` `{b_vnni.decode_tok_s:.1f} tok/s`"
                    + (
                        f", **`{b_gpu.decode_tok_s / max(0.01, b_pure.decode_tok_s):.2f}x`** vs. pure `java.base`"
                        if b_pure and b_pure.status == "OK"
                        else ""
                    )
                    + ")."
                )
        if b_vnni and l_nr and l_rp and b_vnni.status == "OK" and l_nr.status == "OK" and l_rp.status == "OK":
            notes.append(
                f"On CPU without weight duplication, Babble `AVX-512 VNNI` (`{fmt_gib(b_vnni.max_anon_mib)}` "
                f"anon RAM, `{b_vnni.startup_s:.2f} s` startup) delivers "
                f"`{b_vnni.prefill_tok_s:.1f}` prefill / `{b_vnni.decode_tok_s:.1f}` decode `tok/s` "
                f"vs. `llama.cpp --no-repack` `{l_nr.prefill_tok_s:.1f}` / `{l_nr.decode_tok_s:.1f} tok/s`, "
                f"while `llama.cpp --repack` (`{l_rp.prefill_tok_s:.1f}` / `{l_rp.decode_tok_s:.1f} tok/s`) "
                f"spends `{l_rp.startup_s:.2f} s` startup and `{fmt_gib(l_rp.max_anon_mib)}` anon RAM repacking weights."
            )
        if b_gpu and l_gpu and b_gpu.status == "OK" and l_gpu.status == "OK":
            pct_pp = 100.0 * b_gpu.prefill_tok_s / max(0.01, l_gpu.prefill_tok_s)
            pct_dec = 100.0 * b_gpu.decode_tok_s / max(0.01, l_gpu.decode_tok_s)
            notes.append(
                f"On Vulkan GPU, portable WGSL (`babble-gpu-wgpu`) achieves **`{pct_pp:.0f}%`** of "
                f"`llama.cpp` `ggml-vulkan` prefill throughput (`{b_gpu.prefill_tok_s:.1f}` vs. "
                f"`{l_gpu.prefill_tok_s:.1f} tok/s`) and **`{pct_dec:.0f}%`** of decode throughput "
                f"(`{b_gpu.decode_tok_s:.1f}` vs. `{l_gpu.decode_tok_s:.1f} tok/s`) with "
                f"`{b_gpu.startup_s:.2f} s` vs. `{l_gpu.startup_s:.2f} s` cold startup."
            )
        if notes:
            for n in notes:
                lines.append(f"- {n}")
            lines.append("")

    lines.append("## Reproducing")
    lines.append("")
    lines.append("```bash")
    lines.append("# Full 3-model x 6-mode benchmark suite (auto-builds JARs and caches llama.cpp b13743)")
    lines.append("python3 babble-llm/scripts/benchmark_llm.py --download")
    lines.append("")
    lines.append("# Quick single-run smoke pass on Qwen-1.5B")
    lines.append("python3 babble-llm/scripts/benchmark_llm.py --models qwen-1.5b --runs 1")
    lines.append("```")
    lines.append("")
    return "\n".join(lines)


def parse_args() -> argparse.Namespace:
    p = argparse.ArgumentParser(description="Benchmark babble-llm vs. llama.cpp across 3 models and 6 modes.")
    p.add_argument(
        "--models",
        default=",".join(m.key for m in MODELS),
        help="Comma-separated model keys (qwen-1.5b,llama-8b,nemochonk-95b)",
    )
    p.add_argument(
        "--modes",
        default=",".join(k for k, _, _ in MODE_SPECS),
        help="Comma-separated mode keys (java-pure,java-vnni,java-gpu,llama-no-repack,llama-repack,llama-gpu)",
    )
    p.add_argument(
        "--runs",
        type=int,
        default=0,
        help="Override repetition count per cell (default: 3)",
    )
    p.add_argument(
        "--output",
        default=str(repo_root() / "babble-llm" / "BENCHMARKS.md"),
        help="Output Markdown report path",
    )
    p.add_argument("--json-output", default="", help="Optional raw JSON output path")
    p.add_argument("--llama-dir", default="", help="Directory containing llama-completion binary")
    p.add_argument("--llama-tag", default=LLAMA_CPP_DEFAULT_TAG, help="ggml-org/llama.cpp release tag")
    p.add_argument("--vulkan-device", default="Vulkan0", help="llama.cpp Vulkan device name (default: Vulkan0)")
    p.add_argument("--gpu-index", type=int, default=0, help="nvidia-smi GPU index (default: 0)")
    p.add_argument(
        "--vram-budget-mib",
        type=int,
        default=14336,
        help="Advisory Babble VRAM budget in MiB for oversized models (default: 14336)",
    )
    p.add_argument("--download", action="store_true", help="Auto-download missing GGUF preset files")
    p.add_argument("--build", action="store_true", help="Force rebuild of babble-gpu-wgpu and babble-llm")
    p.add_argument(
        "--resume",
        action="store_true",
        help="Reload completed OK cells from --json-output before running remaining cells",
    )
    p.add_argument(
        "--allow-gpu-contention",
        action="store_true",
        help="Proceed with GPU modes even if nvidia-smi reports active GPU contention",
    )
    p.add_argument("--skip-spotless", action="store_true", help="Skip mvn spotless:apply on generated Markdown")
    return p.parse_args()


def main() -> int:
    args = parse_args()
    root = repo_root()

    wanted_models = {k.strip() for k in args.models.split(",") if k.strip()}
    selected_models = [m for m in MODELS if m.key in wanted_models]
    if not selected_models:
        raise SystemExit(f"No matching models in --models={args.models}")

    wanted_modes = {k.strip() for k in args.modes.split(",") if k.strip()}
    selected_modes = [(k, lbl, g) for k, lbl, g in MODE_SPECS if k in wanted_modes]
    if not selected_modes:
        raise SystemExit(f"No matching modes in --modes={args.modes}")

    if any(is_gpu for _, _, is_gpu in selected_modes) and not args.allow_gpu_contention:
        verify_gpu_uncontended(args.gpu_index)

    llm_jar, wgpu_jar = ensure_babble_jars(root, force_build=args.build)
    llama_dir = ensure_llama_cpp(args.llama_dir or None, args.llama_tag)
    manifest = collect_host_manifest(root, llama_dir, args.gpu_index)

    results: dict[tuple[str, str], CellResult] = {}
    if args.resume and args.json_output:
        resume_path = Path(args.json_output).resolve()
        if resume_path.is_file():
            saved = json.loads(resume_path.read_text(encoding="utf-8"))
            for row in saved.get("results", []):
                cell = CellResult(**row)
                if cell.status == "OK":
                    results[(cell.model_key, cell.mode_key)] = cell
            print(
                f"[resume] Loaded {len(results)} completed cell(s) from {resume_path}",
                file=sys.stderr,
            )

    with tempfile.TemporaryDirectory(prefix="babble-llm-bench-") as tmp:
        work_dir = Path(tmp)
        for spec in selected_models:
            model_path = ensure_model_file(spec, llm_jar, allow_download=args.download)
            prompt_file = build_calibrated_prompt_file(
                llama_dir, model_path, spec.prefill_tokens, work_dir
            )
            n_runs = args.runs if args.runs > 0 else spec.default_runs

            for mode_key, mode_label, _ in selected_modes:
                if (spec.key, mode_key) in results and results[(spec.key, mode_key)].status == "OK":
                    c = results[(spec.key, mode_key)]
                    print(
                        f"[resume] {spec.key} | {mode_key}: startup={c.startup_s:.2f}s  "
                        f"prefill={c.prefill_tok_s:.1f}  decode={c.decode_tok_s:.1f}",
                        file=sys.stderr,
                        flush=True,
                    )
                    continue
                if mode_key == "java-pure" and not spec.allow_pure_java:
                    print(
                        f"[skip] {spec.key} / {mode_key}: N/A (pure java.base skipped on 50 GiB 95B)",
                        file=sys.stderr,
                    )
                    results[(spec.key, mode_key)] = CellResult(
                        model_key=spec.key,
                        mode_key=mode_key,
                        mode_label=mode_label,
                        status="N/A",
                        note="N/A",
                    )
                    continue

                run_list: list[RunMetrics] = []
                for r_idx in range(1, n_runs + 1):
                    print(
                        f"[bench] {spec.key} | {mode_key} | run {r_idx}/{n_runs} ...",
                        file=sys.stderr,
                        flush=True,
                    )
                    if mode_key.startswith("java-"):
                        m = run_babble_once(
                            spec,
                            mode_key,
                            model_path,
                            llm_jar,
                            wgpu_jar,
                            args.gpu_index,
                            args.vram_budget_mib,
                        )
                    else:
                        m = run_llama_cpp_once(
                            spec,
                            mode_key,
                            model_path,
                            prompt_file,
                            llama_dir,
                            args.gpu_index,
                            args.vulkan_device,
                        )
                    print(
                        f"        -> startup={m.startup_s:.2f}s  prefill={m.prefill_tok_s:.1f} tok/s "
                        f"({m.prefill_tokens}t)  decode={m.decode_tok_s:.1f} tok/s ({m.decode_tokens}t)  "
                        f"anon={fmt_gib(m.max_anon_mib)}  rss={fmt_gib(m.max_rss_mib)}  "
                        f"vram={fmt_gib(m.max_vram_mib)}",
                        file=sys.stderr,
                        flush=True,
                    )
                    run_list.append(m)

                results[(spec.key, mode_key)] = aggregate_best_of_n(
                    spec, mode_key, mode_label, run_list
                )
                if args.json_output:
                    json_path = Path(args.json_output).resolve()
                    json_path.parent.mkdir(parents=True, exist_ok=True)
                    json_path.write_text(
                        json.dumps(
                            {"manifest": manifest, "results": [asdict(v) for v in results.values()]},
                            indent=2,
                        )
                        + "\n",
                        encoding="utf-8",
                    )

    out_path = Path(args.output).resolve()
    out_path.parent.mkdir(parents=True, exist_ok=True)
    report_md = render_markdown_report(manifest, selected_models, results, args.vram_budget_mib)
    out_path.write_text(report_md, encoding="utf-8")
    print(f"[done] Wrote Markdown report -> {out_path}", file=sys.stderr)

    if args.json_output:
        json_path = Path(args.json_output).resolve()
        json_path.parent.mkdir(parents=True, exist_ok=True)
        payload = {
            "manifest": manifest,
            "results": [asdict(v) for v in results.values()],
        }
        json_path.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")
        print(f"[done] Wrote JSON results -> {json_path}", file=sys.stderr)

    if not args.skip_spotless:
        try:
            rel_out = out_path.relative_to(root)
            subprocess.run(
                [
                    "mvn",
                    "-q",
                    "spotless:apply",
                    f"-DspotlessFiles=.*{re.escape(str(rel_out))}",
                ],
                cwd=root,
                check=False,
            )
        except ValueError:
            pass

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
