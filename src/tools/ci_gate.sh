#!/usr/bin/env bash
# Local parallel CI gate aligned with .github/workflows/maven.yml.
#
# By default this script runs the fast local iteration gate on the host
# toolchain (skipping container startup, JaCoCo instrumentation/reporting,
# redundant -O0/-O2 unit runs, -O0 batest, and wasm-O2 batest) to catch ~90%
# of regressions quickly:
#   - Phase 1: file-size audit, BIP consistency check, Spotless check, full reactor install (-DskipTests),
#              and Babble formatter check
#   - Phase 2: 6 parallel test jobs with wider per-JVM JUnit thread budgets:
#       * unit-modules           (runtime, core, backend-jvm, backend-wasm, syntax, lsp, crib, maven-plugin)
#       * unit-compiler-jvm-O1   (cli + tests, compile -O1 + verify)
#       * batest-interpreter     (all .batest.md specs, no JaCoCo)
#       * batest-compiler-jvm-O1 (all .batest.md specs, -O1 + verify, no JaCoCo)
#       * batest-compiler-jvm-O2 (all .batest.md specs, -O2 + verify, no JaCoCo)
#       * batest-compiler-wasm-O1 (portable .batest.md specs on Wasm 3.0)
#
# Pass --full (or --coverage) for the full GitHub CI parity gate inside the
# cached babble-ci:jdk25-node24 container: all 12 parallel test jobs + the
# 7-scope JaCoCo coverage gate (>= 80% from .batest.md alone, >= 90% combined
# with the Java unit-test shard), 4-way behavioral parity gate, and BIP067
# engine gate over the recorded JVM + Wasm engines. On hosts
# with <= 2 CPUs, --full automatically delegates to GitHub Actions via
# `gh workflow run maven.yml --ref <branch>` + `gh run watch` (pass --local
# to force local execution, or --github to delegate explicitly from any host).
#
# Usage:
#   ./src/tools/ci_gate.sh [options]
#
# Options:
#   --full, --coverage   Run the full CI parity gate: cached JDK 25 + Node 24 container
#                        (unless --host is also passed), all 12 parallel jobs (4 unit modes,
#                        4 JVM batest modes with JaCoCo, Wasm -O0/-O1/-O2 with JaCoCo,
#                        unit-coverage), and Phase 3 7-scope JaCoCo coverage, 4-way parity,
#                        and BIP067 engine gate.
#   --fast               Fast local mode without JaCoCo/Phase 3 [default]. When combined with
#                        --full, runs all 11 non-coverage jobs (all 4 unit modes, 4 JVM batest
#                        modes, and Wasm -O0/-O1/-O2) without JaCoCo instrumentation/reporting.
#   --host               Run natively on the host toolchain (--no-container) [default for fast mode].
#   --container          Run inside the CI-parity container (JDK 25 + Maven 3.9 + Node 24)
#                        using podman (preferred) or docker, building/caching babble-ci:jdk25-node24
#                        [default for --full].
#   --github             Delegate the full CI gate to GitHub Actions (`gh workflow run` + `gh run watch`),
#                        even on hosts with > 2 CPUs (--remote).
#   --local              Force running --full locally even on hosts with <= 2 CPUs (--force-local).
#   --no-watch           When delegating to GitHub Actions, return after dispatching without watching.
#   --workflow <file>    GitHub Actions workflow to dispatch when delegating (default: maven.yml).
#   --ref <branch>       Git branch/ref to dispatch when delegating (default: current branch).
#   --rebuild-image      Force rebuilding the CI container image (implies --container).
#   --batest-filter <pat> Run only JVM + Wasm batest matching <pat> (no coverage gate).
#   --test <pat>         Run only Java unit test class(es)/method(s) matching <pat> (implies
#                        --unit-only unless --batest-filter is also given; no coverage gate).
#   --mode <modes>       Comma-separated subset of modes to run: interpret, O0, O1, O2, wasm-O0,
#                        wasm-O1, wasm-O2 (aliases: jvm, wasm). Great for tight inner-loop
#                        iteration (e.g., --mode wasm-O1 --batest-filter foo).
#   --modules <pl>       Comma-separated Maven reactor modules for Phase 1 build (and --test),
#                        e.g. --modules babble-core,babble-tests (skips full 10-module install).
#   --skip-build         Skip Phase 1 build/Spotless/Babblefmt/file-size/BIP checks (reuse compiled jars).
#   --skip-spotless      Skip Spotless, Babblefmt, file-size and BIP checks during Phase 1 for faster inner-loop builds.
#   --report-only        Skip Phase 1 and Phase 2 and re-run Phase 3 batest-report on existing
#                        JaCoCo .exec and shard files (preserves target/jacoco-*.exec).
#   --inspect <classes>  Pass -Dbatest.inspect=<classes> to Phase 3 batest-report (prints full
#                        per-class uncovered line/branch report; with --report-only, sets gate
#                        thresholds to 0 so inspection always succeeds).
#   --unit-only          Run only Java unit tests in parallel (single pass across all modules in
#                        fast mode, or all 4 modes with --full; skips batest).
#   --batest-only        Run only batest in parallel (interpret, O1, O2, wasm-O1 in fast mode;
#                        all 4 JVM modes with JaCoCo + Wasm O0/O1/O2 + unit-coverage + Phase 3
#                        coverage & engine gate with --full).
#   --coverage-scope <scopes>
#                        Hill-climb a single (or comma-separated) JaCoCo coverage scope(s):
#                        interpreter, compiler (O0), optimizer (opt/O1), optimizerO2 (opt-O2/O2),
#                        frontEnd, sharedRuntime (runtime), stdlib (alias: --scope). Runs only
#                        the required JaCoCo batest mode(s) (+ unit-coverage if missing or stale),
#                        then enforces the gate on the selected scope(s) only.
#   --refresh-unit-coverage
#                        With --coverage-scope, force re-running unit-coverage even when
#                        babble-tests/target/jacoco-unit.exec is newer than babble-*/src.
#   --plugin-its         Run babble-maven-plugin invoker integration tests (standalone unless
#                        combined with --full/--unit-only/--batest-only/--mode).
#   --dogfood            Build and verify standalone dogfood projects: examples/raytracer
#                        (JVM + Wasm scene.ppm byte identity + wasm_canvas smoke),
#                        examples/doom (Wasm selftest + index.html CSP smoke),
#                        examples/babblebabble, babble-llm, and babble-zstd (standalone unless
#                        combined with --full/--unit-only/--batest-only/--mode).
#   --no-auto-dogfood    Disable automatic standalone dogfood / plugin-IT / vscode / formal
#                        inclusion when default broad gate runs detect changes under examples/,
#                        babble-llm/, babble-zstd/, babble-syntax/, babble-lsp/, editors/vscode/,
#                        formal/, or babble-maven-plugin/.
#   --formal             Run Lean 4 proofs, kernel axiom audit, Babble Core / Featherweight
#                        ratchets, Z3 SMT suite (./formal/verify.sh), and record Lean BIP067
#                        outcomes (standalone unless combined with other job flags).
#   --babblebabble-engines
#                        Record BIP067 outcomes for interpreter-babble-jvm-o2 and
#                        interpreter-babble-wasm-o2 (standalone unless combined with other flags).
#   --engine-gate        Record BIP067 outcomes and enforce BatestEngineGate in Phase 3.
#                        Standalone runs all 11 engines (4 JVM, 3 Wasm, 2 babblebabble, 2 Lean
#                        when lake is available); combine with --mode, --formal,
#                        --babblebabble-engines, and/or --batest-filter to judge a subset.
#   --vscode             Run editors/vscode typecheck, build, license check, and WasmGC LSP tests
#                        matching CI's vscode-and-wasm-lsp job (standalone unless combined).
#   --jdk27-canary       Run CI's JDK 27 JEP 500 canary (--illegal-final-field-mutation=deny)
#                        on host JDK 27+ (standalone unless combined).
#   --require-browser    Require headless Chrome/Chromium for raytracer, doom, and babblebabble
#                        CSP smoke checks (default: auto-enabled whenever Chromium is detected).
#   --no-require-browser Do not pass --require-browser / -Dbabble.requireBrowser=true even when
#                        Chromium is detected.
#   --skip-wasm          Skip WasmBatestTestCase and WasmCompilerTestCase (useful on host Node < 24).
#   --protect-batest     Fail if babble-tests/src/test/batest has any working-tree or branch diff vs origin/master.
#   --argon, --raytracer Build and render examples/raytracer/raytracer_ppm.ba and check
#                        byte-for-byte identity against examples/raytracer/assets/scene.ppm
#                        plus wasm_canvas.html smoke check (standalone unless combined with
#                        --full/--unit-only/--batest-only/--mode).
#   --format-apply       Run `mvn spotless:apply` before the build gate.
#   --jobs <N>           Max concurrent Maven test JVMs (default: auto from CPU count, up to queued jobs).
#   --threads <T>        JUnit Jupiter threads per test JVM (default: auto = CPUS / jobs).
#   --heap <MB>          Max heap (-Xmx) per test JVM in MiB (default: auto from RAM, 768..2048).
#   --keep-going         Continue running remaining parallel jobs after a job fails (default:
#                        fail-fast and terminate sibling jobs on first failure).
#   --quiet-report       Do not print the full batest coverage report on success.
#   -h, --help           Show this help message.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd -P)"
cd "${REPO_ROOT}"

# ------------------------------------------------------------------ defaults
USER_CONTAINER=""
FULL_MODE=0
DELEGATE_GITHUB=0
FORCE_LOCAL=0
GH_WATCH=1
GH_WORKFLOW="${BABBLE_CI_WORKFLOW:-maven.yml}"
GH_REF=""
GH_WATCH_INTERVAL="${BABBLE_CI_WATCH_INTERVAL:-15}"
MIN_LOCAL_CPUS="${BABBLE_CI_MIN_LOCAL_CPUS:-3}"
REBUILD_IMAGE=0
FAST_MODE=0
BATEST_FILTER=""
UNIT_TEST_FILTER=""
MODE_FILTER=""
BUILD_MODULES=""
SKIP_BUILD=0
SKIP_SPOTLESS=0
REPORT_ONLY=0
INSPECT_CLASSES=""
UNIT_ONLY=0
BATEST_ONLY=0
COVERAGE_SCOPES=""
REFRESH_UNIT_COVERAGE=0
RUN_PLUGIN_ITS=0
RUN_DOGFOOD=0
RUN_DOOM=0
RUN_BABBLEBABBLE=0
RUN_BABBLEBABBLE_ENGINES=0
RUN_FORMAL=0
RUN_ENGINE_GATE=0
RUN_VSCODE=0
RUN_JDK27_CANARY=0
RUN_GPU_WGPU=0
RUN_LLM=0
RUN_ZSTD=0
AUTO_DOGFOOD=1
REQUIRE_BROWSER="auto"
SKIP_WASM=0
PROTECT_BATEST=0
RUN_ARGON=0
FORMAT_APPLY=0
FAIL_FAST=1
QUIET_REPORT=0
USER_JOBS=""
USER_THREADS=""
USER_HEAP_MB=""
IMAGE_NAME="${BABBLE_CI_IMAGE:-babble-ci:jdk25-node24}"
IN_CONTAINER="${BABBLE_CI_IN_CONTAINER:-0}"

FORWARD_ARGS=()

usage() {
    sed -n '2,/^$/p' "${BASH_SOURCE[0]}" | sed '/^$/d; s/^# \{0,1\}//'
}

