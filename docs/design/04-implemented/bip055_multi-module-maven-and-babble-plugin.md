# BIP055: Multi-Module Maven Split and `babble-maven-plugin`

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                   |
|----------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 055                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Date**       | 2026-12-03                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **Status**     | Implemented (`BIP055-D1`–`BIP055-D9` settled; `BIP055-I1`–`BIP055-I5` implemented)                                                                                                                                                                                                                                                                                                                                                |
| **Depends on** | [bip006_module-sources-and-aot.md](bip006_module-sources-and-aot.md), [bip009_test-coverage.md](../06-archived/bip009_test-coverage.md), [bip025_compile-to-wasm.md](bip025_compile-to-wasm.md), [bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md), [bip041_crib-server.md](bip041_crib-server.md), [bip051_standard-library.md](bip051_standard-library.md)                                                     |
| **Amends**     | [bip006_module-sources-and-aot.md](bip006_module-sources-and-aot.md) (`BIP006-D1`, `BIP006-D8`), [bip018_tracking-java-improvements.md](../03-in-progress/bip018_tracking-java-improvements.md) (`BIP018-P1`), [bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md) (`BIP035-D2`, standalone `examples/babblebabble` dogfood module), [bip041_crib-server.md](bip041_crib-server.md) (standalone `babble-crib` CLI) |
| **Unblocks**   | First-class Maven builds for Babble and mixed Java/Babble projects (`babble-maven-plugin`), compile-time module boundary enforcement, clean `jlink`-ready `babble-runtime`, standalone `babble-crib`, and pluggable backends (`BIP018`, `BIP050`)                                                                                                                                                                                 |

---

## 1. Summary

Today, Babble is a single Maven module (`org.babblelang:babble` in [`pom.xml`](../../../pom.xml)) that compiles every subsystem together — runtime, parser, type/effect checker, HIR/optimizer, interpreter, JVM backend, WebAssembly 3.0 backend, standard library, CLI/REPL/JLine, formatter, `-dev-server`, `batest`, and `-crib` — into one JAR plus a classifier `babble-<version>-runtime.jar`. Architectural isolation is enforced only *after* compilation by bytecode-scanning tests (`RuntimeBoundaryTestCase`, `ArchitectureBoundaryTestCase`), and a Maven plugin (`packaging = maven-plugin`) cannot exist as a classifier of that single module (`BIP006-D8`).

This BIP delivers two coupled improvements:

1. **A layered multi-module Maven reactor (`org.babblelang:babble-parent`)** splitting Babble into 8 focused modules (`babble-runtime`, `babble-core`, `babble-backend-jvm`, `babble-backend-wasm`, `babble-cli`, `babble-crib`, `babble-maven-plugin`, and `babble-tests`) with compile-time acyclic dependency enforcement, zero split packages, `ServiceLoader` backend SPIs, a `java.base`-only JPMS `module-info.java` on `babble-runtime`, and a standalone `babble-crib` developer tool. *(Subsequent amendments added `babble-lsp` in [BIP086](../03-in-progress/bip086_babble-lsp-and-wasm.md) and `babble-syntax` as a 10th module hosting the shared pure-Babble parser and formatter with classpath `.ba` module resolution across reactor JARs.)*
2. **`babble-maven-plugin` (`org.babblelang:babble-maven-plugin`)**, a `javac`-like Maven plugin for compiling `.ba` source trees (`src/main/babble` → `target/classes`, `src/test/babble` → `target/test-classes`) inside standard `<packaging>jar</packaging>` projects — alongside `babble:package-jar` (reproducible tree-shaken executable JARs), `babble:compile-wasm` (WebAssembly 3.0 `.wasm`/`.mjs`), `babble:format` / `babble:format-check`, target-classpath `ClassLoader` isolation for mixed Java+Babble builds, and phased incremental compilation.

### 1.1 What Changes From Today

|           Aspect            |                                                                                                             Today (single module)                                                                                                              |                                                                                                                                                            After `BIP055`                                                                                                                                                            |
|-----------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Runtime distribution**    | Classifier JAR `babble-<version>-runtime.jar` sharing the compiler POM's dependencies (`BIP006-D1`).                                                                                                                                           | First-class artifact `org.babblelang:babble-runtime` (`java.base`-only, zero external deps, JPMS `module-info.java`, includes `org.babblelang.effects`).                                                                                                                                                                             |
| **Backend separation**      | `BabbleScriptEngine` and `Babblec` directly import `backend.jvm` and `backend.wasm`; `ArchitectureBoundaryTestCase` polices isolation post-compile.                                                                                            | `babble-core` defines `ServiceLoader` backend SPIs; `babble-backend-jvm` and `babble-backend-wasm` are sibling modules that cannot import each other at compile time.                                                                                                                                                                |
| **CLI vs. `-crib`**         | `java -jar target/babble-1.0-SNAPSHOT.jar -crib` bundles `batest` and `crib` inside the end-user CLI JAR (`BIP041`).                                                                                                                           | `babble-cli` is end-user tooling only (REPL, runner, `-compile`, `-format`, `-axioms`, `-dev-server`); `babble-crib` is its own standalone runnable JAR (`java -jar babble-crib/target/babble-crib-<version>.jar`).                                                                                                                  |
| **Building `.ba` in Maven** | No Maven plugin; `babblec` only writes single-entrypoint fat JARs or `.wasm` via CLI (`BIP006-D8`).                                                                                                                                            | `babble-maven-plugin` compiles `.ba` source directories to `target/classes` / `target/test-classes` (like `maven-compiler-plugin`), formats `.ba` files, and optionally packages tree-shaken JARs or Wasm bundles.                                                                                                                   |
| **Unit tests & coverage**   | All unit tests and `.batest.md` specs live in one module; `jacoco:report` reads one `target/classes`.                                                                                                                                          | Unit tests live next to each module (`babble-runtime` runs in 1 JVM without the compiler); `babble-tests` runs `.batest.md` + cross-module tests and aggregates all 7 `-Pbatest` coverage scopes via `jacoco:report-aggregate`.                                                                                                      |
| **Examples & dogfooding**   | `examples/raytracer` is CLI-only (compiled in `ExamplesTestCase`), and `babblebabble` (`src/main/babble/babblebabble/` + `org.babblelang.babblebabble`) ships as raw classpath resources lazily compiled inside the main module (`BIP035-D2`). | `examples/raytracer/pom.xml` and `examples/babblebabble/pom.xml` both dogfood `babble-maven-plugin` as standalone mixed Java+Babble+Wasm projects outside default `<modules>` (verified in CI and `maven-invoker-plugin`), with `babblebabble` pre-compiled at build time and discovered by `Mode.BABBLEBABBLE` via `ServiceLoader`. |

### 1.2 Non-Goals

- **Cross-JAR Babble library imports and a binary `.bameta` ABI (`BIP055-D5`).** In v1, `babble:compile` resolves `.ba` imports within the current Maven module's source root, embedded `std/`, and explicit `<searchPaths>`. Cross-JAR Babble-to-Babble dependencies and serialized `TypedModuleSummary` metadata are deferred to a follow-up BIP once `BIP053` and `BIP054` settle `TypedModuleSummary` and `CallContract`.
- **Removing ASM from `babble-core`.** Today `BytecodeEffectAnalyzer` in `org.babblelang.analysis` uses `org.ow2.asm.ClassReader`. Swapping ASM for JDK 24+'s `java.lang.classfile` behind a `BytecodeInspector` SPI remains in `BIP018-P2`, which now layers cleanly onto `BIP055`'s module graph.
- **Custom `<packaging>babble</packaging>` Maven lifecycle extension.** Projects use standard `<packaging>jar</packaging>` with plugin executions (`BIP055-D4`).
- **JPMS `module-info.java` on compiler/CLI/plugin modules.** Only `babble-runtime` gets a `module-info.java`; all other JARs publish `Automatic-Module-Name` (`BIP055-D9`).
- **Maven Central release automation, signing, and BOM publishing.** Module coordinates and POM hygiene stay Central-ready, but release pipelines are out of scope.

---

## 2. Multi-Module Maven Reactor (`BIP055-D1`, `BIP055-D3`, `BIP055-D7`, `BIP055-D9`)

### 2.1 Reactor Layout and Dependency Graph

The root `pom.xml` becomes `org.babblelang:babble-parent` (`packaging = pom`), managing shared plugin versions, dependency versions (`<dependencyManagement>`), Spotless formatting, repositories, and reactor `<modules>`:

```mermaid
flowchart TB
    RT["babble-runtime\n(common, effects, runtime.jvm)\njava.base only · module-info.java"]
    CORE["babble-core\n(parser, axioms, analysis, ir, opt,\nengine, interpreter, compiler, format, std/)"]
    JVM["babble-backend-jvm\n(backend.jvm, JvmAotCompiler,\nRuntimeShaker, FileModuleCompiler)"]
    WASM["babble-backend-wasm\n(backend.wasm, runtime.wasm,\nWasmAotCompiler)"]
    CLI["babble-cli\n(Main, Repl, Babblefmt,\nrepl/JLine, devserver)"]
    CRIB["babble-crib\n(batest, crib HTTP + JDWP)"]
    PLUGIN["babble-maven-plugin\n(org.babblelang.maven\npackaging = maven-plugin)"]
    TESTS["babble-tests\n(.batest.md, boundary & integration tests,\n-Pbatest jacoco:report-aggregate)"]

    CORE --> RT
    JVM --> CORE
    WASM --> CORE
    CLI --> CORE
    CLI --> JVM
    CLI --> WASM
    CRIB --> CORE
    CRIB --> JVM
    CRIB --> WASM
    PLUGIN --> CORE
    PLUGIN --> JVM
    PLUGIN --> WASM
    TESTS --> RT
    TESTS --> CORE
    TESTS --> JVM
    TESTS --> WASM
    TESTS --> CLI
    TESTS --> CRIB
```

Directory layout at repository root:

- `pom.xml` — `org.babblelang:babble-parent` (`packaging = pom`)
- `babble-runtime/` — `org.babblelang:babble-runtime`
- `babble-core/` — `org.babblelang:babble-core`
- `babble-backend-jvm/` — `org.babblelang:babble-backend-jvm`
- `babble-backend-wasm/` — `org.babblelang:babble-backend-wasm`
- `babble-cli/` — `org.babblelang:babble-cli`
- `babble-crib/` — `org.babblelang:babble-crib`
- `babble-maven-plugin/` — `org.babblelang:babble-maven-plugin`
- `babble-tests/` — `org.babblelang:babble-tests`, owning `babble-tests/src/test/batest/` (`.batest.md` specs), `babble-tests/src/test/coverage-gate.properties`, `babble-tests/src/test/AGENTS.md`, and the cross-module JUnit runners.
- `examples/raytracer/pom.xml` — standalone Maven dogfood project outside `<modules>` (§6.1).
- `examples/babblebabble/pom.xml` — standalone Maven dogfood project outside `<modules>` (`org.babblelang:babblebabble`, §6.2).

### 2.2 Package-to-Module Mapping and External Dependencies

Every Java package lives in **exactly one** Maven module (zero split packages). No existing `org.babblelang.*` class needs a package rename.

| Maven module (`artifactId`) |                                                                                                                                                 Packages & resources                                                                                                                                                 |                                                    Compile / runtime dependencies                                                     |              `Automatic-Module-Name` / JPMS              |
|-----------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------|
| **`babble-runtime`**        | `org.babblelang.common`, `org.babblelang.effects`, `org.babblelang.runtime.jvm.*`                                                                                                                                                                                                                                    | **None** (`java.base` only)                                                                                                           | Real `module-info.java`: `module org.babblelang.runtime` |
| **`babble-core`**           | `Babble.g4` → `org.babblelang.parser`, `org.babblelang.axioms.*` (+ `*.ba`), `org.babblelang.analysis.*`, `org.babblelang.ir.*`, `org.babblelang.opt.*`, `org.babblelang.engine.*` (including `engine.impl` interpreter), `org.babblelang.compiler`, `org.babblelang.format`, `resources/org/babblelang/std/**/*.ba` | `babble-runtime`, `antlr4-runtime`, `asm` (for `BytecodeEffectAnalyzer`); JDK `java.scripting`                                        | `org.babblelang.core`                                    |
| **`babble-backend-jvm`**    | `org.babblelang.backend.jvm`, `META-INF/services/` (`JvmScriptBackend`, `AotBackend`, `ModuleCompiler`)                                                                                                                                                                                                              | `babble-core`, `asm`, `asm-analysis`, optional `asm-util` (`-Dbabble.trace` / `-Dbabble.verify`)                                      | `org.babblelang.backend.jvm`                             |
| **`babble-backend-wasm`**   | `org.babblelang.backend.wasm`, `org.babblelang.runtime.wasm`, `META-INF/services/` (`AotBackend`)                                                                                                                                                                                                                    | `babble-core`, `jackson-jr-objects` (Node.js worker protocol; zero ASM codegen; zero `backend.jvm`)                                   | `org.babblelang.backend.wasm`                            |
| **`babble-cli`**            | `org.babblelang` (`Main`, `Repl`, `Babblefmt`), `org.babblelang.repl`, `org.babblelang.devserver`                                                                                                                                                                                                                    | `babble-core`, `babble-backend-jvm`, `babble-backend-wasm`, `jline-reader`, `jline-terminal-jni`; JDK `jdk.httpserver`                | `org.babblelang.cli`                                     |
| **`babble-crib`**           | `org.babblelang.batest`, `org.babblelang.crib`                                                                                                                                                                                                                                                                       | `babble-core`, `babble-backend-jvm`, `babble-backend-wasm`, `jackson-jr-objects`; JDK `jdk.httpserver`, `jdk.jdi`                     | `org.babblelang.crib`                                    |
| **`babble-maven-plugin`**   | `org.babblelang.maven` (`packaging = maven-plugin`)                                                                                                                                                                                                                                                                  | `babble-core`, `babble-backend-jvm`, `babble-backend-wasm`, `maven-plugin-api`, `maven-core`, `maven-plugin-annotations` (`provided`) | `org.babblelang.maven`                                   |
| **`babble-tests`**          | Cross-module integration tests, `BatestTestCase`, `WasmBatestTestCase`, `ArchitectureBoundaryTestCase`, `ExamplesTestCase`, `BatestCoverageReporter`                                                                                                                                                                 | All reactor modules (`test` scope), `junit-jupiter`, `org.jacoco.*`, `asm-util`                                                       | *(not published)*                                        |

**Why `org.babblelang.effects` lives in `babble-runtime` (`BIP055-D3`):** `Effect` and `@Pure`/`@IO`/`@Mut`/`@NotNull` are read by `analysis`, `ir`, and `opt` in `babble-core`, so placing them in `babble-backend-jvm` would create a cycle. Placing them in `babble-runtime` keeps them grouped with the JVM runtime, adds zero dependencies (`java.base` only), lets Java host code annotate APIs with `@Pure`/`@IO` using the same runtime dependency compiled Babble already needs, and costs zero bytes in tree-shaken AOT JARs (`RuntimeShaker` prunes unreachable classes).

**Why `org.babblelang.format` lives in `babble-core`:** both `babble-cli` (`-format`) and `babble-maven-plugin` (`babble:format` / `babble:format-check`) invoke the formatter. Keeping `org.babblelang.format` in `babble-core` (where it already depends only on `parser` and `engine`) lets `babble-maven-plugin` format `.ba` files without depending on `babble-cli` or pulling JLine.

**Why `std/**/*.ba` stays in `babble-core` (`BIP055-D3`):** the standard library is embedded via `ClassPathModuleSource("org/babblelang/std")` and `std/atoms` is auto-imported into every program's prelude. Keeping `std/**/*.ba` inside `babble-core` ensures every engine, backend, CLI, and Maven plugin build always has a matching prelude and standard library with no extra dependency to forget.