while [[ $# -gt 0 ]]; do
    case "$1" in
        --full|--coverage)
            FULL_MODE=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --container|--podman|--docker)
            USER_CONTAINER=1
            shift
            ;;
        --host|--no-container)
            USER_CONTAINER=0
            shift
            ;;
        --github|--remote)
            DELEGATE_GITHUB=1
            shift
            ;;
        --local|--force-local)
            FORCE_LOCAL=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --no-watch)
            GH_WATCH=0
            shift
            ;;
        --workflow)
            if [[ $# -lt 2 ]]; then
                echo "Error: --workflow requires a workflow file or name" >&2
                exit 2
            fi
            GH_WORKFLOW="$2"
            shift 2
            ;;
        --ref)
            if [[ $# -lt 2 ]]; then
                echo "Error: --ref requires a branch or ref argument" >&2
                exit 2
            fi
            GH_REF="$2"
            shift 2
            ;;
        --rebuild-image)
            USER_CONTAINER=1
            REBUILD_IMAGE=1
            shift
            ;;
        --fast)
            FAST_MODE=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --batest-filter)
            if [[ $# -lt 2 ]]; then
                echo "Error: --batest-filter requires a pattern argument" >&2
                exit 2
            fi
            BATEST_FILTER="$2"
            FORWARD_ARGS+=("$1" "$2")
            shift 2
            ;;
        --test)
            if [[ $# -lt 2 ]]; then
                echo "Error: --test requires a test class/method pattern argument" >&2
                exit 2
            fi
            if [[ -n "${UNIT_TEST_FILTER}" ]]; then
                UNIT_TEST_FILTER="${UNIT_TEST_FILTER},$2"
            else
                UNIT_TEST_FILTER="$2"
            fi
            FORWARD_ARGS+=("$1" "$2")
            shift 2
            ;;
        --mode)
            if [[ $# -lt 2 ]]; then
                echo "Error: --mode requires a comma-separated list of modes (interpret,O0,O1,O2,wasm-O0,wasm-O1,wasm-O2,jvm,wasm)" >&2
                exit 2
            fi
            if [[ -n "${MODE_FILTER}" ]]; then
                MODE_FILTER="${MODE_FILTER},$2"
            else
                MODE_FILTER="$2"
            fi
            FORWARD_ARGS+=("$1" "$2")
            shift 2
            ;;
        --modules)
            if [[ $# -lt 2 ]]; then
                echo "Error: --modules requires a comma-separated Maven module list" >&2
                exit 2
            fi
            BUILD_MODULES="$2"
            FORWARD_ARGS+=("$1" "$2")
            shift 2
            ;;
        --skip-build)
            SKIP_BUILD=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --skip-spotless)
            SKIP_SPOTLESS=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --report-only)
            REPORT_ONLY=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --inspect)
            if [[ $# -lt 2 ]]; then
                echo "Error: --inspect requires a comma-separated list of class names" >&2
                exit 2
            fi
            INSPECT_CLASSES="$2"
            FORWARD_ARGS+=("$1" "$2")
            shift 2
            ;;
        --unit-only)
            UNIT_ONLY=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --batest-only)
            BATEST_ONLY=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --coverage-scope|--scope)
            if [[ $# -lt 2 ]]; then
                echo "Error: $1 requires a comma-separated scope list (interpreter,compiler,optimizer,optimizerO2,frontEnd,sharedRuntime,stdlib)" >&2
                exit 2
            fi
            if [[ -n "${COVERAGE_SCOPES}" ]]; then
                COVERAGE_SCOPES="${COVERAGE_SCOPES},$2"
            else
                COVERAGE_SCOPES="$2"
            fi
            FORWARD_ARGS+=("$1" "$2")
            shift 2
            ;;
        --refresh-unit-coverage)
            REFRESH_UNIT_COVERAGE=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --plugin-its)
            RUN_PLUGIN_ITS=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --dogfood)
            RUN_DOGFOOD=1
            RUN_ARGON=1
            RUN_DOOM=1
            RUN_BABBLEBABBLE=1
            RUN_GPU_WGPU=1
            RUN_LLM=1
            RUN_ZSTD=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --gpu-wgpu)
            RUN_GPU_WGPU=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --doom)
            RUN_DOOM=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --no-auto-dogfood)
            AUTO_DOGFOOD=0
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --formal)
            RUN_FORMAL=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --babblebabble-engines)
            RUN_BABBLEBABBLE_ENGINES=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --engine-gate)
            RUN_ENGINE_GATE=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --vscode)
            RUN_VSCODE=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --jdk27-canary)
            RUN_JDK27_CANARY=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --require-browser)
            REQUIRE_BROWSER=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --no-require-browser)
            REQUIRE_BROWSER=0
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --skip-wasm)
            SKIP_WASM=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --protect-batest)
            PROTECT_BATEST=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --argon|--raytracer)
            RUN_ARGON=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --format-apply)
            FORMAT_APPLY=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --jobs)
            USER_JOBS="$2"
            FORWARD_ARGS+=("$1" "$2")
            shift 2
            ;;
        --threads)
            USER_THREADS="$2"
            FORWARD_ARGS+=("$1" "$2")
            shift 2
            ;;
        --heap)
            USER_HEAP_MB="$2"
            FORWARD_ARGS+=("$1" "$2")
            shift 2
            ;;
        --fail-fast)
            FAIL_FAST=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --keep-going|--no-fail-fast)
            FAIL_FAST=0
            FORWARD_ARGS+=("$1")
            shift
            ;;
        --quiet-report)
            QUIET_REPORT=1
            FORWARD_ARGS+=("$1")
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            echo "Error: unknown option: $1" >&2
            usage >&2
            exit 2
            ;;
    esac
done

if [[ "${UNIT_ONLY}" -eq 1 && "${BATEST_ONLY}" -eq 1 ]]; then
    echo "Error: --unit-only and --batest-only are mutually exclusive" >&2
    exit 2
fi

if [[ "${REPORT_ONLY}" -eq 1 && ( "${UNIT_ONLY}" -eq 1 || "${BATEST_ONLY}" -eq 1 || -n "${BATEST_FILTER}" || -n "${UNIT_TEST_FILTER}" || -n "${MODE_FILTER}" || -n "${COVERAGE_SCOPES}" || "${RUN_PLUGIN_ITS}" -eq 1 || "${RUN_DOGFOOD}" -eq 1 || "${RUN_ARGON}" -eq 1 || "${RUN_DOOM}" -eq 1 || "${RUN_FORMAL}" -eq 1 || "${RUN_BABBLEBABBLE_ENGINES}" -eq 1 || "${RUN_ENGINE_GATE}" -eq 1 || "${RUN_VSCODE}" -eq 1 || "${RUN_JDK27_CANARY}" -eq 1 ) ]]; then
    echo "Error: --report-only cannot be combined with --unit-only, --batest-only, --batest-filter, --test, --mode, --coverage-scope, --plugin-its, --dogfood, --argon, --doom, --formal, --babblebabble-engines, --engine-gate, --vscode, or --jdk27-canary" >&2
    exit 2
fi

if [[ -n "${COVERAGE_SCOPES}" && ( "${FAST_MODE}" -eq 1 || "${UNIT_ONLY}" -eq 1 || -n "${BATEST_FILTER}" || -n "${UNIT_TEST_FILTER}" || -n "${MODE_FILTER}" || "${RUN_ENGINE_GATE}" -eq 1 ) ]]; then
    echo "Error: --coverage-scope cannot be combined with --fast, --unit-only, --batest-filter, --test, --mode, or --engine-gate" >&2
    exit 2
fi

if [[ "${RUN_ENGINE_GATE}" -eq 1 && "${UNIT_ONLY}" -eq 1 && "${RUN_FORMAL}" -eq 0 && "${RUN_BABBLEBABBLE_ENGINES}" -eq 0 ]]; then
    echo "Error: --engine-gate cannot be combined with --unit-only (unless --formal or --babblebabble-engines is also specified)" >&2
    exit 2
fi

if [[ -n "${UNIT_TEST_FILTER}" && "${BATEST_ONLY}" -eq 1 ]]; then
    echo "Error: --test and --batest-only are mutually exclusive" >&2
    exit 2
fi

if [[ "${DELEGATE_GITHUB}" -eq 1 && "${FORCE_LOCAL}" -eq 1 ]]; then
    echo "Error: --github and --local are mutually exclusive" >&2
    exit 2
fi

IS_NARROWED=0
if [[ "${FAST_MODE}" -eq 1 || "${UNIT_ONLY}" -eq 1 || "${BATEST_ONLY}" -eq 1 || -n "${BATEST_FILTER}" || -n "${UNIT_TEST_FILTER}" || -n "${MODE_FILTER}" || -n "${COVERAGE_SCOPES}" || "${RUN_PLUGIN_ITS}" -eq 1 || "${RUN_DOGFOOD}" -eq 1 || "${RUN_GPU_WGPU}" -eq 1 || "${RUN_FORMAL}" -eq 1 || "${RUN_BABBLEBABBLE_ENGINES}" -eq 1 || "${RUN_ENGINE_GATE}" -eq 1 || "${RUN_VSCODE}" -eq 1 || "${RUN_JDK27_CANARY}" -eq 1 || -n "${BUILD_MODULES}" || "${SKIP_BUILD}" -eq 1 || "${SKIP_SPOTLESS}" -eq 1 || "${REPORT_ONLY}" -eq 1 ]]; then
    IS_NARROWED=1
fi

# Effective coverage/full-gate flags:
# - Default (no --full and no --coverage-scope) runs fast local mode on the host without JaCoCo/Phase 3.
# - --coverage-scope runs only the required JaCoCo batest mode(s) (+ unit-coverage if missing/stale)
#   and Phase 3 scoped to those coverage scopes.
# - --full (without --fast or narrowing filters) enables container default, all 11
#   jobs, JaCoCo instrumentation, and Phase 3 coverage & parity reporting.
RUN_COVERAGE=0
if [[ -n "${COVERAGE_SCOPES}" ]]; then
    RUN_COVERAGE=1
elif [[ "${FULL_MODE}" -eq 1 && "${FAST_MODE}" -eq 0 && "${UNIT_ONLY}" -eq 0 && -z "${BATEST_FILTER}" && -z "${UNIT_TEST_FILTER}" && -z "${MODE_FILTER}" && "${REPORT_ONLY}" -eq 0 ]]; then
    RUN_COVERAGE=1
fi

IS_FULL_GATE=0
if [[ "${FULL_MODE}" -eq 1 && "${IS_NARROWED}" -eq 0 ]]; then
    IS_FULL_GATE=1
fi

if [[ -n "${USER_CONTAINER}" ]]; then
    USE_CONTAINER="${USER_CONTAINER}"
elif [[ "${FULL_MODE}" -eq 1 && "${REPORT_ONLY}" -eq 0 ]]; then
    USE_CONTAINER=1
else
    USE_CONTAINER=0
fi

if [[ "${DELEGATE_GITHUB}" -eq 1 && "${IS_NARROWED}" -eq 1 ]]; then
    echo "Error: --github always runs the full GitHub Actions workflow and cannot be combined with narrowed/inner-loop options" >&2
    exit 2
fi

# ------------------------------------------------------------------ formatting helpers
if [[ -t 1 ]]; then
    C_BOLD=$'\033[1m'
    C_GREEN=$'\033[32m'
    C_RED=$'\033[31m'
    C_YELLOW=$'\033[33m'
    C_CYAN=$'\033[36m'
    C_RESET=$'\033[0m'
else
    C_BOLD="" C_GREEN="" C_RED="" C_YELLOW="" C_CYAN="" C_RESET=""
fi

now_s() {
    date +%s
}

fmt_duration() {
    local secs="$1"
    if (( secs >= 60 )); then
        printf "%dm%02ds" $((secs / 60)) $((secs % 60))
    else
        printf "%ds" "${secs}"
    fi
}

banner() {
    echo ""
    echo "${C_BOLD}${C_CYAN}==> $*${C_RESET}"
}

detect_cpus() {
    if command -v nproc >/dev/null 2>&1; then
        nproc
    elif command -v sysctl >/dev/null 2>&1; then
        sysctl -n hw.ncpu
    else
        echo 4
    fi
}

detect_ram_mb() {
    if [[ -r /proc/meminfo ]]; then
        awk '/^MemTotal:/ { printf "%d\n", $2 / 1024 }' /proc/meminfo
    elif command -v sysctl >/dev/null 2>&1; then
        local bytes
        bytes="$(sysctl -n hw.memsize 2>/dev/null || echo 8589934592)"
        echo $(( bytes / 1024 / 1024 ))
    else
        echo 8192
    fi
}

check_protect_batest() {
    banner "Phase 0: Protecting babble-tests/src/test/batest"
    git config --global --add safe.directory "${REPO_ROOT}" >/dev/null 2>&1 || true
    local wt_diff br_diff=""
    wt_diff="$(git status --porcelain -- babble-tests/src/test/batest)"
    if git rev-parse --verify origin/master >/dev/null 2>&1; then
        br_diff="$(git diff --name-only origin/master..HEAD -- babble-tests/src/test/batest)"
    fi
    if [[ -n "${wt_diff}" || -n "${br_diff}" ]]; then
        echo "${C_RED}FAILED: babble-tests/src/test/batest was modified!${C_RESET}" >&2
        [[ -n "${wt_diff}" ]] && echo "${wt_diff}" >&2
        [[ -n "${br_diff}" ]] && echo "${br_diff}" >&2
        exit 1
    fi
    echo "${C_GREEN}✓${C_RESET} babble-tests/src/test/batest is untouched"
}