**Why `babblebabble` moves out of the core reactor (`BIP055-D9`):** `src/main/babble/babblebabble/*.ba` and `org.babblelang.babblebabble` are a full pure-Babble application with thin Java/Wasm host adapters — not part of the core compiler or runtime. Extracting them into standalone `examples/babblebabble/pom.xml` (§6.2) keeps `babble-core` free of `babblebabble` resources and JaCoCo exclusions, pre-compiles `babblebabble` at build time with `babble-maven-plugin`, and exercises the plugin on a second large real-world codebase alongside `examples/raytracer`.

### 2.3 JPMS Policy (`BIP055-D9`)

- Every production module sets `<Automatic-Module-Name>` in its `maven-jar-plugin` manifest and has zero split packages (verified by `ArchitectureBoundaryTestCase`).
- **`babble-runtime` ships a real `src/main/java/module-info.java`**:

  ```java
  module org.babblelang.runtime {
      exports org.babblelang.common;
      exports org.babblelang.effects;
      exports org.babblelang.runtime.jvm;
      exports org.babblelang.runtime.jvm.natives;
      exports org.babblelang.runtime.jvm.natives.java;

      uses org.babblelang.runtime.jvm.ModuleCompiler;
  }
  ```

  Because `babble-runtime` requires only `java.base`, compiled Babble applications become directly eligible for `jlink` custom runtime images — fulfilling the goal `BIP006-D2` prepared when it removed `javax.script` from the runtime.

- `babble-core` and downstream modules defer `module-info.java` because `antlr4-runtime` 4.13.2 is an automatic module (not `jlink`-able) and keeping them on `Automatic-Module-Name` avoids `opens`/`exports` boilerplate across JUnit, JaCoCo, and Maven plugin realms.

### 2.4 CLI and Standalone `babble-crib` (`BIP055-D7`)

- **`babble-cli`** preserves today's lightweight executable layout: `babble-cli/target/babble-cli-<version>.jar` with `Main-Class: org.babblelang.Main`, `Class-Path: lib/...`, `Enable-Native-Access: ALL-UNNAMED` (for JLine), and runtime dependencies copied into `babble-cli/target/lib/` by `maven-dependency-plugin`.
- **`babble-cli` drops `-crib` completely.** `Main.java` dispatches only end-user commands: REPL, script runner, `-compile`, `-format`, `-axioms`, and `-dev-server`. No test harness or JDWP debugger code ships in the user CLI.
- **`babble-crib`** packages `babble-crib/target/babble-crib-<version>.jar` with `Main-Class: org.babblelang.crib.CribMain` (delegating to `CribCli.run`), `Class-Path: lib/...`, and `babble-crib/target/lib/`. Developers and agents start the crib server via:

  ```bash
  java -jar babble-crib/target/babble-crib-1.0-SNAPSHOT.jar [options]
  ```

  `BIP041` docs, `AGENTS.md`, and `.agents/skills/batest-coverage/SKILL.md` are updated in the same phase.

---

## 3. Backend Decoupling and SPIs (`BIP055-D2`)

Codebase inspection shows that `babble-core` currently has only a tiny set of reverse edges into `backend.jvm`, `backend.wasm`, and `babblebabble`:

- `engine.BabbleScriptEngine` imports `backend.jvm.JvmCompiler`, `backend.jvm.CompiledBabbleScript`, `compiler.BabbleCompiler` (3 call sites: `internalNameFor`, `compile`, and `CompiledBabbleScript` `instanceof` checks), and `babblebabble.BabbleBabbleHost` (1 call site for `Mode.BABBLEBABBLE`).
- `engine.BabbleSession` imports `backend.jvm.CompiledBabbleScript` (1 `instanceof` check for chaining session `ScriptClassLoader`s) and `babblebabble.BabbleBabbleHost` / `BabbleBabbleSession` (for `Mode.BABBLEBABBLE` sessions).
- `compiler.Babblec` directly calls `backend.jvm.JvmAotCompiler` and `backend.wasm.WasmAotCompiler`.
- `backend.jvm.JvmAotCompiler.runtimeClasses()` locates runtime `.class` files from `Launcher.class.getProtectionDomain().getCodeSource().getLocation()`, which already works seamlessly when `Launcher` lives in `babble-runtime.jar`!

Breaking those edges cleanly requires small SPI interfaces in `babble-core` (`org.babblelang.compiler` and `org.babblelang.engine`) discovered via `ServiceLoader`:

### 3.1 `JvmScriptBackend` and `CompiledJvmScript` (JIT / In-Process Execution)

```java
package org.babblelang.compiler;

public interface CompiledJvmScript {
    Class<?> getScriptClass();
    ClassLoader getClassLoader();
    Map<String, byte[]> getClasses();
    AotUsage aotUsage();
    Object cachedExportsMeta(); // cross-module fastRecord / inline metadata
}

public interface JvmScriptBackend {
    String internalNameFor(String sourceName, ModuleId id);

    BabbleScript compile(
            BabbleScriptEngine engine,
            String internalName,
            BabbleCompiler.HirPipelineResult hir,
            ScopeAnalysis scopes,
            ClassLoader parentLoader,
            boolean verify);
}
```

- `BabbleScriptEngine` resolves `JvmScriptBackend` via `ServiceLoader.load(JvmScriptBackend.class)` (cached once per `ClassLoader`), throwing a clear `ScriptException("JVM compiler backend (babble-backend-jvm) is not on the classpath")` if `compile` mode is requested without `babble-backend-jvm` present.
- `CompiledBabbleScript` in `babble-backend-jvm` extends `BabbleScript` and implements `CompiledJvmScript`. `BabbleScriptEngine.ProgramModule` holds `CompiledJvmScript` instead of the concrete `CompiledBabbleScript`, removing the last `backend.jvm` reference from `engine`.
- `babble-backend-jvm` registers `JvmScriptBackendImpl` in `META-INF/services/org.babblelang.compiler.JvmScriptBackend`.

### 3.2 `AotBackend` (AOT Compilation Facade)

```java
package org.babblelang.compiler;

public interface AotBackend {
    Set<CompilationTarget> supportedTargets();

    AotResult compile(AotRequest request) throws ScriptException, IOException;
}
```

- `AotRequest` is an immutable record carrying `CompilationTarget`, mode (`STANDALONE_JAR`, `CLASS_DIRECTORY`, `WASM_MODULE`), `mainScript` (nullable for directory compilation), `sourceRoot`, `outputPath`, `ScriptContext`, `optLevel`, `debug`, `wasmOpt`, `searchPaths`, `allowStdOverride`, and `targetClassLoader` (§3.3).
- `Babblec` keeps its existing convenience static methods (`compile(...)`, `compileWasm(...)`) plus adds `compileDirectory(...)`, dispatching through `ServiceLoader.load(AotBackend.class)` by `CompilationTarget`.
- `babble-backend-jvm` registers `JvmAotBackend` (handling `CompilationTarget.JVM` in both `STANDALONE_JAR` and `CLASS_DIRECTORY` modes); `babble-backend-wasm` registers `WasmAotBackend` (handling `WASM_JS` and `WASM_BARE`).
- Future `babble-backend-native` (`BIP050`) and `babble-backend-classfile` (`BIP018-P2`) plug into the exact same `JvmScriptBackend` / `AotBackend` SPIs with zero changes to `babble-core` or `babble-cli`.

### 3.3 Target Project `ClassLoader` Plumbing (Critical for `babble-maven-plugin`)

Today, `TypeChecks`, `JavaTypeBridge`, `BytecodeEffectAnalyzer`, and `JavaPackage` resolve Java classes using `TypeChecks.class.getClassLoader()` / `JavaTypeBridge.class.getClassLoader()`. Inside a Maven plugin Mojo, that loader is the **Maven plugin realm**, which cannot see the user project's `target/classes` (just compiled by `javac`) or the project's `<dependencies>`, and *does* expose Maven/ANTLR/compiler internals that user code should not accidentally import.