run_github_ci_gate() {
    local reason="$1"
    if [[ "${PROTECT_BATEST}" -eq 1 ]]; then
        check_protect_batest
    fi
    if [[ "${FORMAT_APPLY}" -eq 1 ]]; then
        echo "Error: --format-apply modifies local files and cannot be combined with GitHub Actions delegation; apply formatting, commit, and push first." >&2
        exit 2
    fi
    if ! command -v gh >/dev/null 2>&1; then
        echo "Error: gh CLI is required to delegate CI to GitHub Actions (pass --local to run locally)." >&2
        exit 1
    fi
    if ! gh auth status >/dev/null 2>&1; then
        echo "Error: gh CLI is not authenticated; sign in to GitHub or pass --local to run locally." >&2
        exit 1
    fi

    local current_branch=""
    current_branch="$(git symbolic-ref --short HEAD 2>/dev/null || true)"
    local target_ref="${GH_REF:-${current_branch}}"
    if [[ -z "${target_ref}" ]]; then
        echo "Error: detached HEAD; checkout a branch or pass --ref <branch> when delegating to GitHub Actions." >&2
        exit 2
    fi

    if [[ -z "${GH_REF}" || "${target_ref}" == "${current_branch}" ]]; then
        if [[ -n "$(git status --porcelain)" ]]; then
            echo "Error: working tree has uncommitted changes; commit and push before delegating CI to GitHub Actions (or pass --local)." >&2
            exit 1
        fi
    fi

    local head_sha=""
    head_sha="$(git rev-parse HEAD)"
    local remote_sha=""
    remote_sha="$(git ls-remote origin "refs/heads/${target_ref}" "refs/tags/${target_ref}" 2>/dev/null | awk 'NR==1 {print $1}')"
    if [[ -z "${remote_sha}" ]]; then
        echo "Error: ref '${target_ref}' is not pushed to origin; run 'git push -u origin ${target_ref}' first (or pass --local)." >&2
        exit 1
    fi

    if [[ -z "${GH_REF}" || "${target_ref}" == "${current_branch}" ]]; then
        if [[ "${remote_sha}" != "${head_sha}" ]]; then
            echo "Error: local HEAD (${head_sha:0:8}) differs from origin/${target_ref} (${remote_sha:0:8}); push your commits before delegating CI to GitHub Actions." >&2
            exit 1
        fi
    fi

    echo "${C_BOLD}Babble CI Gate (GitHub Actions delegation)${C_RESET}"
    echo "  Reason:   ${reason}"
    echo "  Workflow: ${GH_WORKFLOW}"
    echo "  Ref:      ${target_ref} (${remote_sha:0:8})"
    if [[ "${RUN_ARGON}" -eq 1 ]]; then
        echo "${C_YELLOW}  Note:     --argon is not part of ${GH_WORKFLOW}; run the raytracer byte-for-byte check separately if needed.${C_RESET}"
    fi

    banner "Dispatching ${GH_WORKFLOW} on ref ${target_ref}"
    local dispatch_start dispatch_out
    dispatch_start="$(now_s)"
    if ! dispatch_out="$(gh workflow run "${GH_WORKFLOW}" --ref "${target_ref}" 2>&1)"; then
        echo "${C_RED}Error: gh workflow run failed :${C_RESET}" >&2
        echo "${dispatch_out}" >&2
        exit 1
    fi
    [[ -n "${dispatch_out}" ]] && echo "${dispatch_out}"

    local run_url="" run_id=""
    run_url="$(printf '%s\n' "${dispatch_out}" | grep -Eo 'https://[^[:space:]]+/actions/runs/[0-9]+' | head -n 1 || true)"
    run_id="${run_url##*/}"

    if [[ -z "${run_id}" ]]; then
        echo "Waiting for dispatched workflow run ID..."
        for _ in $(seq 1 15); do
            sleep 2
            run_id="$(gh run list --workflow "${GH_WORKFLOW}" --branch "${target_ref}" --event workflow_dispatch --limit 5 \
                --json databaseId,headSha \
                --jq "[.[] | select(.headSha == \"${remote_sha}\")] | .[0].databaseId // empty" 2>/dev/null || true)"
            if [[ -n "${run_id}" ]]; then
                run_url="$(gh run view "${run_id}" --json url --jq .url 2>/dev/null || true)"
                break
            fi
        done
    fi

    if [[ -z "${run_id}" ]]; then
        echo "${C_RED}Error: workflow was dispatched, but could not determine the run ID.${C_RESET}" >&2
        echo "Check manually with: gh run list --workflow ${GH_WORKFLOW} --branch ${target_ref}" >&2
        exit 1
    fi

    if [[ "${GH_WATCH}" -eq 0 ]]; then
        echo "${C_GREEN}✓${C_RESET} Dispatched GitHub Actions run ${run_id}${run_url:+ (${run_url})}"
        echo "  Watch: gh run watch ${run_id} --compact --exit-status --interval ${GH_WATCH_INTERVAL}"
        exit 0
    fi

    trap 'echo ""; echo "${C_YELLOW}Detached from watch; GitHub Actions run ${run_id} is still running (cancel with: gh run cancel ${run_id}).${C_RESET}" >&2; exit 130' INT TERM

    banner "Watching GitHub Actions run ${run_id}${run_url:+ (${run_url})}"
    # Guard against cli/cli#14948: immediate `gh run watch` after `gh workflow run`
    # can intermittently fail with HTTP 404 before GitHub finishes registering jobs.
    sleep 5
    local watch_rc=0 attempt=0 run_status=""
    while true; do
        attempt=$((attempt + 1))
        watch_rc=0
        gh run watch "${run_id}" --compact --exit-status --interval "${GH_WATCH_INTERVAL}" || watch_rc=$?
        if [[ "${watch_rc}" -eq 0 ]]; then
            break
        fi
        run_status="$(gh run view "${run_id}" --json status --jq .status 2>/dev/null || echo "unknown")"
        if [[ "${run_status}" != "completed" && "${attempt}" -lt 4 ]]; then
            echo "${C_YELLOW}Note: gh run watch exited early while run is '${run_status}'; retrying (${attempt}/3)...${C_RESET}"
            sleep 5
            continue
        fi
        break
    done

    local total_dur=$(( $(now_s) - dispatch_start ))
    banner "Summary (GitHub Actions run ${run_id}, total $(fmt_duration "${total_dur}"))"
    if [[ "${watch_rc}" -eq 0 ]]; then
        echo "${C_BOLD}${C_GREEN}ALL CI CHECKS PASSED${C_RESET}${run_url:+ (${run_url})}"
        exit 0
    fi

    echo "${C_BOLD}${C_RED}GITHUB ACTIONS CI FAILED${C_RESET}${run_url:+ (${run_url})}"
    gh run view "${run_id}" --json jobs \
        --jq '.jobs[] | select(.conclusion != "success" and .conclusion != "skipped") | "  ✗ \(.name) (\(.conclusion))"' 2>/dev/null || true
    echo ""
    echo "Inspect failed step logs: gh run view ${run_id} --log-failed"
    exit 1
}

detect_browser() {
    if [[ -n "${CHROME_BIN:-}" && -x "${CHROME_BIN}" ]]; then
        printf '%s\n' "${CHROME_BIN}"
        return 0
    fi
    local cand p
    for cand in google-chrome google-chrome-stable chromium chromium-browser; do
        if p="$(command -v "${cand}" 2>/dev/null)"; then
            printf '%s\n' "${p}"
            return 0
        fi
    done
    return 1
}

augment_host_toolchain_path() {
    local d
    for d in /home/linuxbrew/.linuxbrew/bin /opt/homebrew/bin "${HOME}/.local/bin" "${HOME}/.elan/bin"; do
        if [[ -d "${d}" && ":${PATH}:" != *":${d}:"* ]]; then
            PATH="${PATH}:${d}"
        fi
    done

    local cur_node_major=0 cur_node_ver=""
    if command -v node >/dev/null 2>&1; then
        cur_node_ver="$(node -v 2>/dev/null || true)"
        if [[ "${cur_node_ver}" =~ ^v([0-9]+)\. ]]; then
            cur_node_major="${BASH_REMATCH[1]}"
        fi
    fi
    if (( cur_node_major < 24 )); then
        local nvm_root="${NVM_DIR:-${HOME}/.nvm}/versions/node"
        if [[ -d "${nvm_root}" ]]; then
            local cand_dir="" cand_ver=""
            while IFS= read -r cand_dir; do
                [[ -x "${cand_dir}/node" ]] || continue
                cand_ver="$("${cand_dir}/node" -v 2>/dev/null || true)"
                if [[ "${cand_ver}" =~ ^v([0-9]+)\. ]] && (( BASH_REMATCH[1] >= 24 )); then
                    PATH="${cand_dir}:${PATH}"
                    break
                fi
            done < <(find "${nvm_root}" -maxdepth 2 -mindepth 2 -type d -name bin 2>/dev/null | sort -V -r)
        fi
    fi

    export PATH

    if ! detect_browser >/dev/null 2>&1; then
        local pw_root="${HOME}/.cache/ms-playwright"
        if [[ -d "${pw_root}" ]]; then
            local pw_chrome=""
            pw_chrome="$(find "${pw_root}" -maxdepth 3 -type f -name chrome -perm -111 2>/dev/null | sort -V -r | head -n 1 || true)"
            if [[ -n "${pw_chrome}" ]]; then
                export CHROME_BIN="${pw_chrome}"
            fi
        fi
    fi
}

if [[ "${IN_CONTAINER}" -ne 1 ]]; then
    augment_host_toolchain_path
fi

NUM_CPUS="$(detect_cpus)"
RAM_MB="$(detect_ram_mb)"

# Delegate full CI gate to GitHub Actions when explicitly requested or when the
# host has <= 2 CPUs (unless --local was passed or already inside the container).
if [[ "${IN_CONTAINER}" -ne 1 ]]; then
    if [[ "${DELEGATE_GITHUB}" -eq 1 ]]; then
        run_github_ci_gate "--github requested"
    elif [[ "${FORCE_LOCAL}" -eq 0 && "${IS_FULL_GATE}" -eq 1 && "${NUM_CPUS}" -lt "${MIN_LOCAL_CPUS}" ]]; then
        run_github_ci_gate "host has ${NUM_CPUS} CPU(s) (<= 2); pass --local to force local execution"
    fi
fi

# ------------------------------------------------------------------ container trampoline
if [[ "${USE_CONTAINER}" -eq 1 && "${IN_CONTAINER}" -ne 1 ]]; then
    if [[ "${RUN_FORMAL}" -eq 1 ]]; then
        echo "Error: --formal requires Lean 4 (lake), which is not installed in ${IMAGE_NAME}; run on the host (--host)." >&2
        exit 2
    fi
    if [[ "${RUN_VSCODE}" -eq 1 ]]; then
        echo "Error: --vscode requires npm, which is not installed in ${IMAGE_NAME}; run on the host (--host)." >&2
        exit 2
    fi
    if [[ "${RUN_JDK27_CANARY}" -eq 1 ]]; then
        echo "Error: --jdk27-canary requires JDK 27+ (${IMAGE_NAME} runs JDK 25); run on the host (--host)." >&2
        exit 2
    fi

    if command -v podman >/dev/null 2>&1; then
        RUNTIME="podman"
    elif command -v docker >/dev/null 2>&1; then
        RUNTIME="docker"
    else
        echo "Error: --container requested but neither podman nor docker is installed" >&2
        exit 1
    fi

    if [[ "${REBUILD_IMAGE}" -eq 1 ]] || ! "${RUNTIME}" image exists "${IMAGE_NAME}" >/dev/null 2>&1; then
        banner "Building CI container image ${IMAGE_NAME} (${RUNTIME})"
        "${RUNTIME}" build \
            -f "${REPO_ROOT}/src/tools/Containerfile.ci" \
            -t "${IMAGE_NAME}" \
            "${REPO_ROOT}/src/tools"
    fi

    # Mount the worktree at its canonical host path (${REPO_ROOT}) so Spotless/Equo P2
    # serialized bundle-pool paths cached in .m2/repository stay valid across host and container.
    mkdir -p "${HOME}/.m2/repository"
    VOL_FLAGS=(
        -v "${REPO_ROOT}:${REPO_ROOT}:z"
        -v "${HOME}/.m2:/m2:ro,z"
    )
    # Support git worktrees whose .git file points to an external common git dir.
    GIT_COMMON_DIR="$(git -C "${REPO_ROOT}" rev-parse --path-format=absolute --git-common-dir 2>/dev/null || true)"
    if [[ -n "${GIT_COMMON_DIR}" && "${GIT_COMMON_DIR}" != "${REPO_ROOT}"/* && "${GIT_COMMON_DIR}" != "${REPO_ROOT}/.git" ]]; then
        VOL_FLAGS+=(-v "${GIT_COMMON_DIR}:${GIT_COMMON_DIR}:ro,z")
    fi

    RUNTIME_FLAGS=(
        --rm
        --init
        --entrypoint ""
        -w "${REPO_ROOT}"
        -e HOME=/tmp
        -e BABBLE_CI_IN_CONTAINER=1
        -e BABBLE_CI_M2_TAIL=/m2/repository
    )
    if [[ "${RUNTIME}" == "podman" ]]; then
        RUNTIME_FLAGS+=(--userns=keep-id)
    fi

    CONTAINER_NAME="babble-ci-$$"
    cleanup_container() {
        local sig="$1"
        echo ""
        echo "${C_YELLOW}Interrupted (${sig}): stopping container ${CONTAINER_NAME}...${C_RESET}" >&2
        "${RUNTIME}" stop -t 2 "${CONTAINER_NAME}" >/dev/null 2>&1 \
            || "${RUNTIME}" rm -f "${CONTAINER_NAME}" >/dev/null 2>&1 \
            || true
        exit 130
    }
    trap 'cleanup_container INT' INT
    trap 'cleanup_container TERM' TERM

    banner "Running CI gate inside ${IMAGE_NAME} (${RUNTIME})"
    CONTAINER_RC=0
    "${RUNTIME}" run --name "${CONTAINER_NAME}" "${RUNTIME_FLAGS[@]}" "${VOL_FLAGS[@]}" \
        "${IMAGE_NAME}" \
        bash "${REPO_ROOT}/src/tools/ci_gate.sh" "${FORWARD_ARGS[@]}" || CONTAINER_RC=$?
    exit "${CONTAINER_RC}"
fi

# Maven common args. Worktree isolation (.m2/repository head + ~/.m2/repository read-only tail)
# comes from .mvn/maven.config; inside the container HOME=/tmp so BABBLE_CI_M2_TAIL points
# Maven (including nested plugin-IT and dogfood builds) at the read-only host cache mount.
if [[ -n "${BABBLE_CI_M2_TAIL:-}" ]]; then
    export MAVEN_ARGS="${MAVEN_ARGS:+${MAVEN_ARGS} }-Dmaven.repo.local.tail=${BABBLE_CI_M2_TAIL}"
fi
MVN_BASE=(mvn -B --file pom.xml)
if [[ -n "${BABBLE_CI_M2:-}" ]]; then
    MVN_BASE+=(-Dmaven.repo.local="${BABBLE_CI_M2}")
fi

# Check Node, Java, and headless browser availability.
NODE_VERSION="none"
if command -v node >/dev/null 2>&1; then
    NODE_VERSION="$(node -v 2>/dev/null || echo unknown)"
fi
NODE_MAJOR=0
if [[ "${NODE_VERSION}" =~ ^v([0-9]+)\. ]]; then
    NODE_MAJOR="${BASH_REMATCH[1]}"
fi
JAVA_VER_LINE="$(java -version 2>&1 | head -n 1 || echo "java: not found")"
JAVA_MAJOR=0
if [[ "${JAVA_VER_LINE}" =~ \"([0-9]+) ]]; then
    JAVA_MAJOR="${BASH_REMATCH[1]}"
fi
BROWSER_BIN="$(detect_browser 2>/dev/null || true)"
HAS_LAKE=0
command -v lake >/dev/null 2>&1 && HAS_LAKE=1
HAS_NPM=0
command -v npm >/dev/null 2>&1 && HAS_NPM=1

# Parse --mode filter into allowed mode flags.
declare -A ALLOWED_MODES=()
if [[ -n "${MODE_FILTER}" ]]; then
    IFS=',' read -r -a _raw_modes <<< "${MODE_FILTER}"
    for _m in "${_raw_modes[@]}"; do
        case "${_m}" in
            interpret|O0|O1|O2|wasm-O0|wasm-O1|wasm-O2)
                ALLOWED_MODES["${_m}"]=1
                ;;
            jvm)
                ALLOWED_MODES[interpret]=1
                ALLOWED_MODES[O0]=1
                ALLOWED_MODES[O1]=1
                ALLOWED_MODES[O2]=1
                ;;
            wasm)
                ALLOWED_MODES[wasm-O0]=1
                ALLOWED_MODES[wasm-O1]=1
                ALLOWED_MODES[wasm-O2]=1
                ;;
            *)
                echo "Error: unknown --mode '${_m}' (expected interpret, O0, O1, O2, wasm-O0, wasm-O1, wasm-O2, jvm, or wasm)" >&2
                exit 2
                ;;
        esac
    done
fi

mode_enabled() {
    local m="$1"
    if [[ -z "${MODE_FILTER}" ]]; then
        return 0
    fi
    [[ -n "${ALLOWED_MODES[${m}]:-}" ]]
}

# Parse --coverage-scope into required JaCoCo batest modes.
declare -A SCOPED_BATEST_MODES=()
if [[ -n "${COVERAGE_SCOPES}" ]]; then
    IFS=',' read -r -a _raw_scopes <<< "${COVERAGE_SCOPES}"
    for _s in "${_raw_scopes[@]}"; do
        [[ -z "${_s}" ]] && continue
        _norm="$(printf '%s' "${_s}" | tr '[:upper:]' '[:lower:]' | tr -d '_-')"
        case "${_norm}" in
            interpreter|interpret|interp)
                SCOPED_BATEST_MODES[interpret]=1
                ;;
            compiler|compile|o0|compileo0)
                SCOPED_BATEST_MODES[O0]=1
                SCOPED_BATEST_MODES[O1]=1
                SCOPED_BATEST_MODES[O2]=1
                ;;
            optimizer|opt|o1|compileo1|stdlib|std)
                SCOPED_BATEST_MODES[O1]=1
                ;;
            optimizero2|opto2|o2|compileo2)
                SCOPED_BATEST_MODES[O2]=1
                ;;
            frontend|analysis|sharedruntime|runtime)
                SCOPED_BATEST_MODES[interpret]=1
                SCOPED_BATEST_MODES[O0]=1
                SCOPED_BATEST_MODES[O1]=1
                ;;
            *)
                echo "Error: unknown --coverage-scope '${_s}' (expected interpreter, compiler/O0, optimizer/O1, optimizerO2/O2, frontEnd, sharedRuntime, or stdlib)" >&2
                exit 2
                ;;
        esac
    done
    if [[ "${#SCOPED_BATEST_MODES[@]}" -eq 0 ]]; then
        echo "Error: --coverage-scope requires at least one scope name" >&2
        exit 2
    fi
fi

# Determine whether unit-coverage needs to run when RUN_COVERAGE=1.
NEED_UNIT_COVERAGE=0
REUSED_UNIT_COVERAGE=0
if [[ "${RUN_COVERAGE}" -eq 1 ]]; then
    if [[ -z "${COVERAGE_SCOPES}" || "${REFRESH_UNIT_COVERAGE}" -eq 1 ]]; then
        NEED_UNIT_COVERAGE=1
    elif [[ ! -f babble-tests/target/jacoco-unit.exec || ! -f babble-tests/target/jacoco-unit-part.exec || ! -f babble-tests/target/site/jacoco-unit/jacoco.xml ]]; then
        NEED_UNIT_COVERAGE=1
    elif [[ -n "$(find babble-*/src babble-*/target/classes -type f -newer babble-tests/target/jacoco-unit.exec -print -quit 2>/dev/null)" ]]; then
        NEED_UNIT_COVERAGE=1
    else
        REUSED_UNIT_COVERAGE=1
    fi
fi

# Count how many parallel jobs will run in Phase 2 so we budget CPU/RAM cleanly.
PLANNED_JOBS=()
AUTO_ENABLED_JOBS=()
ENGINE_GATE_AUTO_SKIPPED_FORMAL=0
RECORD_OUTCOMES=0
if [[ "${RUN_COVERAGE}" -eq 1 || "${RUN_ENGINE_GATE}" -eq 1 ]]; then
    RECORD_OUTCOMES=1
fi
if [[ "${REPORT_ONLY}" -eq 0 ]]; then
    RUN_UNIT_JOBS=0
    RUN_BATEST_JOBS=0
    HAS_STANDALONE_EXTRAS=0
    if [[ "${RUN_PLUGIN_ITS}" -eq 1 || "${RUN_DOGFOOD}" -eq 1 || "${RUN_ARGON}" -eq 1 || "${RUN_DOOM}" -eq 1 || "${RUN_BABBLEBABBLE}" -eq 1 || "${RUN_BABBLEBABBLE_ENGINES}" -eq 1 || "${RUN_FORMAL}" -eq 1 || "${RUN_VSCODE}" -eq 1 || "${RUN_JDK27_CANARY}" -eq 1 || "${RUN_GPU_WGPU}" -eq 1 || "${RUN_LLM}" -eq 1 || "${RUN_ZSTD}" -eq 1 ]]; then
        HAS_STANDALONE_EXTRAS=1
    fi
    if [[ "${AUTO_DOGFOOD}" -eq 1 && "${HAS_STANDALONE_EXTRAS}" -eq 0 && "${RUN_ENGINE_GATE}" -eq 0 && "${UNIT_ONLY}" -eq 0 && "${BATEST_ONLY}" -eq 0 && -z "${COVERAGE_SCOPES}" && -z "${UNIT_TEST_FILTER}" && -z "${BATEST_FILTER}" && -z "${MODE_FILTER}" && -z "${BUILD_MODULES}" ]]; then
        CHANGED_PATHS="$({ git diff --name-only origin/master...HEAD 2>/dev/null || true; git status --porcelain=v1 2>/dev/null | sed 's/^...//' || true; } | awk 'NF && !seen[$0]++')"
        while IFS= read -r _p; do
            case "${_p}" in
                babble-maven-plugin/*)
                    RUN_PLUGIN_ITS=1
                    ;;
                examples/raytracer/scenes/*|examples/raytracer/raytracer_link.ba|examples/raytracer/core/*)
                    RUN_ARGON=1
                    RUN_BABBLEBABBLE=1
                    ;;
                examples/raytracer/*)
                    RUN_ARGON=1
                    ;;
                examples/doom/*)
                    RUN_DOOM=1
                    RUN_BABBLEBABBLE=1
                    ;;
                babble-syntax/*|babble-lsp/*)
                    RUN_BABBLEBABBLE=1
                    [[ "${HAS_NPM}" -eq 1 ]] && RUN_VSCODE=1
                    ;;
                editors/vscode/*)
                    [[ "${HAS_NPM}" -eq 1 ]] && RUN_VSCODE=1
                    ;;
                examples/babblebabble/*)
                    RUN_BABBLEBABBLE=1
                    ;;
                babble-gpu-wgpu/*)
                    RUN_GPU_WGPU=1
                    ;;
                babble-llm/*)
                    RUN_LLM=1
                    ;;
                babble-zstd/*)
                    RUN_ZSTD=1
                    ;;
                formal/*)
                    [[ "${HAS_LAKE}" -eq 1 ]] && RUN_FORMAL=1
                    ;;
            esac
        done <<< "${CHANGED_PATHS}"
        [[ "${RUN_PLUGIN_ITS}" -eq 1 ]] && AUTO_ENABLED_JOBS+=(plugin-its)
        [[ "${RUN_ARGON}" -eq 1 ]] && AUTO_ENABLED_JOBS+=(argon)
        [[ "${RUN_DOOM}" -eq 1 ]] && AUTO_ENABLED_JOBS+=(doom)
        [[ "${RUN_BABBLEBABBLE}" -eq 1 ]] && AUTO_ENABLED_JOBS+=(babblebabble)
        [[ "${RUN_VSCODE}" -eq 1 ]] && AUTO_ENABLED_JOBS+=(vscode)
        [[ "${RUN_FORMAL}" -eq 1 ]] && AUTO_ENABLED_JOBS+=(formal)
        [[ "${RUN_GPU_WGPU}" -eq 1 && "${RUN_LLM}" -eq 0 ]] && AUTO_ENABLED_JOBS+=(babble-gpu-wgpu)
        [[ "${RUN_LLM}" -eq 1 ]] && AUTO_ENABLED_JOBS+=(babble-llm)
        [[ "${RUN_ZSTD}" -eq 1 ]] && AUTO_ENABLED_JOBS+=(babble-zstd)
    fi

    if [[ -n "${COVERAGE_SCOPES}" ]]; then
        RUN_BATEST_JOBS=1
    elif [[ "${RUN_ENGINE_GATE}" -eq 1 && "${FULL_MODE}" -eq 0 && "${UNIT_ONLY}" -eq 0 ]]; then
        # --engine-gate runs selected engines if --mode / --formal / --babblebabble-engines
        # were specified, or all 11 engines when invoked standalone.
        if [[ -n "${MODE_FILTER}" ]]; then
            RUN_BATEST_JOBS=1
        elif [[ "${RUN_FORMAL}" -eq 1 || "${RUN_BABBLEBABBLE_ENGINES}" -eq 1 ]]; then
            [[ "${BATEST_ONLY}" -eq 1 ]] && RUN_BATEST_JOBS=1
        else
            RUN_BATEST_JOBS=1
            RUN_BABBLEBABBLE_ENGINES=1
            if [[ "${HAS_LAKE}" -eq 1 ]]; then
                RUN_FORMAL=1
            else
                ENGINE_GATE_AUTO_SKIPPED_FORMAL=1
            fi
        fi
    elif [[ -n "${UNIT_TEST_FILTER}" && -n "${BATEST_FILTER}" ]]; then
        RUN_UNIT_JOBS=1
        RUN_BATEST_JOBS=1
    elif [[ -n "${UNIT_TEST_FILTER}" ]]; then
        RUN_UNIT_JOBS=1
    elif [[ -n "${BATEST_FILTER}" ]]; then
        if [[ "${HAS_STANDALONE_EXTRAS}" -eq 1 && "${FULL_MODE}" -eq 0 && "${UNIT_ONLY}" -eq 0 && "${BATEST_ONLY}" -eq 0 && -z "${MODE_FILTER}" && "${RUN_BABBLEBABBLE_ENGINES}" -eq 1 ]]; then
            RUN_BATEST_JOBS=0
        else
            RUN_BATEST_JOBS=1
        fi
    elif [[ "${HAS_STANDALONE_EXTRAS}" -eq 1 && "${FULL_MODE}" -eq 0 && "${UNIT_ONLY}" -eq 0 && "${BATEST_ONLY}" -eq 0 && -z "${MODE_FILTER}" ]]; then
        # Standalone --plugin-its / --dogfood / --argon / --formal / --vscode / --jdk27-canary /
        # --babblebabble-engines runs only those requested targets.
        RUN_UNIT_JOBS=0
        RUN_BATEST_JOBS=0
    else
        [[ "${BATEST_ONLY}" -eq 0 ]] && RUN_UNIT_JOBS=1
        [[ "${UNIT_ONLY}" -eq 0 ]] && RUN_BATEST_JOBS=1
    fi

    if [[ "${RUN_UNIT_JOBS}" -eq 1 ]]; then
        if [[ "${FULL_MODE}" -eq 1 || -n "${MODE_FILTER}" ]]; then
            mode_enabled interpret && PLANNED_JOBS+=(unit-interpreter)
            mode_enabled O0 && PLANNED_JOBS+=(unit-compiler-jvm-O0)
            mode_enabled O1 && PLANNED_JOBS+=(unit-compiler-jvm-O1)
            mode_enabled O2 && PLANNED_JOBS+=(unit-compiler-jvm-O2)
        elif [[ -n "${BUILD_MODULES}" ]]; then
            PLANNED_JOBS+=(unit-interpreter)
        else
            # Fast local mode runs every unit test class once across all 10 modules:
            # multi-mode modules (cli, tests) in compile -O1 + single-mode modules in default-test.
            # Ordered longest-first (LPT) so the heaviest jobs start immediately.
            PLANNED_JOBS+=(unit-compiler-jvm-O1 unit-modules)
        fi
    fi
    if [[ "${RUN_BATEST_JOBS}" -eq 1 ]]; then
        if [[ -n "${COVERAGE_SCOPES}" ]]; then
            if [[ "${NEED_UNIT_COVERAGE}" -eq 1 ]]; then
                PLANNED_JOBS=(unit-coverage "${PLANNED_JOBS[@]}")
            fi
            [[ -n "${SCOPED_BATEST_MODES[O2]:-}" ]] && PLANNED_JOBS+=(batest-compiler-jvm-O2)
            [[ -n "${SCOPED_BATEST_MODES[O1]:-}" ]] && PLANNED_JOBS+=(batest-compiler-jvm-O1)
            [[ -n "${SCOPED_BATEST_MODES[O0]:-}" ]] && PLANNED_JOBS+=(batest-compiler-jvm-O0)
            [[ -n "${SCOPED_BATEST_MODES[interpret]:-}" ]] && PLANNED_JOBS+=(batest-interpreter)
        elif [[ "${FULL_MODE}" -eq 1 || "${RUN_ENGINE_GATE}" -eq 1 || -n "${MODE_FILTER}" ]]; then
            # Start the heaviest coverage shard first (LPT) when running the full gate.
            if [[ "${NEED_UNIT_COVERAGE}" -eq 1 ]]; then
                PLANNED_JOBS=(unit-coverage "${PLANNED_JOBS[@]}")
            fi
            mode_enabled O2 && PLANNED_JOBS+=(batest-compiler-jvm-O2)
            mode_enabled O1 && PLANNED_JOBS+=(batest-compiler-jvm-O1)
            mode_enabled O0 && PLANNED_JOBS+=(batest-compiler-jvm-O0)
            mode_enabled interpret && PLANNED_JOBS+=(batest-interpreter)
            if [[ "${SKIP_WASM}" -eq 0 ]]; then
                mode_enabled wasm-O2 && PLANNED_JOBS+=(batest-compiler-wasm-O2)
                mode_enabled wasm-O1 && PLANNED_JOBS+=(batest-compiler-wasm-O1)
                mode_enabled wasm-O0 && PLANNED_JOBS+=(batest-compiler-wasm-O0)
            fi
        else
            # Fast local mode: compile -O2/-O1 + interpret + Wasm -O1 (skips -O0 and wasm-O2).
            PLANNED_JOBS+=(batest-compiler-jvm-O2 batest-compiler-jvm-O1 batest-interpreter)
            if [[ "${SKIP_WASM}" -eq 0 ]]; then
                PLANNED_JOBS+=(batest-compiler-wasm-O1)
            fi
        fi
    fi
    [[ "${RUN_PLUGIN_ITS}" -eq 1 ]] && PLANNED_JOBS+=(plugin-its)
    [[ "${RUN_ARGON}" -eq 1 ]] && PLANNED_JOBS+=(argon)
    [[ "${RUN_DOOM}" -eq 1 ]] && PLANNED_JOBS+=(doom)
    if [[ "${RUN_BABBLEBABBLE}" -eq 1 ]]; then
        # When both babblebabble verify and babblebabble-engines are requested, serialize them
        # inside the babblebabble job so two Maven runs never touch examples/babblebabble/target/.
        PLANNED_JOBS+=(babblebabble)
    elif [[ "${RUN_BABBLEBABBLE_ENGINES}" -eq 1 ]]; then
        PLANNED_JOBS+=(babblebabble-engines)
    fi
    [[ "${RUN_VSCODE}" -eq 1 ]] && PLANNED_JOBS+=(vscode)
    [[ "${RUN_FORMAL}" -eq 1 ]] && PLANNED_JOBS+=(formal)
    [[ "${RUN_JDK27_CANARY}" -eq 1 ]] && PLANNED_JOBS+=(jdk27-canary)
    if [[ "${RUN_LLM}" -eq 1 ]]; then
        PLANNED_JOBS+=(babble-llm)
    elif [[ "${RUN_GPU_WGPU}" -eq 1 ]]; then
        PLANNED_JOBS+=(babble-gpu-wgpu)
    fi
    [[ "${RUN_ZSTD}" -eq 1 ]] && PLANNED_JOBS+=(babble-zstd)
fi

TOTAL_JOBS="${#PLANNED_JOBS[@]}"
if [[ "${REPORT_ONLY}" -eq 0 && "${TOTAL_JOBS}" -eq 0 ]]; then
    if [[ -n "${UNIT_TEST_FILTER}" && -z "${BATEST_FILTER}" && "${MODE_FILTER}" =~ wasm ]]; then
        echo "Error: --mode '${MODE_FILTER}' applies to .batest.md specs, not Java unit tests (--test). Use --batest-filter (or --batest-only) for Wasm modes, or --mode interpret|O0|O1|O2 for --test." >&2
    else
        echo "Error: no jobs matched the selected filters (--mode '${MODE_FILTER}', --skip-wasm=${SKIP_WASM})" >&2
    fi
    exit 2
fi

# Validate runtime prerequisites for explicitly requested specialized jobs.
if [[ "${RUN_FORMAL}" -eq 1 && "${HAS_LAKE}" -eq 0 ]]; then
    echo "Error: --formal requires Lean 4 ('lake') on PATH or in ~/.elan/bin." >&2
    exit 1
fi
if [[ "${RUN_VSCODE}" -eq 1 && "${HAS_NPM}" -eq 0 ]]; then
    echo "Error: --vscode requires 'npm' (and Node 24+) on PATH." >&2
    exit 1
fi
if [[ "${RUN_JDK27_CANARY}" -eq 1 && "${JAVA_MAJOR}" -lt 27 ]]; then
    echo "Error: --jdk27-canary requires JDK 27+ (current: ${JAVA_VER_LINE})." >&2
    exit 1
fi

EFFECTIVE_REQUIRE_BROWSER=0
if [[ "${REQUIRE_BROWSER}" == "1" ]]; then
    EFFECTIVE_REQUIRE_BROWSER=1
elif [[ "${REQUIRE_BROWSER}" == "auto" && -n "${BROWSER_BIN}" ]]; then
    EFFECTIVE_REQUIRE_BROWSER=1
fi
HAS_BROWSER_JOBS=0
if [[ "${SKIP_WASM}" -eq 0 && ( "${RUN_ARGON}" -eq 1 || "${RUN_DOOM}" -eq 1 || "${RUN_BABBLEBABBLE}" -eq 1 ) ]]; then
    HAS_BROWSER_JOBS=1
fi
if [[ "${REQUIRE_BROWSER}" == "1" && "${HAS_BROWSER_JOBS}" -eq 1 && -z "${BROWSER_BIN}" ]]; then
    echo "Error: --require-browser was requested, but no Chrome/Chromium binary was found on PATH or CHROME_BIN." >&2
    exit 1
fi

# Determine which BIP067 engine IDs will be recorded in this run.
RECORDED_ENGINES=()
if [[ "${RECORD_OUTCOMES}" -eq 1 ]]; then
    for _j in "${PLANNED_JOBS[@]}"; do
        case "${_j}" in
            batest-interpreter)        RECORDED_ENGINES+=(interpreter-java-jvm) ;;
            batest-compiler-jvm-O0)    RECORDED_ENGINES+=(compiler-jvm-o0) ;;
            batest-compiler-jvm-O1)    RECORDED_ENGINES+=(compiler-jvm-o1) ;;
            batest-compiler-jvm-O2)    RECORDED_ENGINES+=(compiler-jvm-o2) ;;
            batest-compiler-wasm-O0)   RECORDED_ENGINES+=(compiler-wasm-o0) ;;
            batest-compiler-wasm-O1)   RECORDED_ENGINES+=(compiler-wasm-o1) ;;
            batest-compiler-wasm-O2)   RECORDED_ENGINES+=(compiler-wasm-o2) ;;
            formal)                    RECORDED_ENGINES+=(interpreter-lean verifier-lean) ;;
            babblebabble|babblebabble-engines)
                if [[ "${RUN_BABBLEBABBLE_ENGINES}" -eq 1 ]]; then
                    RECORDED_ENGINES+=(interpreter-babble-jvm-o2)
                    [[ "${SKIP_WASM}" -eq 0 ]] && RECORDED_ENGINES+=(interpreter-babble-wasm-o2)
                fi
                ;;
        esac
    done
fi

EFFECTIVE_JOBS="${TOTAL_JOBS}"
(( EFFECTIVE_JOBS < 1 )) && EFFECTIVE_JOBS=1

if [[ -n "${USER_JOBS}" ]]; then
    MAX_CONCURRENT="${USER_JOBS}"
else
    # Target ~8-10 logical CPUs per concurrent JVM to avoid JIT/GC/L3-cache contention
    # across too many simultaneous Surefire JVMs (e.g., 3x10 on 32 CPUs, 2x8 on 16 CPUs).
    AUTO_JOBS=$(( (NUM_CPUS + 4) / 10 ))
    (( AUTO_JOBS < 1 )) && AUTO_JOBS=1
    (( AUTO_JOBS > EFFECTIVE_JOBS )) && AUTO_JOBS="${EFFECTIVE_JOBS}"
    MAX_CONCURRENT="${AUTO_JOBS}"
fi
(( MAX_CONCURRENT < 1 )) && MAX_CONCURRENT=1
(( MAX_CONCURRENT > EFFECTIVE_JOBS )) && MAX_CONCURRENT="${EFFECTIVE_JOBS}"

if [[ -n "${USER_THREADS}" ]]; then
    THREADS_PER_JOB="${USER_THREADS}"
else
    THREADS_PER_JOB=$(( NUM_CPUS / MAX_CONCURRENT ))
    (( THREADS_PER_JOB < 1 )) && THREADS_PER_JOB=1
fi

if [[ -n "${USER_HEAP_MB}" ]]; then
    HEAP_MB="${USER_HEAP_MB}"
else
    # Budget up to half of system RAM across concurrent JVMs, clamped to [768, 2048] MiB.
    HEAP_MB=$(( RAM_MB / (2 * MAX_CONCURRENT) ))
    (( HEAP_MB < 768 )) && HEAP_MB=768
    (( HEAP_MB > 2048 )) && HEAP_MB=2048
fi

GC_THREADS="${THREADS_PER_JOB}"
(( GC_THREADS < 2 )) && GC_THREADS=2
(( GC_THREADS > 8 )) && GC_THREADS=8

JDK27_EXTRA_FLAGS=""
if (( JAVA_MAJOR >= 27 )); then
    JDK27_EXTRA_FLAGS=" --illegal-final-field-mutation=deny --enable-native-access=ALL-UNNAMED"
fi

SUREFIRE_JVM_ARGS="-Xmx${HEAP_MB}m -XX:+UseParallelGC -XX:-OmitStackTraceInFastThrow -XX:ParallelGCThreads=${GC_THREADS}${JDK27_EXTRA_FLAGS} -Djunit.jupiter.execution.parallel.config.strategy=fixed -Djunit.jupiter.execution.parallel.config.fixed.parallelism=${THREADS_PER_JOB}"

START_ALL="$(now_s)"
LOG_DIR="${REPO_ROOT}/target/ci-local"
mkdir -p "${LOG_DIR}"

GATE_LABEL="fast local (pass --full for container + 7-scope JaCoCo gate)"
if [[ -n "${COVERAGE_SCOPES}" ]]; then
    GATE_LABEL="scoped JaCoCo coverage (${COVERAGE_SCOPES})"
elif [[ "${RUN_COVERAGE}" -eq 1 ]]; then
    GATE_LABEL="full CI parity (${TOTAL_JOBS} jobs + 7-scope JaCoCo & BIP067 engine gate)"
elif [[ "${RUN_ENGINE_GATE}" -eq 1 ]]; then
    GATE_LABEL="BIP067 engine gate (${#RECORDED_ENGINES[@]} engine(s))"
elif [[ "${FULL_MODE}" -eq 1 ]]; then
    GATE_LABEL="full matrix (no JaCoCo coverage gate)"
elif [[ "${REPORT_ONLY}" -eq 1 ]]; then
    GATE_LABEL="report-only (existing JaCoCo data)"
fi

BROWSER_LABEL="none"
if [[ -n "${BROWSER_BIN}" ]]; then
    BROWSER_LABEL="$(basename "${BROWSER_BIN}")"
fi

echo "${C_BOLD}Babble Local CI Gate${C_RESET} — ${GATE_LABEL}"
echo "  Hardware: ${NUM_CPUS} CPUs, $(( RAM_MB / 1024 )) GiB RAM"
echo "  Budget:   ${MAX_CONCURRENT} concurrent JVMs x ${THREADS_PER_JOB} JUnit threads, -Xmx${HEAP_MB}m each"
echo "  Runtime:  ${JAVA_VER_LINE} | node ${NODE_VERSION} | browser ${BROWSER_LABEL}$( (( JAVA_MAJOR >= 27 )) && printf ' | JEP500=deny' )"
echo "  Jobs (${TOTAL_JOBS}): ${PLANNED_JOBS[*]}"
if (( ${#AUTO_ENABLED_JOBS[@]} > 0 )); then
    echo "  Auto-dogfood: ${AUTO_ENABLED_JOBS[*]}"
fi
if [[ "${REUSED_UNIT_COVERAGE}" -eq 1 ]]; then
    echo "  Unit cov: reusing fresh babble-tests/target/jacoco-unit.exec (pass --refresh-unit-coverage to re-run)"
fi
if [[ "${ENGINE_GATE_AUTO_SKIPPED_FORMAL}" -eq 1 ]]; then
    echo "${C_YELLOW}  Note:     Lean 4 ('lake') not found; skipping interpreter-lean & verifier-lean in --engine-gate.${C_RESET}"
fi
if [[ "${HAS_BROWSER_JOBS}" -eq 1 && "${EFFECTIVE_REQUIRE_BROWSER}" -eq 0 ]]; then
    echo "${C_YELLOW}  Note:     Headless Chrome/Chromium not found; browser CSP smoke tests will be skipped (pass --require-browser to fail instead).${C_RESET}"
fi
if [[ "${SKIP_WASM}" -eq 0 && "${NODE_MAJOR}" -lt 24 ]]; then
    echo "${C_YELLOW}  Note:     Wasm 3.0 tests require Node 24+ (current: ${NODE_VERSION}). Pass --container for JDK 25 + Node 24 parity, or --skip-wasm.${C_RESET}"
fi

# ------------------------------------------------------------------ trap & process-tree cleanup
ACTIVE_PIDS=()

collect_descendants() {
    local parent="$1"
    local children=()
    local c
    if command -v pgrep >/dev/null 2>&1; then
        while IFS= read -r c; do
            [[ -n "${c}" ]] && children+=("${c}")
        done < <(pgrep -P "${parent}" 2>/dev/null || true)
    elif [[ -r "/proc/${parent}/task/${parent}/children" ]]; then
        read -r -a children < "/proc/${parent}/task/${parent}/children" || true
    fi
    for c in "${children[@]}"; do
        collect_descendants "${c}"
        printf '%s\n' "${c}"
    done
}

stop_pids_tree() {
    local pids=("$@")
    (( ${#pids[@]} == 0 )) && return 0
    local all_targets=()
    local p d
    for p in "${pids[@]}"; do
        while IFS= read -r d; do
            [[ -n "${d}" ]] && all_targets+=("${d}")
        done < <(collect_descendants "${p}")
        all_targets+=("${p}")
    done
    if (( ${#all_targets[@]} > 0 )); then
        kill -TERM "${all_targets[@]}" 2>/dev/null || true
        local _i alive=0
        for _i in 1 2 3 4 5; do
            alive=0
            for d in "${all_targets[@]}"; do
                if kill -0 "${d}" 2>/dev/null; then
                    alive=1
                    break
                fi
            done
            (( alive == 0 )) && break
            sleep 0.2
        done
        if (( alive == 1 )); then
            kill -KILL "${all_targets[@]}" 2>/dev/null || true
        fi
    fi
}

cleanup() {
    local sig="$1"
    if (( ${#ACTIVE_PIDS[@]} > 0 )); then
        : > "${LOG_DIR}/.abort" 2>/dev/null || true
        echo ""
        echo "${C_YELLOW}Interrupted (${sig}): stopping ${#ACTIVE_PIDS[@]} running job(s)...${C_RESET}" >&2
        stop_pids_tree "${ACTIVE_PIDS[@]}"
        wait "${ACTIVE_PIDS[@]}" 2>/dev/null || true
    fi
    exit 130
}
trap 'cleanup INT' INT
trap 'cleanup TERM' TERM

# ------------------------------------------------------------------ Phase 0: pre-flight checks
if [[ "${PROTECT_BATEST}" -eq 1 ]]; then
    check_protect_batest
fi

if [[ "${FORMAT_APPLY}" -eq 1 ]]; then
    banner "Pre-build: Applying Spotless Java formatting"
    "${MVN_BASE[@]}" -q com.diffplug.spotless:spotless-maven-plugin:apply
fi

# ------------------------------------------------------------------ Phase 1: build once + hygiene
P1_START="$(now_s)"
P1_END="${P1_START}"
NEEDS_JAVA_BUILD=1
if [[ "${REPORT_ONLY}" -eq 0 && "${TOTAL_JOBS}" -eq 1 && "${PLANNED_JOBS[0]}" == "formal" && "${RUN_ENGINE_GATE}" -eq 0 ]]; then
    NEEDS_JAVA_BUILD=0
fi

# Guard against stale Spotless/Equo P2 query caches serialized under a different root path
# (e.g. /work vs canonical host path or a moved worktree).
if [[ "${REPORT_ONLY}" -eq 0 && "${SKIP_BUILD}" -eq 0 && "${SKIP_SPOTLESS}" -eq 0 && "${NEEDS_JAVA_BUILD}" -eq 1 ]]; then
    if [[ -d .m2/repository/dev/equo/p2-data/queries ]]; then
        _p2_stale=0
        for _qf in .m2/repository/dev/equo/p2-data/queries/*/content; do
            [[ -f "${_qf}" ]] || continue
            if ! grep -qaF "${REPO_ROOT}/.m2/repository/dev/equo/p2-data/bundle-pool" "${_qf}"; then
                _p2_stale=1
                break
            fi
        done
        if [[ "${_p2_stale}" -eq 1 ]]; then
            echo "${C_YELLOW}Refreshing stale Spotless Equo P2 query cache for ${REPO_ROOT}${C_RESET}"
            rm -rf .m2/repository/dev/equo/p2-data/queries
        fi
    fi
fi

if [[ "${REPORT_ONLY}" -eq 0 && "${SKIP_BUILD}" -eq 0 && "${NEEDS_JAVA_BUILD}" -eq 1 ]]; then
    if [[ -n "${BUILD_MODULES}" ]]; then
        banner "Phase 1: Build selected modules (${BUILD_MODULES})${SKIP_SPOTLESS:+ (spotless skipped)}"
    elif [[ "${SKIP_SPOTLESS}" -eq 1 ]]; then
        banner "Phase 1: Build once (compile + package + install; spotless skipped)"
    else
        banner "Phase 1: Build once (Spotless check + compile + package + install)"
    fi

    # Run hard file-size audit alongside or just before packaging.
    if [[ "${SKIP_SPOTLESS}" -eq 0 ]] && command -v python3 >/dev/null 2>&1 && [[ -f .agents/skills/periodic-refactor/scripts/audit_file_sizes.py ]]; then
        python3 .agents/skills/periodic-refactor/scripts/audit_file_sizes.py --check-hard-limit
    fi

    # Check that BIP phases, folders, statuses, index, graph, and links agree.
    if [[ "${SKIP_SPOTLESS}" -eq 0 ]] && command -v python3 >/dev/null 2>&1; then
        python3 src/tools/bip.py check
    fi

    P1_MVN=("${MVN_BASE[@]}")
    [[ -n "${BUILD_MODULES}" ]] && P1_MVN+=(-pl "${BUILD_MODULES}")
    [[ "${SKIP_SPOTLESS}" -eq 1 ]] && P1_MVN+=(-Dspotless.check.skip=true)
    "${P1_MVN[@]}" install -DskipTests

    if [[ "${SKIP_SPOTLESS}" -eq 0 && -z "${BUILD_MODULES}" ]]; then
        java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -format -check examples babble-core/src/main/java/org/babblelang/axioms babble-core/src/main/resources/org/babblelang/std babble-syntax/src/main/babble babble-lsp/src/main/babble
    fi
    P1_END="$(now_s)"
    echo "${C_GREEN}✓${C_RESET} Build$( (( SKIP_SPOTLESS == 0 )) && printf ' + Spotless' ) passed ($(fmt_duration $((P1_END - P1_START))))"
elif [[ "${NEEDS_JAVA_BUILD}" -eq 0 && "${REPORT_ONLY}" -eq 0 ]]; then
    echo "${C_YELLOW}Skipping Phase 1 Maven build (formal-only run)${C_RESET}"
elif [[ "${SKIP_BUILD}" -eq 1 && "${REPORT_ONLY}" -eq 0 ]]; then
    echo "${C_YELLOW}Skipping Phase 1 build (--skip-build)${C_RESET}"
fi

OUTCOMES_DIR="${REPO_ROOT}/babble-tests/target/batest-report"

# Clean stale coverage/outcomes before parallel fan-out (preserve when --report-only).
if [[ "${REPORT_ONLY}" -eq 0 ]]; then
    if [[ "${RUN_COVERAGE}" -eq 1 && -z "${COVERAGE_SCOPES}" ]]; then
        rm -rf babble-*/target/jacoco-*.exec babble-tests/target/batest-report babble-tests/target/batest-shards "${LOG_DIR}"
        mkdir -p babble-tests/target/batest-report "${LOG_DIR}"
    elif [[ -n "${COVERAGE_SCOPES}" ]]; then
        rm -rf babble-tests/target/batest-report babble-tests/target/batest-shards "${LOG_DIR}"
        [[ "${NEED_UNIT_COVERAGE}" -eq 1 ]] && rm -f babble-*/target/jacoco-unit-part.exec babble-tests/target/jacoco-unit.exec
        [[ -n "${SCOPED_BATEST_MODES[interpret]:-}" ]] && rm -f babble-tests/target/jacoco-interpret.exec
        [[ -n "${SCOPED_BATEST_MODES[O0]:-}" ]] && rm -f babble-tests/target/jacoco-compile-O0.exec
        [[ -n "${SCOPED_BATEST_MODES[O1]:-}" ]] && rm -f babble-tests/target/jacoco-compile.exec
        [[ -n "${SCOPED_BATEST_MODES[O2]:-}" ]] && rm -f babble-tests/target/jacoco-compile-O2.exec
        mkdir -p babble-tests/target/batest-report "${LOG_DIR}"
    elif [[ "${RECORD_OUTCOMES}" -eq 1 ]]; then
        rm -rf babble-tests/target/batest-report "${LOG_DIR}"
        mkdir -p babble-tests/target/batest-report "${LOG_DIR}"
    else
        rm -rf "${LOG_DIR}"
        mkdir -p "${LOG_DIR}"
    fi
else
    mkdir -p "${LOG_DIR}"
fi

# ------------------------------------------------------------------ Phase 2: parallel fan-out
P2_START="$(now_s)"
P2_END="${P2_START}"
FAILED_JOBS=()

if [[ "${REPORT_ONLY}" -eq 0 ]]; then
banner "Phase 2: Running ${TOTAL_JOBS} test job(s) in parallel (max ${MAX_CONCURRENT} concurrent)"

UNIT_EXCLUDES="!BatestTestCase,!WasmBatestTestCase"
if [[ "${SKIP_WASM}" -eq 1 ]]; then
    UNIT_EXCLUDES="${UNIT_EXCLUDES},!WasmCompilerTestCase"
fi
if [[ -n "${UNIT_TEST_FILTER}" ]]; then
    UNIT_TEST_SPEC="${UNIT_TEST_FILTER}"
    UNIT_FAIL_IF_NONE=(-Dsurefire.failIfNoSpecifiedTests=false)
else
    UNIT_TEST_SPEC="${UNIT_EXCLUDES}"
    UNIT_FAIL_IF_NONE=()
fi

SUREFIRE_PLUGIN="org.apache.maven.plugins:maven-surefire-plugin"
JACOCO_PLUGIN="org.jacoco:jacoco-maven-plugin"
SINGLE_MODE_MODULES="babble-runtime,babble-core,babble-backend-jvm,babble-backend-wasm,babble-syntax,babble-lsp,babble-crib"
UNIT_COV_SINGLE_MODE_MODULES="babble-runtime,babble-core,babble-backend-jvm,babble-backend-wasm"
FAST_SINGLE_MODE_MODULES="${SINGLE_MODE_MODULES},babble-maven-plugin"
MULTI_MODE_MODULES="babble-cli,babble-tests"
UNIT_INTERP_PL=()
[[ -n "${BUILD_MODULES}" ]] && UNIT_INTERP_PL=(-pl "${BUILD_MODULES}")

ABORT_FILE="${LOG_DIR}/.abort"
rm -f "${ABORT_FILE}"

run_babblebabble_engines_body() {
    local skip_compile="${1:-0}"
    local bb_mvn=(mvn -B -f examples/babblebabble/pom.xml)
    if [[ -n "${BABBLE_CI_M2:-}" ]]; then
        bb_mvn+=(-Dmaven.repo.local="${BABBLE_CI_M2}")
    fi
    local bb_out="${OUTCOMES_DIR}/babblebabble"
    mkdir -p "${bb_out}"
    local filter_args=()
    [[ -n "${BATEST_FILTER}" ]] && filter_args+=(-Dbatest.filter="${BATEST_FILTER}")

    if [[ "${RUN_COVERAGE}" -eq 1 ]]; then
        "${bb_mvn[@]}" -Pjacoco test \
            -Dtest=BabbleBabbleJvmEngineTestCase \
            -Dbatest.record="${bb_out}" \
            "${filter_args[@]}"
        if [[ -f examples/babblebabble/target/jacoco-interpreter-babble-jvm-o2.exec ]]; then
            mkdir -p babble-tests/target/batest-shards/babblebabble
            cp examples/babblebabble/target/jacoco-interpreter-babble-jvm-o2.exec \
                babble-tests/target/batest-shards/babblebabble/
        fi
        if [[ "${SKIP_WASM}" -eq 0 ]]; then
            "${bb_mvn[@]}" surefire:test \
                -Dtest=BabbleBabbleWasmEngineTestCase \
                -Dbatest.record="${bb_out}" \
                "${filter_args[@]}"
        fi
        return 0
    fi

    if [[ "${skip_compile}" -eq 0 ]]; then
        "${bb_mvn[@]}" test-compile
    fi

    if [[ -n "${BATEST_FILTER}" ]]; then
        "${bb_mvn[@]}" surefire:test \
            -Dtest=BabbleBabbleJvmEngineTestCase \
            -Dbatest.record="${bb_out}" \
            "${filter_args[@]}"
        if [[ "${SKIP_WASM}" -eq 0 ]]; then
            "${bb_mvn[@]}" surefire:test \
                -Dtest=BabbleBabbleWasmEngineTestCase \
                -Dbatest.record="${bb_out}" \
                "${filter_args[@]}"
        fi
    else
        # Unfiltered corpus (~8,500 cases): fan out 4 shards in parallel with isolated
        # temp/report/outcome dirs, matching .github/workflows/maven.yml's babblebabble-engines.
        local shard_pids=() s
        for s in 0 1 2 3; do
            mkdir -p "${bb_out}/jvm-s${s}"
            "${bb_mvn[@]}" surefire:test \
                -DtempDir="surefire-bb-jvm-s${s}" \
                -DreportsDirectory="target/surefire-reports-bb-jvm-s${s}" \
                -Dtest=BabbleBabbleJvmEngineTestCase \
                -Dbatest.record="${bb_out}/jvm-s${s}" \
                -Dbatest.shard="${s}/4" &
            shard_pids+=($!)
        done
        local sp fail_shard=0
        for sp in "${shard_pids[@]}"; do
            wait "${sp}" || fail_shard=1
        done
        if [[ "${fail_shard}" -ne 0 ]]; then
            return 1
        fi
        if [[ "${SKIP_WASM}" -eq 0 ]]; then
            shard_pids=()
            for s in 0 1 2 3; do
                mkdir -p "${bb_out}/wasm-s${s}"
                "${bb_mvn[@]}" surefire:test \
                    -DtempDir="surefire-bb-wasm-s${s}" \
                    -DreportsDirectory="target/surefire-reports-bb-wasm-s${s}" \
                    -Dtest=BabbleBabbleWasmEngineTestCase \
                    -Dbatest.record="${bb_out}/wasm-s${s}" \
                    -Dbatest.shard="${s}/4" &
                shard_pids+=($!)
            done
            for sp in "${shard_pids[@]}"; do
                wait "${sp}" || fail_shard=1
            done
            if [[ "${fail_shard}" -ne 0 ]]; then
                return 1
            fi
        fi
    fi
}

run_job_cmd() {
    local job="$1"
    local log="${LOG_DIR}/${job}.log"
    local sf_tmp="-DtempDir=surefire-${job}"
    local record_args=()
    [[ "${RECORD_OUTCOMES}" -eq 1 ]] && record_args+=(-Dbatest.record="${OUTCOMES_DIR}")
    local browser_smoke_args=()
    [[ "${EFFECTIVE_REQUIRE_BROWSER}" -eq 1 ]] && browser_smoke_args+=(--require-browser)
    local t0 t1 rc
    t0="$(now_s)"
    rc=0
    case "${job}" in
        unit-modules)
            "${MVN_BASE[@]}" -pl "${FAST_SINGLE_MODE_MODULES}" "${SUREFIRE_PLUGIN}:test@default-test" \
                "${sf_tmp}" -Dtest="${UNIT_TEST_SPEC}" "${UNIT_FAIL_IF_NONE[@]}" \
                -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            ;;
        unit-interpreter)
            "${MVN_BASE[@]}" "${UNIT_INTERP_PL[@]}" "${SUREFIRE_PLUGIN}:test@default-test" \
                "${sf_tmp}" -Dtest="${UNIT_TEST_SPEC}" "${UNIT_FAIL_IF_NONE[@]}" \
                -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            ;;
        unit-compiler-jvm-O1)
            "${MVN_BASE[@]}" -pl "${MULTI_MODE_MODULES}" "${SUREFIRE_PLUGIN}:test@compiled-tests" \
                "${sf_tmp}" -Dtest="${UNIT_TEST_SPEC}" "${UNIT_FAIL_IF_NONE[@]}" \
                -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            ;;
        unit-compiler-jvm-O0)
            "${MVN_BASE[@]}" -pl "${MULTI_MODE_MODULES}" "${SUREFIRE_PLUGIN}:test@compiled-tests-O0" \
                "${sf_tmp}" -Dtest="${UNIT_TEST_SPEC}" "${UNIT_FAIL_IF_NONE[@]}" \
                -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            ;;
        unit-compiler-jvm-O2)
            "${MVN_BASE[@]}" -PO2 -pl "${MULTI_MODE_MODULES}" "${SUREFIRE_PLUGIN}:test@compiled-tests-O2" \
                "${sf_tmp}" -Dtest="${UNIT_TEST_SPEC}" "${UNIT_FAIL_IF_NONE[@]}" \
                -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            ;;
        unit-coverage)
            (
                "${MVN_BASE[@]}" -Pbatest -pl "${UNIT_COV_SINGLE_MODE_MODULES}" \
                    "${JACOCO_PLUGIN}:prepare-agent@prepare-agent-unit" \
                    "${SUREFIRE_PLUGIN}:test@default-test" \
                    -Dsurefire.failIfNoSpecifiedTests=false \
                    "${sf_tmp}" -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}"
                "${MVN_BASE[@]}" -Pbatest -pl "${MULTI_MODE_MODULES}" \
                    "${JACOCO_PLUGIN}:prepare-agent@prepare-agent-unit" \
                    "${SUREFIRE_PLUGIN}:test@unit-coverage" \
                    "${sf_tmp}" -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}"
            ) >"${log}" 2>&1 || rc=$?
            ;;
        batest-interpreter)
            if [[ "${RUN_COVERAGE}" -eq 0 ]]; then
                "${MVN_BASE[@]}" -pl babble-tests "${SUREFIRE_PLUGIN}:test@default-test" \
                    "${sf_tmp}" -Dtest=BatestTestCase \
                    -Dbatest.filter="${BATEST_FILTER}" \
                    "${record_args[@]}" \
                    -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            else
                "${MVN_BASE[@]}" -Pbatest -pl babble-tests \
                    "${JACOCO_PLUGIN}:prepare-agent@prepare-agent-interpret" \
                    "${SUREFIRE_PLUGIN}:test@default-test" \
                    "${sf_tmp}" -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            fi
            ;;
        batest-compiler-jvm-O1)
            if [[ "${RUN_COVERAGE}" -eq 0 ]]; then
                "${MVN_BASE[@]}" -pl babble-tests "${SUREFIRE_PLUGIN}:test@compiled-tests" \
                    "${sf_tmp}" -Dtest=BatestTestCase \
                    -Dbatest.filter="${BATEST_FILTER}" \
                    "${record_args[@]}" \
                    -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            else
                "${MVN_BASE[@]}" -Pbatest -pl babble-tests \
                    "${JACOCO_PLUGIN}:prepare-agent@prepare-agent-compile" \
                    "${SUREFIRE_PLUGIN}:test@compiled-tests" \
                    "${sf_tmp}" -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            fi
            ;;
        batest-compiler-jvm-O0)
            if [[ "${RUN_COVERAGE}" -eq 0 ]]; then
                "${MVN_BASE[@]}" -pl babble-tests "${SUREFIRE_PLUGIN}:test@compiled-tests-O0" \
                    "${sf_tmp}" -Dtest=BatestTestCase \
                    -Dbatest.filter="${BATEST_FILTER}" \
                    "${record_args[@]}" \
                    -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            else
                "${MVN_BASE[@]}" -Pbatest -pl babble-tests \
                    "${JACOCO_PLUGIN}:prepare-agent@prepare-agent-compile-O0" \
                    "${SUREFIRE_PLUGIN}:test@compiled-tests-O0" \
                    "${sf_tmp}" -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            fi
            ;;
        batest-compiler-jvm-O2)
            if [[ "${RUN_COVERAGE}" -eq 0 ]]; then
                "${MVN_BASE[@]}" -PO2 -pl babble-tests "${SUREFIRE_PLUGIN}:test@compiled-tests-O2" \
                    "${sf_tmp}" -Dtest=BatestTestCase \
                    -Dbatest.filter="${BATEST_FILTER}" \
                    "${record_args[@]}" \
                    -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            else
                "${MVN_BASE[@]}" -Pbatest -pl babble-tests \
                    "${JACOCO_PLUGIN}:prepare-agent@prepare-agent-compile-O2" \
                    "${SUREFIRE_PLUGIN}:test@compiled-tests-O2" \
                    "${sf_tmp}" -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            fi
            ;;
        batest-compiler-wasm-O0|batest-compiler-wasm-O1|batest-compiler-wasm-O2)
            # Each Wasm engine shares a JVM compiler engine's Surefire execution; under the
            # coverage gate it records its own JaCoCo profile, merged into jacoco-all-engines.exec.
            local wasm_level="${job##*-}"
            local wasm_exec=compiled-tests wasm_profiles=()
            case "${wasm_level}" in
                O0) wasm_exec=compiled-tests-O0 ;;
                O2) wasm_exec=compiled-tests-O2; wasm_profiles=(-PO2) ;;
            esac
            local wasm_agent=()
            if [[ "${RUN_COVERAGE}" -eq 1 ]]; then
                wasm_profiles=("-Pbatest${wasm_profiles[0]:+,O2}")
                wasm_agent=("${JACOCO_PLUGIN}:prepare-agent@prepare-agent-compiler-wasm-${wasm_level,,}")
            fi
            "${MVN_BASE[@]}" "${wasm_profiles[@]}" -pl babble-tests "${wasm_agent[@]}" \
                "${SUREFIRE_PLUGIN}:test@${wasm_exec}" \
                "${sf_tmp}" -Dtest=WasmBatestTestCase \
                -Dbatest.filter="${BATEST_FILTER}" \
                "${record_args[@]}" \
                -Dsurefire.jvmArgs="${SUREFIRE_JVM_ARGS}" >"${log}" 2>&1 || rc=$?
            ;;
        plugin-its)
            "${MVN_BASE[@]}" -pl babble-maven-plugin \
                -DskipTests -Dinvoker.skip=false -Dspotless.check.skip=true verify >"${log}" 2>&1 || rc=$?
            ;;
        argon)
            (
                local ray_mvn=(mvn -B -f examples/raytracer/pom.xml)
                if [[ -n "${BABBLE_CI_M2:-}" ]]; then
                    ray_mvn+=(-Dmaven.repo.local="${BABBLE_CI_M2}")
                fi
                "${ray_mvn[@]}" package
                java -jar examples/raytracer/target/raytracer-ppm.jar > "${LOG_DIR}/raytracer-jar.ppm"
                cmp -s "${LOG_DIR}/raytracer-jar.ppm" examples/raytracer/assets/scene.ppm
                if [[ "${SKIP_WASM}" -eq 0 ]]; then
                    local node_args=()
                    if node --experimental-wasm-exnref -e "" >/dev/null 2>&1; then
                        node_args+=(--experimental-wasm-exnref)
                    fi
                    node "${node_args[@]}" examples/raytracer/target/raytracer-ppm.mjs > "${LOG_DIR}/raytracer-wasm.ppm"
                    cmp -s "${LOG_DIR}/raytracer-wasm.ppm" examples/raytracer/assets/scene.ppm
                    node src/tools/smoke_browser_pages.mjs --raytracer examples/raytracer "${browser_smoke_args[@]}"
                fi
            ) >"${log}" 2>&1 || rc=$?
            ;;
        doom)
            (
                local doom_mvn=(mvn -B -f examples/doom/pom.xml)
                if [[ -n "${BABBLE_CI_M2:-}" ]]; then
                    doom_mvn+=(-Dmaven.repo.local="${BABBLE_CI_M2}")
                fi
                if [[ "${SKIP_WASM}" -eq 0 ]]; then
                    "${doom_mvn[@]}" verify
                    node src/tools/smoke_browser_pages.mjs --doom examples/doom "${browser_smoke_args[@]}"
                else
                    "${doom_mvn[@]}" package
                fi
            ) >"${log}" 2>&1 || rc=$?
            ;;
        babblebabble)
            (
                local bb_mvn=(mvn -B -f examples/babblebabble/pom.xml)
                if [[ -n "${BABBLE_CI_M2:-}" ]]; then
                    bb_mvn+=(-Dmaven.repo.local="${BABBLE_CI_M2}")
                fi
                if [[ "${SKIP_WASM}" -eq 1 ]]; then
                    bb_mvn+=(-Dbabble.skipWasm=true)
                fi
                if [[ "${EFFECTIVE_REQUIRE_BROWSER}" -eq 1 ]]; then
                    bb_mvn+=(-Dbabble.requireBrowser=true)
                fi
                "${bb_mvn[@]}" verify
                if [[ "${RUN_BABBLEBABBLE_ENGINES}" -eq 1 ]]; then
                    run_babblebabble_engines_body 1
                fi
            ) >"${log}" 2>&1 || rc=$?
            ;;
        babblebabble-engines)
            (
                run_babblebabble_engines_body 0
            ) >"${log}" 2>&1 || rc=$?
            ;;
        formal)
            (
                ./formal/verify.sh
                if [[ "${RECORD_OUTCOMES}" -eq 1 ]]; then
                    mkdir -p "${OUTCOMES_DIR}/lean"
                    (
                        cd formal
                        ./.lake/build/bin/babble-core --batest ../babble-tests/src/test/batest --featherweight \
                            --root ../babble-tests/src/test/batest \
                            --outcomes "${OUTCOMES_DIR}/lean/outcomes-lean.jsonl"
                    )
                fi
            ) >"${log}" 2>&1 || rc=$?
            ;;
        vscode)
            (
                cd editors/vscode
                if [[ ! -d node_modules || ! -f node_modules/.package-lock.json || package-lock.json -nt node_modules/.package-lock.json ]]; then
                    npm ci
                fi
                npm run typecheck
                npm run build
                npm run check:licenses
                npm test
            ) >"${log}" 2>&1 || rc=$?
            ;;
        jdk27-canary)
            (
                local jdk27_args="-Xmx${HEAP_MB}m -XX:+UseParallelGC -XX:-OmitStackTraceInFastThrow --illegal-final-field-mutation=deny --enable-native-access=ALL-UNNAMED"
                "${MVN_BASE[@]}" test -pl babble-runtime,babble-core,babble-backend-jvm,babble-cli \
                    -Dspotless.check.skip=true "${sf_tmp}" \
                    -Dsurefire.jvmArgs="${jdk27_args}"
                "${MVN_BASE[@]}" -pl babble-tests "${SUREFIRE_PLUGIN}:test@compiled-tests" \
                    "${sf_tmp}" \
                    -Dtest=AxiomsTestCase,BytecodeEffectAnalyzerTestCase,CallableHandlesAndNamesTestCase \
                    -Dsurefire.jvmArgs="${jdk27_args}"
            ) >"${log}" 2>&1 || rc=$?
            ;;
        babble-gpu-wgpu)
            (
                local wgpu_mvn=(mvn -B -f babble-gpu-wgpu/pom.xml)
                if [[ -n "${BABBLE_CI_M2:-}" ]]; then
                    wgpu_mvn+=(-Dmaven.repo.local="${BABBLE_CI_M2}")
                fi
                "${wgpu_mvn[@]}" install
            ) >"${log}" 2>&1 || rc=$?
            ;;
        babble-llm)
            (
                local llm_mvn=(mvn -B -f babble-llm/pom.xml)
                if [[ -n "${BABBLE_CI_M2:-}" ]]; then
                    llm_mvn+=(-Dmaven.repo.local="${BABBLE_CI_M2}")
                fi
                if [[ "${RUN_GPU_WGPU}" -eq 1 ]]; then
                    local wgpu_mvn=(mvn -B -f babble-gpu-wgpu/pom.xml)
                    if [[ -n "${BABBLE_CI_M2:-}" ]]; then
                        wgpu_mvn+=(-Dmaven.repo.local="${BABBLE_CI_M2}")
                    fi
                    "${wgpu_mvn[@]}" install
                fi
                "${llm_mvn[@]}" verify
                if [[ "${RUN_GPU_WGPU}" -eq 1 ]]; then
                    "${llm_mvn[@]}" surefire:test -Pgpu -Dtest=LlmWgpuTestCase
                fi
            ) >"${log}" 2>&1 || rc=$?
            ;;
        babble-zstd)
            (
                local zstd_mvn=(mvn -B -f babble-zstd/pom.xml)
                if [[ -n "${BABBLE_CI_M2:-}" ]]; then
                    zstd_mvn+=(-Dmaven.repo.local="${BABBLE_CI_M2}")
                fi
                "${zstd_mvn[@]}" verify
            ) >"${log}" 2>&1 || rc=$?
            ;;
        *)
            echo "Unknown job: ${job}" >"${log}"
            rc=2
            ;;
    esac
    t1="$(now_s)"
    if [[ "${rc}" -ne 0 && -f "${ABORT_FILE}" ]]; then
        echo "ABORTED $((t1 - t0))" > "${LOG_DIR}/${job}.status"
        return 0
    fi
    echo "${rc} $((t1 - t0))" > "${LOG_DIR}/${job}.status"
    if [[ "${rc}" -eq 0 ]]; then
        printf "  %s✓%s %-24s %s\n" "${C_GREEN}" "${C_RESET}" "${job}" "$(fmt_duration $((t1 - t0)))"
    else
        printf "  %s✗%s %-24s %s (exit %d, log: target/ci-local/%s.log)\n" \
            "${C_RED}" "${C_RESET}" "${job}" "$(fmt_duration $((t1 - t0)))" "${rc}" "${job}"
    fi
    return "${rc}"
}