To make mixed Java+Babble Maven projects work cleanly:

- `BabbleScriptEngine` gains an engine attribute `babble.classLoader` (`ClassLoader`, defaulting to `BabbleScriptEngine.class.getClassLoader()`).
- `BlockScopes.analyze(...)` threads that `ClassLoader` into `TypeChecks`, `JavaTypeBridge`, `BytecodeEffectAnalyzer` (whose session already takes a `ClassLoader`), and `JavaEffectResolver`.
- `babble-maven-plugin` constructs a dedicated `URLClassLoader` over the project's compile (or test-compile) classpath elements with a filtered parent exposing only the JDK platform loader + `babble-runtime`, passes it as `babble.classLoader` in `AotRequest`, and closes it in `try-with-resources` when compilation completes.

### 3.4 `SelfHostedEngineBackend` (`Mode.BABBLEBABBLE` SPI)

```java
package org.babblelang.engine;

public interface SelfHostedSession {
    Object eval(String source, String sourceName) throws ScriptException;
}

public interface SelfHostedEngineBackend {
    CompiledScript compile(
            BabbleScriptEngine engine, Reader script, String sourceName, ScriptContext context)
            throws ScriptException;

    SelfHostedSession openSession(BabbleScriptEngine engine, ScriptContext context)
            throws ScriptException;
}
```

- `BabbleScriptEngine` (`Mode.BABBLEBABBLE`) and `BabbleSession` discover `SelfHostedEngineBackend` via `ServiceLoader.load(SelfHostedEngineBackend.class)` instead of directly importing `org.babblelang.babblebabble.*`, throwing a clear `ScriptException("babblebabble interpreter (org.babblelang:babblebabble) is not on the classpath")` when `Mode.BABBLEBABBLE` is requested without `examples/babblebabble` on the classpath.
- `org.babblelang:babblebabble` (§6.2) registers its provider in `META-INF/services/org.babblelang.engine.SelfHostedEngineBackend`, keeping `babble-core` completely free of `babblebabble` sources, classes, and JaCoCo exclusions.

---

## 4. `babble-maven-plugin` Specification (`BIP055-D4`, `BIP055-D5`, `BIP055-D6`)

### 4.1 Lifecycle Integration

Projects use standard **`<packaging>jar</packaging>`** (no custom `<packaging>babble</packaging>` extension, keeping full compatibility with IntelliJ, VS Code, `maven-jar-plugin`, `maven-surefire-plugin`, and `maven-install-plugin`).

```mermaid
flowchart LR
    VAL["validate\n• spotless:check\n• babble:format-check"]
    JC["compile (1)\n• maven-compiler-plugin:compile\n  src/main/java → target/classes"]
    BC["compile (2)\n• babble:compile\n  src/main/babble → target/classes"]
    JTC["test-compile (1)\n• maven-compiler-plugin:testCompile\n  src/test/java → target/test-classes"]
    BTC["test-compile (2)\n• babble:test-compile\n  src/test/babble → target/test-classes"]
    TEST["test\n• maven-surefire-plugin:test"]
    PKG["package\n• maven-jar-plugin:jar\n• optional babble:package-jar\n• optional babble:compile-wasm"]

    VAL --> JC --> BC --> JTC --> BTC --> TEST --> PKG
```

Because `babble:compile` runs **after** `maven-compiler-plugin:compile` in the `compile` phase, `.ba` files can directly import, instantiate, call, and `implements` Java classes and interfaces compiled from the same module's `src/main/java`. Java code in `src/main/java` interoperates with Babble implementations through shared Java interfaces (`RM003` proxy-free adapters) or `Launcher` / `ProgramIndex`.

### 4.2 Goals and Parameters

|           Goal            | Default phase  |                                                                                                                                                        Purpose                                                                                                                                                         |
|---------------------------|----------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`babble:compile`**      | `compile`      | Compiles all `.ba` sources under `sourceDirectory` (`src/main/babble`) into `outputDirectory` (`target/classes`) as loose `.class` files + `babble/modules.index` (no runtime bundled; project depends on `babble-runtime`).                                                                                           |
| **`babble:test-compile`** | `test-compile` | Compiles all `.ba` sources under `testSourceDirectory` (`src/test/babble`) into `testOutputDirectory` (`target/test-classes`), with `src/main/babble`, `target/classes`, and test-scope classpath visible.                                                                                                             |
| **`babble:package-jar`**  | `package`      | Invokes `JvmAotCompiler` from `mainScript` to build a reproducible, tree-shaken standalone executable JAR (`Launcher` + minimal `$Implicits` + reachable `babble-runtime` classes). Optionally attaches it to the Maven project with a `<classifier>` (default `standalone`, or replaces main artifact if configured). |
| **`babble:compile-wasm`** | `package`      | Invokes `WasmAotCompiler` from `mainScript` to emit a WebAssembly 3.0 `.wasm` module (plus sibling `.mjs` loader on `wasm-js`, optional Binaryen `wasm-opt -O3`).                                                                                                                                                      |
| **`babble:format`**       | *(manual)*     | Formats `.ba` files in place using `org.babblelang.format` (equivalent to `babble -format -w`).                                                                                                                                                                                                                        |
| **`babble:format-check`** | `validate`     | Fails the build if any `.ba` source under configured directories is not formatter-clean (equivalent to `babble -format -check`, mirroring `spotless:check`).                                                                                                                                                           |

**Common configuration parameters (`babble:compile` / `babble:test-compile`):**

|        Parameter        |        User property         |                            Default                             |                                                                                 Meaning                                                                                 |
|-------------------------|------------------------------|----------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `sourceDirectory`       | `babble.sourceDirectory`     | `${project.basedir}/src/main/babble`                           | Root directory for main `.ba` modules (`FileModuleSource.rooted`). Skips cleanly if absent or empty.                                                                    |
| `outputDirectory`       | —                            | `${project.build.outputDirectory}` (`target/classes`)          | Destination directory for generated `.class` files and `babble/modules.index`.                                                                                          |
| `testSourceDirectory`   | `babble.testSourceDirectory` | `${project.basedir}/src/test/babble`                           | Root directory for test `.ba` modules.                                                                                                                                  |
| `testOutputDirectory`   | —                            | `${project.build.testOutputDirectory}` (`target/test-classes`) | Destination directory for test `.class` files.                                                                                                                          |
| `optLevel`              | `babble.opt`                 | `1`                                                            | Compiler optimization level (`0`, `1`, or `2`).                                                                                                                         |
| `debug`                 | `babble.debug`               | `false`                                                        | Retain full debug info (`-dbg`).                                                                                                                                        |
| `verify`                | `babble.verify`              | `false`                                                        | Run `HirVerifier` and ASM `CheckClassAdapter` on emitted classes.                                                                                                       |
| `searchPaths`           | `babble.path`                | *(empty)*                                                      | Additional module search roots (`-I` / `BIP051`).                                                                                                                       |
| `allowStdOverride`      | `babble.allowStdOverride`    | `true`                                                         | Allow `searchPaths` to override embedded `std/...` (`--no-std-override` when `false`).                                                                                  |
| `includes` / `excludes` | —                            | `**/*.ba` / *(empty)*                                          | Ant-style file patterns for `.ba` files under the source root.                                                                                                          |
| `mainScript`            | `babble.mainScript`          | *(none)*                                                       | Optional entrypoint logical path (e.g. `app/main.ba`) recorded as the main key in `babble/modules.index` (required for `babble:package-jar` and `babble:compile-wasm`). |
| `wasmTarget`            | `babble.wasmTarget`          | `wasm-js`                                                      | Target for `babble:compile-wasm` (`wasm-js` or `wasm-bare`).                                                                                                            |
| `wasmOpt`               | `babble.wasmOpt`             | `false`                                                        | Run Binaryen `wasm-opt -O3` post-processing.                                                                                                                            |
| `failOnWarning`         | `babble.failOnWarning`       | `false`                                                        | Promote compiler warnings to build failures.                                                                                                                            |
| `skip`                  | `babble.skip`                | `false`                                                        | Skip execution of the Mojo.                                                                                                                                             |

### 4.3 Directory Compilation Mode in `JvmAotCompiler`

Today, `JvmAotCompiler.compile(main, root, jar, ...)` compiles only the transitive static-import closure of a single `main.ba` and copies/shakes `babble-runtime` into a fat JAR. `BIP055` adds a sibling entry point `JvmAotCompiler.compileDirectory(...)` used by `babble:compile` and `babble:test-compile`:

1. **Discover sources:** walk `sourceRoot` (matching `includes`/`excludes`), sorting logical module paths lexicographically for deterministic output.
2. **Single shared engine & cache:** instantiate one `BabbleScriptEngine` configured with `FileModuleSource.rooted(sourceRoot)`, `searchPaths`, `allowStdOverride`, `optLevel`, `verify`, and `targetClassLoader` (§3.3).
3. **Compile every module once:** iterate over every discovered `.ba` file and compile it via the engine's module cache. Shared static imports (including embedded `std/...` modules used by any source file) are analyzed and compiled **once**, with identical stable class names (`babble/<logical-path>$ba`) and type IDs (`BIP006-I4`).
4. **Emit loose `.class` files:** write each compiled module's bytecode map (`babble/.../*.class`) directly into `outputDirectory`, creating parent directories as needed. Do **not** bundle `babble-runtime` classes (the project depends on `org.babblelang:babble-runtime` normally via Maven).
5. **Write `babble/modules.index`:** emit `ProgramIndex` containing all compiled module entries (and `mainKey` if `<mainScript>` was configured, or a library-mode empty/absent main key when compiling a library). `ProgramIndex` is extended to allow an optional `mainKey` so libraries without an entrypoint serialize cleanly, while `Launcher` reports a clear error if invoked on a library JAR with no `mainKey`.
6. **Single-module import scope (`BIP055-D5`):** in v1, `babble:compile` resolves imports strictly from `sourceRoot`, embedded `std/`, and `<searchPaths>`. Diagnostics use relative paths under `sourceRoot` with `line:column` reported through Maven's `Log.error(...)` before throwing `MojoFailureException`.

### 4.4 Phased Incremental Compilation (`BIP055-D6`)

Incremental builds land in two clean phases:

- **Phase A (`BIP055-I3`, with initial `babble-maven-plugin`):** whole-root input fingerprinting and stale-class pruning.
  - After every successful `babble:compile`, write `target/babble-status/compile-manifest.properties` (and `test-compile-manifest.properties` for `test-compile`) containing:
    - Babble compiler version, `optLevel`, `debug`, `verify`, `allowStdOverride`, `mainScript`, and `searchPaths`;
    - a fingerprint of the compile classpath entries (JAR sizes + mtimes, and hash of `target/classes` Java `.class` files excluding `babble/**`);
    - SHA-256 hash of every discovered `.ba` input file;
    - the exact set of emitted `.class` file paths under `outputDirectory`.
  - On subsequent invocations, if the manifest matches all current inputs and every listed `.class` file still exists, `babble:compile` logs `Nothing to compile - all Babble classes are up to date` and returns immediately.
  - When anything changes (including a deleted or renamed `.ba` file), the plugin deletes previously emitted `.class` files listed in the old manifest before recompiling cleanly, preventing ghost `.class` files from lingering in `target/classes`.