# Launch jobs up to MAX_CONCURRENT at a time; bail early on first failure unless --keep-going.
declare -A PID_TO_JOB=()
RUNNING=0
LAUNCHED_COUNT=0
ABORTED_EARLY=0

reap_one_wave() {
    wait -n 2>/dev/null || true
    local new_active=()
    local p j rc dur
    for p in "${ACTIVE_PIDS[@]}"; do
        if kill -0 "${p}" 2>/dev/null; then
            new_active+=("${p}")
        else
            wait "${p}" 2>/dev/null || true
            j="${PID_TO_JOB[${p}]}"
            rc=1
            if [[ -f "${LOG_DIR}/${j}.status" ]]; then
                read -r rc dur < "${LOG_DIR}/${j}.status" || rc=1
            fi
            if [[ "${rc}" != "0" && "${rc}" != "ABORTED" ]]; then
                FAILED_JOBS+=("${j}")
            fi
        fi
    done
    ACTIVE_PIDS=("${new_active[@]}")
    RUNNING="${#ACTIVE_PIDS[@]}"

    if [[ "${FAIL_FAST}" -eq 1 && "${#FAILED_JOBS[@]}" -gt 0 && "${ABORTED_EARLY}" -eq 0 ]]; then
        ABORTED_EARLY=1
        : > "${ABORT_FILE}"
        if (( ${#ACTIVE_PIDS[@]} > 0 )); then
            local running_names=()
            for p in "${ACTIVE_PIDS[@]}"; do
                running_names+=("${PID_TO_JOB[${p}]}")
            done
            echo "  ${C_YELLOW}! Fail-fast: ${FAILED_JOBS[0]} failed; cancelling ${#ACTIVE_PIDS[@]} running job(s) (${running_names[*]})...${C_RESET}"
            stop_pids_tree "${ACTIVE_PIDS[@]}"
            for p in "${ACTIVE_PIDS[@]}"; do
                wait "${p}" 2>/dev/null || true
            done
            ACTIVE_PIDS=()
            RUNNING=0
        fi
    fi
}

for job in "${PLANNED_JOBS[@]}"; do
    while (( RUNNING >= MAX_CONCURRENT )); do
        reap_one_wave
    done
    if [[ "${ABORTED_EARLY}" -eq 1 ]]; then
        break
    fi

    run_job_cmd "${job}" &
    pid=$!
    ACTIVE_PIDS+=("${pid}")
    PID_TO_JOB["${pid}"]="${job}"
    RUNNING="${#ACTIVE_PIDS[@]}"
    LAUNCHED_COUNT=$((LAUNCHED_COUNT + 1))
done

if [[ "${ABORTED_EARLY}" -eq 1 && "${LAUNCHED_COUNT}" -lt "${TOTAL_JOBS}" ]]; then
    echo "  ${C_YELLOW}! Skipped $((TOTAL_JOBS - LAUNCHED_COUNT)) queued job(s) due to earlier failure${C_RESET}"
fi

# Wait for remaining background jobs (or stop immediately on fail-fast).
while (( RUNNING > 0 )); do
    reap_one_wave
done
ACTIVE_PIDS=()

P2_END="$(now_s)"
fi

# ------------------------------------------------------------------ Phase 3: coverage & BIP067 engine gate
RUN_REPORT=0
if [[ "${REPORT_ONLY}" -eq 1 || "${RUN_COVERAGE}" -eq 1 ]]; then
    if (( ${#FAILED_JOBS[@]} == 0 )); then
        RUN_REPORT=1
    else
        echo "${C_YELLOW}Skipping Phase 3 batest-report due to Phase 2 failure(s)${C_RESET}"
    fi
fi

RUN_ENGINE_GATE_PHASE=0
if [[ "${REPORT_ONLY}" -eq 0 && ( "${RUN_ENGINE_GATE}" -eq 1 || ( "${RUN_COVERAGE}" -eq 1 && -z "${COVERAGE_SCOPES}" ) ) && "${#RECORDED_ENGINES[@]}" -gt 0 ]]; then
    if (( ${#FAILED_JOBS[@]} == 0 )); then
        RUN_ENGINE_GATE_PHASE=1
    else
        echo "${C_YELLOW}Skipping Phase 3 batest-engine-gate due to Phase 2 failure(s)${C_RESET}"
    fi
fi

REPORT_RC=0
ENGINE_GATE_RC=0
P3_DUR=0
if [[ "${RUN_REPORT}" -eq 1 ]]; then
    if [[ -n "${COVERAGE_SCOPES}" ]]; then
        banner "Phase 3: Scoped JaCoCo coverage gate (${COVERAGE_SCOPES})"
    else
        banner "Phase 3: 7-scope JaCoCo coverage (.batest >= 80%, combined >= 90%) & 4-way batest parity gate"
    fi
    P3_START="$(now_s)"
    REPORT_LOG="${LOG_DIR}/batest-report.log"
    REPORT_CMD=("${MVN_BASE[@]}" -Pbatest -DskipTests -Dspotless.check.skip=true)
    if [[ -n "${INSPECT_CLASSES}" ]]; then
        REPORT_CMD+=(-Dbatest.inspect="${INSPECT_CLASSES}")
    fi
    if [[ -n "${COVERAGE_SCOPES}" ]]; then
        REPORT_CMD+=(-Dbatest.scopes="${COVERAGE_SCOPES}")
    fi
    if [[ "${REPORT_ONLY}" -eq 1 ]]; then
        REPORT_CMD+=(-pl babble-tests exec:java@batest-report)
        if [[ -n "${INSPECT_CLASSES}" ]]; then
            REPORT_CMD+=(-Dbatest.minLinePct=0 -Dbatest.minBranchPct=0 -Dbatest.minCombinedLinePct=0 -Dbatest.minCombinedBranchPct=0)
        fi
    else
        REPORT_CMD+=(verify)
    fi
    if "${REPORT_CMD[@]}" >"${REPORT_LOG}" 2>&1; then
        REPORT_RC=0
    else
        REPORT_RC=$?
    fi
    P3_END="$(now_s)"
    P3_DUR=$((P3_DUR + P3_END - P3_START))

    if [[ "${REPORT_RC}" -eq 0 ]]; then
        echo "${C_GREEN}✓${C_RESET} batest-report passed ($(fmt_duration $((P3_END - P3_START))))"
        if [[ "${QUIET_REPORT}" -eq 0 && -f "${REPORT_LOG}" ]]; then
            echo ""
            if [[ -n "${INSPECT_CLASSES}" ]]; then
                awk '/^=== INSPECT:/{p=1} p' "${REPORT_LOG}"
            else
                awk '/^=== BATEST RESULTS/{p=1} /^=== TOP UNCOVERED BY/{p=0} p' "${REPORT_LOG}"
            fi
        fi
    else
        echo "${C_RED}✗${C_RESET} batest-report FAILED ($(fmt_duration $((P3_END - P3_START))), exit ${REPORT_RC})"
        if [[ -n "${INSPECT_CLASSES}" && -f "${REPORT_LOG}" ]]; then
            awk '/^=== INSPECT:/{p=1} p' "${REPORT_LOG}"
        fi
        FAILED_JOBS+=("batest-report")
    fi
fi

if [[ "${RUN_ENGINE_GATE_PHASE}" -eq 1 && ( "${FAIL_FAST}" -eq 0 || "${#FAILED_JOBS[@]}" -eq 0 ) ]]; then
    ENGINES_CSV="$(IFS=,; printf '%s' "${RECORDED_ENGINES[*]}")"
    banner "Phase 3: BIP067 engine gate (${ENGINES_CSV})"
    EG_START="$(now_s)"
    EG_LOG="${LOG_DIR}/batest-engine-gate.log"
    EG_CMD=(
        "${MVN_BASE[@]}" -Pbatest -pl babble-tests
        org.codehaus.mojo:exec-maven-plugin:java@batest-engine-gate
        -Dbatest.engines="${ENGINES_CSV}"
        -Dbatest.outcomes="${OUTCOMES_DIR}"
    )
    if [[ -n "${BATEST_FILTER}" ]]; then
        EG_CMD+=(-Dbatest.filter="${BATEST_FILTER}")
    fi
    if "${EG_CMD[@]}" >"${EG_LOG}" 2>&1; then
        ENGINE_GATE_RC=0
    else
        ENGINE_GATE_RC=$?
    fi
    EG_END="$(now_s)"
    P3_DUR=$((P3_DUR + EG_END - EG_START))

    if [[ "${ENGINE_GATE_RC}" -eq 0 ]]; then
        echo "${C_GREEN}✓${C_RESET} batest-engine-gate passed ($(fmt_duration $((EG_END - EG_START))))"
        if [[ "${QUIET_REPORT}" -eq 0 && -f "${EG_LOG}" ]]; then
            awk '/^BIP067 engine matrix/{p=1} /^\[INFO\]/{if(p) exit} p' "${EG_LOG}"
        fi
    else
        echo "${C_RED}✗${C_RESET} batest-engine-gate FAILED ($(fmt_duration $((EG_END - EG_START))), exit ${ENGINE_GATE_RC})"
        if [[ -f "${EG_LOG}" ]]; then
            grep -E '^(BIP067|  engine|  interpreter-|  compiler-|  verifier-|PROBLEM |FLOOR )' "${EG_LOG}" | head -n 60 || true
        fi
        FAILED_JOBS+=("batest-engine-gate")
    fi
fi

# ------------------------------------------------------------------ summary
END_ALL="$(now_s)"
TOTAL_DUR=$((END_ALL - START_ALL))

banner "Summary (total $(fmt_duration "${TOTAL_DUR}"): build $(fmt_duration $((P1_END - P1_START))), parallel $(fmt_duration $((P2_END - P2_START)))$( (( RUN_REPORT || RUN_ENGINE_GATE_PHASE )) && printf ', report %s' "$(fmt_duration "${P3_DUR}")" ))"

if (( ${#FAILED_JOBS[@]} == 0 )); then
    echo "${C_BOLD}${C_GREEN}ALL CI CHECKS PASSED${C_RESET}"
    exit 0
fi

echo "${C_BOLD}${C_RED}FAILED JOBS (${#FAILED_JOBS[@]}): ${FAILED_JOBS[*]}${C_RESET}"
for job in "${FAILED_JOBS[@]}"; do
    log="${LOG_DIR}/${job}.log"
    echo ""
    echo "${C_BOLD}${C_RED}--- ${job} (tail of target/ci-local/${job}.log) ---${C_RESET}"
    if [[ -f "${log}" ]]; then
        grep -E '^\[ERROR\]|Failures:|Errors:|AssertionFailedError|CompileError|FAILED|Exception:' "${log}" | tail -n 30 || true
        echo "--- last 25 lines ---"
        tail -n 25 "${log}"
    fi
done
exit 1