- **Phase B (`BIP055-I5`, follow-up):** per-module reverse-dependency invalidation.
  - Extend the manifest to record each module's analyzed dependency set (the exact `ModuleId` set `BabbleScriptEngine`'s module cache already tracks for every compiled module, including transitive modules consulted by `-O1`/`-O2` AOT cross-module inlining).
  - When only a subset of `.ba` files changes (and options/classpath are unchanged), compute the reverse transitive closure of affected modules, delete only their old `.class` files, recompile only the affected set (loading unchanged upstream modules' `TypedModuleSummary`), and rewrite `babble/modules.index`.
  - Any change to compiler options, `searchPaths`, or the Java compile classpath falls back automatically to a clean full recompile.

### 4.5 Example Project `pom.xml`

```xml
<project>
    <modelVersion>4.0.0</modelVersion>
    <groupId>com.example</groupId>
    <artifactId>my-babble-app</artifactId>
    <version>1.0.0</version>
    <packaging>jar</packaging>

    <dependencies>
        <!-- Only java.base-only babble-runtime is needed at runtime. -->
        <dependency>
            <groupId>org.babblelang</groupId>
            <artifactId>babble-runtime</artifactId>
            <version>1.0-SNAPSHOT</version>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.babblelang</groupId>
                <artifactId>babble-maven-plugin</artifactId>
                <version>1.0-SNAPSHOT</version>
                <configuration>
                    <optLevel>2</optLevel>
                    <mainScript>app/main.ba</mainScript>
                </configuration>
                <executions>
                    <execution>
                        <id>babble-build</id>
                        <goals>
                            <goal>format-check</goal>
                            <goal>compile</goal>
                            <goal>test-compile</goal>
                            <goal>package-jar</goal>
                        </goals>
                    </execution>
                </executions>
            </plugin>
        </plugins>
    </build>
</project>
```

---

## 5. Testing, `-Pbatest` 7-Scope JaCoCo Gate, and CI (`BIP055-D8`)

### 5.1 Test Distribution

- **Per-module unit tests (`<module>/src/test/java`):**
  - `babble-runtime`: `RuntimeBoundaryTestCase` (verifying `java.base`-only + `module-info.java` integrity) plus pure runtime unit tests (`Operators`, `Range`, `Types`, `Overloads`, `Namespace`, `ClassShape`). Runs in a **single fast JVM** (no 3/4-mode Surefire matrix, no compiler on the classpath!).
  - `babble-core`: front-end/IR/optimizer/formatter unit tests built from Java values (`TypeAlgebra`, `MatchExhaustiveness`, `OverloadSolver`, `IntBounds`, `HirConstFolder`, `HirSccpBounds`, `CallTransferPropertyTestCase`, `EffectLatticePropertyTestCase`, `AxiomsTestCase`, `ParserGrammarTestCase`, `FormatterTestCase`, `Interpreter` unit tests).
  - `babble-backend-jvm`: JVM codegen, `RuntimeShaker`, `JvmAotCompiler`, and `BabblecTestCase` unit tests.
  - `babble-backend-wasm`: `WasmCompilerTestCase` and Wasm emitter/verifier unit tests.
  - `babble-cli`: `MainTestCase`, `BabblefmtTestCase`, `TerminalInputTestCase`, `DevServerTestCase`.
  - `babble-crib`: `CribServerTestCase`, `BatestV2HarnessTestCase`, `BatestCoverageReporterTestCase`.
  - `babble-maven-plugin`: unit tests for Mojo parameter/manifest logic plus real end-to-end Maven builds under `babble-maven-plugin/src/it/` driven by `maven-invoker-plugin` (installing reactor artifacts into `target/local-repo` without touching `~/.m2`):
    - `basic-library`: compiling multiple `.ba` modules to `target/classes` and loading them from JUnit;
    - `mixed-java-babble`: Java class + interface in `src/main/java` called and implemented by `.ba` in `src/main/babble`;
    - `standalone-jar`: `babble:package-jar` executed in a fresh JRE without Babble on the classpath;
    - `wasm-bundle`: `babble:compile-wasm` executed on Node.js 24;
    - `incremental-skip-and-prune`: verifying no-op skip on unchanged rebuild and stale `.class` deletion when a `.ba` file is removed;
    - `format-check-failure`: verifying `babble:format-check` fails cleanly on unformatted `.ba` code.
- **`babble-tests` aggregator module:**
  - Owns `BatestTestCase` and `WasmBatestTestCase` reading `babble-tests/src/test/batest`.
  - Owns cross-module differential tests, `ExamplesTestCase`, and `ArchitectureBoundaryTestCase`.
  - `ArchitectureBoundaryTestCase` retires cross-module checks now guaranteed by Maven's compile-time DAG (`backend.jvm` ↔ `backend.wasm` isolation, `runtime` ↔ `compiler` isolation) while scanning **all reactor modules** for:
    - universal ≤ 2,000-LOC physical source-file ceilings;
    - `@TestOnly` production call bans;
    - intra-`babble-core` invariants (AST/`ScopeAnalysis` isolation from `ir`/`opt`/`analysis.typed`/AST-free analysis cores, zero reverse edges into `engine.impl` `Interpreter`, reflection isolation in `EffectChecker`);
    - zero split packages across all production modules (`BIP055-D9`).

### 5.2 Multi-Module `-Pbatest` 7-Scope JaCoCo Coverage Gate

Maven's `jacoco:report` only inspects one module's `target/classes`, whereas `jacoco:report-aggregate` inspects every reactor module that the aggregating module depends on. Under `BIP055`, the `-Pbatest` profile keeps **all 7 scopes**, the exact `>= 80%` batest-only / `>= 90%` combined thresholds, and `babble-tests/src/test/coverage-gate.properties` (`98%` Interpreter target + ratcheted branch floors) intact:

```mermaid
flowchart LR
    U1["babble-runtime\njacoco-unit.exec"]
    U2["babble-core\njacoco-unit.exec"]
    U3["babble-backend-jvm\njacoco-unit.exec"]
    U4["babble-tests\njacoco-unit.exec"]
    UM["jacoco:merge\n→ jacoco-unit.exec"]

    B0["babble-tests batest\ninterpret / -O0 / -O1 / -O2\njacoco-*.exec"]

    AGG["babble-tests\njacoco:report-aggregate\n(7 scopes: batest, unit, combined)"]
    REP["BatestCoverageReporter\nbabble-tests/src/test/coverage-gate.properties"]

    U1 --> UM
    U2 --> UM
    U3 --> UM
    U4 --> UM
    UM --> AGG
    B0 --> AGG
    AGG --> REP
```

1. Under `-Pbatest`, each covered module (`babble-runtime`, `babble-core`, `babble-backend-jvm`, `babble-cli`, `babble-tests`) runs its Java unit tests once with `jacoco:prepare-agent` writing `<module>/target/jacoco-unit.exec` (excluding `BatestTestCase` and `WasmBatestTestCase`).
2. `babble-tests` runs the 4 JVM `.batest.md` executions (`interpret`, `-O0`, `-O1`, `-O2`) into `babble-tests/target/jacoco-{interpret,compile-O0,compile,compile-O2}.exec`.
3. In `babble-tests`'s `verify` phase, `jacoco:merge` merges all modules' `jacoco-unit.exec` files into `babble-tests/target/jacoco-unit.exec`, merges each mode with `jacoco-unit.exec` into `jacoco-combined-*.exec`, and runs `jacoco:report-aggregate` (with the exact same scope includes/excludes currently in `pom.xml`) to emit the XML reports consumed by `BatestCoverageReporter`.
4. Stdlib (`babble.std.*`) execution data continues to be analyzed directly from `jacoco-compile.exec` / `jacoco-unit.exec` against `babble-core/src/main/resources/org/babblelang/std`.
5. Note on `babble-maven-plugin` and `babblebabble`: like `batest`, `crib`, and `devserver`, `org/babblelang/maven/**` is excluded from the `.batest.md` compiler scopes (`.batest.md` snippets cannot execute Maven Mojos); plugin coverage is verified directly by `babble-maven-plugin`'s own unit and `maven-invoker-plugin` suites. Because `babblebabble` moves into its own standalone dogfood project (`examples/babblebabble`, §6.2), the core reactor no longer needs `org/babblelang/babblebabble/**` exclusions in its `-Pbatest` JaCoCo configuration.

### 5.3 CI (`src/tools/ci_gate.sh`, `.github/workflows/maven.yml`, Spotless)

- **Spotless:** configured once in `babble-parent/pom.xml` (`<inherited>true</inherited>` for Java per module, plus root-level Markdown check with `<inherited>false</inherited>` so Markdown files aren't re-checked 8 times!).
- **`src/tools/ci_gate.sh` and `.github/workflows/maven.yml`:**
  - Single build step compiles and packages the entire reactor once (`mvn test-compile` / `mvn package -DskipTests`).
  - Parallel test fan-out runs per-module unit tests, 4-mode JVM `.batest.md`, Wasm `-O1`/`-O2`, `babble-maven-plugin` invoker tests (including the standalone `examples/raytracer` and `examples/babblebabble` dogfood builds), and the `babble-tests` `jacoco:report-aggregate` coverage gate.
  - `.ba` formatting check can now run via `babble-cli` (and in `examples/raytracer` and `examples/babblebabble` via `babble:format-check`).

---

## 6. Dogfooding `examples/raytracer` and `examples/babblebabble` (`BIP055-D9`)

Because Maven 3.x resolves `<build><plugins>` at reactor build-plan time (before a reactor-built `maven-plugin` has been packaged on a clean `~/.m2`), standalone projects that use `babble-maven-plugin` must **not** be in `babble-parent`'s default `<modules>`. Instead, both real-world Babble applications in `examples/` ship as standalone dogfood Maven projects verified against freshly staged reactor artifacts by `babble-maven-plugin`'s `maven-invoker-plugin` pass and CI:

### 6.1 `examples/raytracer/pom.xml`

`examples/raytracer/` already combines Babble modules (`core/*.ba`, `scenes/*.ba`, `io/*.ba`, `raytracer_ppm.ba`, `raytracer_jvm.ba`, `raytracer_wasm.ba`), Java host code (`server/ImageTools.java`, `server/RenderServer.java`), and a WebAssembly frontend (`wasm_canvas.html`).

- `examples/raytracer/pom.xml` is a standalone Maven project depending on `org.babblelang:babble-runtime` and configuring `org.babblelang:babble-maven-plugin` to:
  1. check `.ba` formatting (`babble:format-check`),
  2. compile `server/*.java` with `maven-compiler-plugin`,
  3. compile `.ba` sources with `babble:compile`,
  4. build the standalone executable ray-tracer JAR (`babble:package-jar` on `raytracer_ppm.ba`),
  5. build the WebAssembly 3.0 canvas bundle (`babble:compile-wasm` on `raytracer_wasm.ba`).
- `babble-maven-plugin`'s `maven-invoker-plugin` verify pass (or `./src/tools/ci_gate.sh --argon`) builds `examples/raytracer/pom.xml` against the freshly staged reactor artifacts and verifies byte-for-byte identity against `examples/raytracer/assets/scene.ppm`.

### 6.2 `examples/babblebabble/pom.xml`

`babblebabble` (`BIP035-I1`–`I5`) is Babble's second large mixed Java+Babble+Wasm codebase: 19 `WASM_BARE`-clean pure-Babble core modules (`~10.9k` LOC), 3 host wrappers (`jvm_bridge.ba`, `jvm_cli.ba`, `wasm_playground.ba`), a thin Java SPI host bridge (`org.babblelang.babblebabble.*`), and a browser WebAssembly playground (`examples/babblebabble/playground.html`).

Today (`BIP035-D2`), because `babble-maven-plugin` does not yet exist, `src/main/babble/babblebabble/*.ba` ships as raw classpath resources in the main JAR and is lazily compiled at runtime on first use. Extracting it into a standalone dogfood module amends `BIP035-D2` cleanly:

- `examples/babblebabble/pom.xml` (`org.babblelang:babblebabble`, `<packaging>jar</packaging>`) moves `src/main/babble/babblebabble/*.ba`, `org.babblelang.babblebabble.*`, and `BabbleBabble*TestCase` out of the core reactor alongside `examples/babblebabble/playground.html`.
- It depends on `org.babblelang:babble-runtime` and `org.babblelang:babble-core` (plus `babble-backend-jvm`, `babble-backend-wasm`, and `babble-crib` in `test` scope for parity, raytracer, and Wasm suites), and configures `org.babblelang:babble-maven-plugin` to:
  1. check `.ba` formatting across all 22 modules (`babble:format-check`),
  2. compile the Java SPI adapter (`org.babblelang.babblebabble.*` + `META-INF/services/org.babblelang.engine.SelfHostedEngineBackend`) with `maven-compiler-plugin`,
  3. pre-compile `src/main/babble/babblebabble/*.ba` directly into `target/classes` at `-O2` with `babble:compile` (removing runtime cold-compile startup overhead, while still packaging the `.ba` files as resources so Level-2 meta-circular "`babblebabblebabble`" self-hosting can read its own source code),
  4. package a standalone `babblebabble` CLI JAR (`babble:package-jar` on `babblebabble/jvm_cli.ba`),
  5. compile the WebAssembly 3.0 browser playground bundle (`babble:compile-wasm` on `babblebabble/wasm_playground.ba`, paired with `playground.html`).
- Adding `org.babblelang:babblebabble` to the classpath of `babble-cli`, `babble-crib`, or `-Pbabblebabble` automatically enables `Mode.BABBLEBABBLE` via `ServiceLoader` (§3.4).
- `babble-maven-plugin`'s `maven-invoker-plugin` verify pass and CI build and test `examples/babblebabble/pom.xml` against the freshly staged reactor artifacts — verifying `WASM_BARE` portability, 100% ANTLR4 parse parity, portable `.batest.md` parity, byte-identical raytracer M2 output, Level-2 meta-circular M3 self-hosting, and Node.js Wasm playground M5 execution.

---

## 7. Relationship to Other BIPs

- **[BIP006](bip006_module-sources-and-aot.md) (amended):** revisits `BIP006-D1` (replacing the single-module `runtime` classifier JAR with `org.babblelang:babble-runtime`) and delivers `BIP006-D8` (`babble-maven-plugin` and incremental `babblec`), while keeping `BIP006`'s `java.base`-only runtime boundary, reproducible jars, `RuntimeShaker`, and `ServiceLoader` `ModuleCompiler` design intact.
- **[BIP018](../03-in-progress/bip018_tracking-java-improvements.md) (amended):** supersedes `BIP018-P1`'s draft module topology (`babble-runtime`/`babble-core`/`babble-backend-asm`/`babble-21`) with `BIP055`'s concrete 8-module layout that accounts for `babble-backend-wasm`, `babble-cli`, `babble-crib`, and `babble-maven-plugin`. `BIP018-P2` onward simply layers JDK 24+/25/28 overlay modules (`babble-backend-classfile`, `babble-runtime-jdk25`, `babble-runtime-jdk28`) and the `BytecodeInspector` SPI onto `BIP055`'s reactor.
- **[BIP025](bip025_compile-to-wasm.md):** isolates `backend.wasm` + `runtime.wasm` into `babble-backend-wasm` with compile-time enforcement of zero ASM and zero `backend.jvm` imports, and exposes Wasm AOT compilation through `babble:compile-wasm`.
- **[BIP035](../03-in-progress/bip035_babblebabble.md) (amended):** amends `BIP035-D2` by extracting `babblebabble` (`src/main/babble/babblebabble/*.ba`, `org.babblelang.babblebabble`, and its tests) out of the core reactor into a standalone dogfood Maven project (`examples/babblebabble/pom.xml`), replacing lazy runtime compilation with build-time `babble:compile` (while retaining `.ba` resources for Level-2 meta-circular self-hosting) and decoupling `Mode.BABBLEBABBLE` behind `babble-core`'s `SelfHostedEngineBackend` `ServiceLoader` SPI (§3.4, §6.2).
- **[BIP041](bip041_crib-server.md) (amended):** separates `babble-crib` (`batest` + `crib`) into its own standalone runnable JAR, removing `-crib` from `babble-cli`.
- **[BIP050](../01-drafts/bip050_compiling-to-native.md):** a future `babble-backend-native` module plugs directly into `babble-core`'s `AotBackend` SPI as a sibling of `babble-backend-jvm` and `babble-backend-wasm`.
- **[BIP051](bip051_standard-library.md):** `std/**/*.ba` remains inside `babble-core`; `babble-maven-plugin` exposes `searchPaths` (`babble.path`) and `allowStdOverride`.
- **[BIP053](bip053_unified-capabilities-alias-heap-and-typed-tree.md) & [BIP054](../03-in-progress/bip054_java-interop-on-a-sound-core.md):** `BIP055-D5` intentionally defers any binary `.bameta` serialized `TypedModuleSummary` / `CallContract` format until `BIP053` and `BIP054` stabilize those internal representations.

---

## 8. Decisions

|       ID        |             Topic              |                                                                                                                                                     Decision                                                                                                                                                      |
|-----------------|--------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP055-D1`** | Module granularity             | Layered 8-module Maven reactor under `org.babblelang:babble-parent`: `babble-runtime`, `babble-core`, `babble-backend-jvm`, `babble-backend-wasm`, `babble-cli`, `babble-crib`, `babble-maven-plugin`, and `babble-tests` (§2.1).                                                                                 |
| **`BIP055-D2`** | Backend decoupling             | `ServiceLoader` SPIs (`JvmScriptBackend`, `AotBackend`, `SelfHostedEngineBackend`) in `babble-core`; `babble-backend-jvm`, `babble-backend-wasm`, standalone `examples/babblebabble`, and future `BIP050` native / `BIP018` Class-File backends plug in without reverse edges into `babble-core` (§3).            |
| **`BIP055-D3`** | `std/` and `effects` placement | `std/**/*.ba` stays in `babble-core`; `org.babblelang.effects` lives in `babble-runtime` (`java.base`-only, cycle-free with `babble-core`, available to Java hosts without pulling the compiler) (§2.2).                                                                                                          |
| **`BIP055-D4`** | Plugin model & lifecycle       | Standard `<packaging>jar</packaging>` with dual-mode goals: `javac`-style `babble:compile` / `babble:test-compile` into `target/classes` / `target/test-classes`, optional `babble:package-jar` and `babble:compile-wasm` at `package`, plus `babble:format` and `babble:format-check` at `validate` (§4.1–§4.3). |
| **`BIP055-D5`** | Cross-JAR Babble imports       | Single-module `.ba` imports only for v1 (`sourceRoot`, embedded `std/`, and explicit `<searchPaths>`); cross-JAR Babble libraries and any `.bameta` binary ABI are deferred to a follow-up BIP (§1.2, §4.3).                                                                                                      |
| **`BIP055-D6`** | Incremental compilation        | Phased: initial plugin phase uses a whole-root input fingerprint manifest (`target/babble-status/`) for no-op skips and stale `.class` pruning; a follow-up phase adds per-module reverse-dependency invalidation (§4.4).                                                                                         |
| **`BIP055-D7`** | CLI & `-crib` packaging        | `babble-cli` keeps the thin manifest-classpath JAR + `target/lib/` layout and drops `-crib` completely; `babble-crib` ships as its own standalone runnable JAR (§2.4).                                                                                                                                            |
| **`BIP055-D8`** | Testing & `-Pbatest` coverage  | Per-module unit tests (`maven-invoker-plugin` for `babble-maven-plugin`) plus a `babble-tests` aggregator module running `.batest.md`, cross-module/boundary checks, and `jacoco:report-aggregate` preserving all 7 coverage scopes and floors (§5).                                                              |
| **`BIP055-D9`** | Dogfooding & JPMS              | Standalone `examples/raytracer/pom.xml` and `examples/babblebabble/pom.xml` outside default `<modules>` (exercised via `maven-invoker-plugin` / CI) plus zero split packages, `Automatic-Module-Name` on all 7 JARs, and a real `module-info.java` on `babble-runtime` only (§2.3, §6).                           |

---

## 9. Implementation Phases

Each phase lands with the full test suite green across all 4 JVM modes (`interpret`, `-O0`, `-O1`, `-O2`) and WebAssembly 3.0 (`-O1`, `-O2`), `spotless:check` clean, the 7-scope `-Pbatest` JaCoCo gate passing with zero floor regressions, and a byte-identical render of `examples/raytracer/assets/scene.ppm`.

### `BIP055-I1`: SPI Decoupling and ClassLoader Plumbing (Single-Module Prep)

Prepare the codebase for splitting with zero behavioral change while still in one Maven module:

- Introduce `JvmScriptBackend`, `CompiledJvmScript`, `AotBackend`, `AotRequest`, and `AotResult` in `org.babblelang.compiler`, plus `SelfHostedEngineBackend` and `SelfHostedSession` in `org.babblelang.engine`, registering `JvmAotBackend`/`JvmScriptBackendImpl`, `WasmAotBackend`, and `BabbleBabbleHost` via `META-INF/services`.
- Remove direct `backend.jvm`, `backend.wasm`, and `babblebabble` imports from `BabbleScriptEngine`, `BabbleSession`, and `Babblec`.
- Add `babble.classLoader` (`ClassLoader`) plumbing through `BabbleScriptEngine`, `BlockScopes`, `TypeChecks`, `JavaTypeBridge`, `BytecodeEffectAnalyzer`, and `JavaEffectResolver` (with unit tests verifying isolation against a custom `URLClassLoader`).
- Add `JvmAotCompiler.compileDirectory(...)` and optional-`mainKey` `ProgramIndex` support for library builds.

**Exit criteria:** `ArchitectureBoundaryTestCase` verifies zero reverse edges from `engine`/`compiler` into `backend.jvm`/`backend.wasm`/`babblebabble`; `compileDirectory` unit tests pass; full CI gate green.

### `BIP055-I2`: Multi-Module Reactor Split (`babble-parent` + 7 Modules)

Convert `pom.xml` to `org.babblelang:babble-parent` and move sources into:

- `babble-runtime` (with `module-info.java` and `RuntimeBoundaryTestCase` + runtime unit tests),
- `babble-core` (with `std/**/*.ba`, `axioms`, `format`, and front-end/IR/opt/interpreter unit tests),
- `babble-backend-jvm` (with JVM backend tests),
- `babble-backend-wasm` (with Wasm unit tests),
- `babble-cli` (dropping `-crib`, keeping manifest-classpath JAR + `target/lib/`),
- `babble-crib` (standalone runnable JAR + `batest`/`crib` tests),
- `babble-tests` (owning `babble-tests/src/test/batest` and `.batest.md` runners, `ArchitectureBoundaryTestCase` across all modules including zero-split-package check, `ExamplesTestCase`, `-Pbatest` `jacoco:report-aggregate`, and holding `babblebabble` temporarily under `BIP035-D2` lazy loading until `BIP055-I4` extracts it to `examples/babblebabble/pom.xml`).

Update `src/tools/ci_gate.sh`, `.github/workflows/maven.yml`, `AGENTS.md`, `README.md`, `docs/ARCHITECTURE.md`, `BIP041`, and `.agents/skills/batest-coverage/SKILL.md` for the new module paths and standalone `babble-crib` invocation.

**Exit criteria:** `mvn -B verify -PO2` and `./src/tools/ci_gate.sh` green; all 7 `-Pbatest` coverage scopes meet their gates with zero lowered floors; `jdeps --check` / `jlink` smoke check succeeds on `babble-runtime`; zero split packages across all JARs.

### `BIP055-I3`: `babble-maven-plugin` Core Goals & Fingerprinted Incremental Skip

Add `babble-maven-plugin` (`packaging = maven-plugin`) to the reactor:

- Implement `babble:compile`, `babble:test-compile`, `babble:package-jar`, `babble:compile-wasm`, `babble:format`, and `babble:format-check`.
- Wire isolated project `URLClassLoader` construction (`target/classes` + compile/test classpath elements) into `babble:compile` and `babble:test-compile`.
- Implement Phase A incremental builds (`target/babble-status/*-manifest.properties`: no-op skip on unchanged inputs + automatic stale `.class` deletion).
- Add `maven-invoker-plugin` end-to-end integration tests under `babble-maven-plugin/src/it/` (`basic-library`, `mixed-java-babble`, `standalone-jar`, `wasm-bundle`, `incremental-skip-and-prune`, `format-check-failure`).

**Exit criteria:** `mvn -B verify` executes all `maven-invoker-plugin` scenarios cleanly on a fresh local staging repo without touching `~/.m2`; `babble-maven-plugin` has no runtime dependency on `babble-cli` or `babble-crib`.

### `BIP055-I4`: Dogfood `examples/raytracer` and `examples/babblebabble` via Standalone `pom.xml`s

- Add standalone `examples/raytracer/pom.xml` (outside `babble-parent`'s default `<modules>`) compiling `server/*.java` and `.ba` sources, verifying `.ba` formatting, packaging the standalone `raytracer_ppm.ba` JAR, and compiling the `raytracer_wasm.ba` WebAssembly bundle.
- Extract `babblebabble` (`src/main/babble/babblebabble/*.ba`, `org.babblelang.babblebabble.*`, and `BabbleBabble*TestCase`) into standalone `examples/babblebabble/pom.xml` (`org.babblelang:babblebabble`, alongside `examples/babblebabble/playground.html`), pre-compiling the `.ba` modules at `-O2` via `babble:compile`, checking formatting via `babble:format-check`, registering `SelfHostedEngineBackend` via `META-INF/services`, packaging `jvm_cli.ba` via `babble:package-jar`, and compiling `wasm_playground.ba` via `babble:compile-wasm` (amending `BIP035-D2`).
- Verify both `examples/raytracer/pom.xml` and `examples/babblebabble/pom.xml` in `maven-invoker-plugin` / CI (`./src/tools/ci_gate.sh --argon`), asserting byte-identical `examples/raytracer/assets/scene.ppm` from the Maven-built JAR and Wasm bundle, and full `babblebabble` portability, parse parity, portable `.batest.md` parity, raytracer M2, Level-2 meta-circular M3, and Wasm playground M5 pass.

**Exit criteria:** both `examples/raytracer` and `examples/babblebabble` build and verify end-to-end via Maven on JVM and WebAssembly 3.0, and the core reactor contains zero `babblebabble` sources or JaCoCo exclusions.

### `BIP055-I5`: Per-Module Incremental Recompilation

Upgrade `babble-maven-plugin`'s manifest and `JvmAotCompiler.compileDirectory(...)` to track per-module static-import and cross-module-inlining dependency edges:

- Recompile only modified `.ba` modules and their reverse transitive dependents when options and Java classpath are unchanged.
- Prune only stale `.class` files belonging to removed or recompiled modules and update `babble/modules.index` deterministically.
- Add `maven-invoker-plugin` tests proving leaf edits do not recompile unrelated sibling modules while interface/export changes properly recompile all transitive importers (including `-O1`/`-O2` inlined callers).

**Exit criteria:** deterministic `.class` output byte-identical to a clean build after any single-file or multi-file edit, verified by invoker tests across `-O0`, `-O1`, and `-O2`.

---

## 10. Future Work (Out of Scope for `BIP055`)

- **Cross-JAR Babble library dependencies & `.bameta` module summaries:** once `BIP053` and `BIP054` stabilize `TypedModuleSummary` and `CallContract`, allow Maven module B to `import(...)` compiled Babble libraries from Maven dependency JAR A without duplicating A's `.class` files.
- **`babble:test` goal:** expose `.batest.md` execution for external Babble projects without coupling end-user builds to `babble-crib`.
- **Optional `<packaging>babble</packaging>` extension & Maven Central publishing:** custom lifecycle mapping for zero-boilerplate pure-Babble POMs, plus BOM / Central release workflow.
