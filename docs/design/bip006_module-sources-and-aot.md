# BIP006: module sources and ahead-of-time compilation

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
|----------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 006                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Date**       | 2026-11-14                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Status**     | Accepted: the questions of §10 (`BIP006-Q1`–`BIP006-Q8`) were decided (`BIP006-D1`–`BIP006-D8`) as recommended. Covers steps `BIP005-I4` and `BIP005-I5` of [bip005_modules.md](bip005_modules.md) (§11, §12), designed together because `BIP005-I5` is the main user of `BIP005-I4`'s API. `BIP006-I1` (§3), `BIP006-I2`–`BIP006-I3` (§4), and `BIP006-I4`–`BIP006-I6` (§5) are implemented. Amended/extended by [bip055_multi-module-maven-and-babble-plugin.md](bip055_multi-module-maven-and-babble-plugin.md) (`BIP055-I1`–`I5`): `BIP006-D1` promoted from a `runtime` classifier jar to the dedicated `org.babblelang:babble-runtime` JPMS module, and `BIP006-D8` delivered via `babble-maven-plugin`, `JvmAotCompiler.compileDirectory`, and `Launcher.open(...)`. |
| **Depends on** | [bip005_modules.md](bip005_modules.md) (static imports, the module cache, module types), [bip001_bytecode-compiler.md](bip001_bytecode-compiler.md) (`BIP001-I4`, the class layout, `Bootstrap`)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Unblocks**   | Babble programs shipped as a jar, hosts serving modules from anywhere, module tests without temporary files                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |

## 1. Summary

Two features, one seam:

* **`BIP005-I4` (`BIP006-I2`–`BIP006-I3`), module sources.** Where an imported module's source text comes from becomes a host's
  choice: a `ModuleSource` resolves `import("x.ba")` to a module identity, and reads that
  module's text and version. The file system is the default; a map in memory, the class path
  or a database are others.
* **`BIP005-I5` (`BIP006-I4`–`BIP006-I6`), ahead-of-time compilation.** `babblec` compiles a program and the modules it imports
  statically into a jar: one class per file, an index, a launcher, and the Babble runtime.
  `java -jar app.jar` runs it without parsing, analysing or generating anything.

Both rest on a split the code does not make yet, between what **compiles** Babble (the parser,
the analysis, the compiler, the interpreter, ANTLR, ASM) and what **runs** compiled Babble (the
runtime). §2 measures that split; §3 makes it explicit; §4 and §5 build on it.

## 2. What the Babble runtime contains

The question that sizes `BIP005-I5`: once a program is compiled, what does it need that the JRE does
not have ?

### 2.1 Method

1. Compile every script of `src/test/babble/`, both ray tracers, and everything the test suite
   compiles, with `-Dbabble.dumpClasses`: 1 104 generated classes in all, which exercise the
   whole language (closures, classes, interfaces, value classes, modules, Java interop, typed
   code with runtime checks).
2. `jdeps -filter:none -verbose:class` on those classes: the Babble and JDK classes they
   reference directly. (`-filter:none` matters: by default `jdeps` hides dependencies within a
   package, and a first count without it missed half the runtime.)
3. The transitive closure of those, over the class graph of `target/classes` (also `jdeps`),
   plus the built-ins every script gets (`print`, `println`, `assert`, `import`, `same`,
   `classof`, the `java` and `javax` packages). Counts include nested classes.

### 2.2 Findings

* **Generated code references 32 Babble classes**, all but two in `org.babblelang.runtime`
  (`Operators`, `Members`, `Arguments`, `Calls`, `Bootstrap`, `Types`, `ClassShape`,
  `BabbleClass`, `BabbleInstance`, `CompiledFunction`, `Cell`, …), plus `BabbleException` and
  `Namespace`. From the JDK it uses `java.base` only: `java.lang`, `java.lang.invoke`
  (`invokedynamic` bootstraps, `LambdaMetafactory`).
* **The runtime, closed over, is 66 classes and 192 KB**: 52 classes of the `runtime`
  package, the 30 generated code names and those they use (`Faces`, `Overloads`, `JavaTypes`,
  `BoundMethod`, `Module`, …); `Namespace`, `Scope`, `Slot` and `BabbleException`; the four
  native functions; and Java interop's `ImportFunction`, `JavaPackage`, `JavaClass`,
  `JavaMethod`, `BoundJavaMethod`, `JavaObject`. For comparison, all of Babble's classes are
  778 KB, and its compile-time libraries 632 KB more (ANTLR 319 KB, ASM and its extras 313 KB).
* **No third-party library is needed to run.** ANTLR and ASM are compile-time only.
* **Beyond `java.base`, only `java.scripting`**: `ScriptRuntime` holds a `ScriptContext`, whose
  writer `print` uses, and a `ScriptEngine`, which `import` uses. `java.scripting` is part of the
  standard JDK, but a program linked with `jlink` would have to add it, for those two fields.
* **One reference drags in everything else.** `ImportFunction` calls
  `BabbleScriptEngine.importModule`, and the engine reaches the parser, the four analysis
  passes, the interpreter, the compiler, ANTLR and ASM. Generated code reaches it even without
  calling `import`: `Bootstrap` knows `JavaPackage`, which knows its `ImportFunction`. With
  that edge, the closure is 178 Babble classes (760 KB) and both libraries; without it, 66
  classes. It is the only edge from the runtime to the rest of Babble: cutting it, and the two
  `javax.script` fields, is the whole difference.

So the Babble runtime is small, and what it adds to the JRE is the language's semantics, not
infrastructure:

|        What         |                                                                                           Classes                                                                                            |                                         Why the JRE doesn't have it                                         |
|---------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------|
| Operators and truth | `Operators`, `Truth`, `Values`                                                                                                                                                               | Babble's arithmetic (int wrap-around, int/double mixing), `==` across number types, what is true            |
| Calls               | `Arguments`, `Calls`, `Callable`, `CallSite`, `OpSite`, `Frames`, `Undefined`                                                                                                                | named and optional parameters, the one binding algorithm both backends share, the source texts errors quote |
| Inline caches       | `Bootstrap` and its call sites                                                                                                                                                               | the `invokedynamic` bootstraps generated code links against                                                 |
| Functions           | `BabbleFunction`, `CompiledFunction`, `FunctionBody`, `BoundMethod`, `Cell`                                                                                                                  | function values, closures' captured cells, methods bound to receivers                                       |
| Object model        | `BabbleClass`, `BabbleInstance`, `BabbleInterface`, `BabbleType`, `ClassShape`, `Classes`, `Supers`, `Members`, `HasMembers`, `CompiledMethod`, `ClassBody`, `MethodBody`, `InstanceFactory` | classes as values, interfaces with defaults, value classes, privacy, `super`                                |
| Types               | `Types`                                                                                                                                                                                      | runtime boundary type checks, from string descriptors                                                       |
| Java interop        | `JavaPackage`, `JavaClass`, `JavaMethod`, `BoundJavaMethod`, `JavaObject`, `JavaType`, `JavaValue`, `JavaDefaultCall`, `Overloads`, `JavaTypes`, `Faces`                                     | Babble's overload resolution, functions as functional interfaces, instances as Java interfaces              |
| Scopes and errors   | `Namespace`, `Scope`, `Slot`, `BabbleException`                                                                                                                                              | the file scope and packages, which compiled code keeps as namespaces; the language's errors                 |
| Modules             | `Module`, `ScriptRuntime`                                                                                                                                                                    | the module value, and the per-eval state                                                                    |
| Built-ins           | `PrintFunction`, `AssertFunction`, `SameFunction`, `ClassofFunction`, `ImportFunction`                                                                                                       | `print`, `assert`, `same`, `classof`, `import`                                                              |

Two runtime features matter beyond packaging. `Faces` uses `java.lang.reflect.Proxy`, and Java
interop uses reflection; both are in `java.base`, but both need configuration for a GraalVM
native image (§9).

## 3. The runtime boundary

Before either feature, the split of §2 is made explicit, with no change of behaviour.

* **Built-ins move out of the engine.** The engine's constructor builds the implicits
  (`print`, `assert`, `import`, `java`, …). That moves to a runtime class, `Implicits`, which
  the engine and the AOT launcher both call.
* **`import` stops calling the engine.** `ScriptRuntime` gets a `Modules` field, a runtime
  interface with one method: the module an import names, from the module that imports it.

  ```java
  public interface Modules {
      Module load(String name, String importer, ScriptRuntime rt);
  }
  ```

  The importer is the importing file's source name, as `import` resolves relative names
  today; `BIP006-I2` turns it into a `ModuleId` (§4.1).

  `ImportFunction` calls it for names ending in `.ba`. The engine implements it by compiling
  (today's `importModule`, through its cache); the AOT launcher implements it from the jar's
  index (§5.4). Neither the runtime nor the jar sees how the other does it.

* **`javax.script` leaves the runtime.** `ScriptRuntime` holds the writer `print` uses, not a
  `ScriptContext`, and the `Modules`, not a `ScriptEngine`. The engine adapts its context when it
  creates a runtime. The runtime then needs `java.base` alone.

* **`Namespace`, `Scope`, `Slot` and `BabbleException` move to the runtime package**: their
  packages, `engine.impl` and `engine`, also hold the interpreter and the engine. Moving
  `BabbleException` changes every error message, which starts with its name
  (`org.babblelang.runtime.BabbleException: …`): a breaking change, accepted since Babble has
  no users to break. The built-ins keep their packages, `engine.impl.natives` and
  `engine.impl.natives.java`, which hold nothing else. The runtime is those packages.

* **A test keeps the boundary.** `RuntimeBoundaryTestCase` reads the constant pool of every
  runtime class file and fails on a reference to the parser, the analysis, the compiler, the
  interpreter, the engine, a library, or a JDK package outside `java.base`. Run against the code
  before `BIP006-I1`, it reports exactly the edges `BIP006-I1` removes. Without it,
  the next convenience import puts the compiler back into every jar.

* **A runtime jar.** The build also produces `babble-<version>-runtime.jar`, the runtime
  alone (68 classes, 100 KB), with a classifier: a second artifact of the same module, rather
  than a Maven multi-module build (`BIP006-D1`). A script compiled by the engine runs with that jar alone
  on the class path.

* **Sessions keep their modules.** An interactive session keeps one `Modules` for its
  lifetime, as one long eval: a module imported by several inputs is loaded once. Before `BIP006-I1`,
  each input loaded its modules afresh.

## 4. `BIP006-I2`–`BIP006-I3` (`BIP005-I4`): module sources

### 4.1 The API

```java
public interface ModuleSource {
    /** The module an import names, from the module importing it, or null when there is none. */
    ModuleId resolve(String name, ModuleId importer) throws IOException;

    /** The identity of a script the host evaluates, from its source name, or null. */
    default ModuleId identify(String sourceName) { … resolve(sourceName, null), null on failure … }

    /** The text of a module, and its version. */
    ModuleText read(ModuleId module) throws IOException;

    /** The current version of a module, to tell whether a compilation of it is stale. */
    default String version(ModuleId module) throws IOException {
        return read(module).version();
    }
}

public record ModuleId(String key, String displayName) { }
public record ModuleText(String text, String version) { }
```

* The engine attribute `babble.moduleSource` holds one; the default is the file system.
* **The source resolves names** (`BIP006-D7`). It gets the name as written and the importer's identity,
  not a path already resolved against a directory: a database has no directories, and a
  host may want its own rules (a search path, a `std/` prefix for modules it ships).
* **A module is its key.** `ModuleId.key` is what the engine's cache, the per-eval module table
  and cycle detection compare: two spellings of one module must resolve to the same key. The
  display name is what messages show.
* **A version is opaque.** The cache compares the versions of every module an analysis read,
  as it compares file contents today (bip005_modules.md §9): a content hash for files, a row version
  or timestamp for a database. `version` may be cheaper than `read`.
* **The main script has an identity too**, from its `ScriptEngine.FILENAME`: the source's
  `identify`. By default it is what `resolve` gives for the name with no importer. A script
  named after a file need not be one, as when a host evaluates a string under a file's name,
  so `FileModuleSource` gives an identity to a path that does not exist, and its imports are
  resolved from that path's directory, as before `BIP006-I2`. A source that does not know the name gives
  none, and the script's imports are resolved from nowhere in particular (for files, the working
  directory).
* **The importer stays a source name at runtime.** `Modules.load` (§3) gets the importing
  file's source name, which is all generated code knows. The engine maps it back to an identity:
  the module it compiled under that name (its display name), else what `identify` gives. `BIP006-I4`
  makes source names portable (§5.2); until then, this keeps generated code unchanged.
* The types are in `org.babblelang.engine`, with `FileModuleSource.INSTANCE` the default. A
  value of the attribute that is not a `ModuleSource` fails `compile()`.

### 4.2 Sources provided

* `FileModuleSource`, the default: today's behaviour. Keys are real paths (`file:/abs/a.ba`),
  display names the path as it was resolved, versions content hashes, and relative names
  resolve against the importer's directory.
* `FileModuleSource.rooted(root)`: keys and display names relative to a root directory
  (`lib/vec3.ba`), and imports cannot leave it, through `..` or a symbolic link. Names resolve as
  in a map (below): a name starting with `/` is from the root, not from the file system's; a
  script's source name may be absolute inside the root, or relative to it. It is what `babblec`
  uses (§5.2), and what a host sandboxing imports would use.
* `MapModuleSource`: modules given as a map from logical path to text, `/`-separated, relative
  names resolved against the importer's directory within the map, `/` from the root, nothing
  above it. Paths are keys and display names; versions hash the text, so `put` with a new text
  recompiles. Tests use it instead of temporary files; hosts use it for modules they generate or
  keep in memory.
* `ClassPathModuleSource(loader, prefix)`: modules shipped as resources under a prefix, for
  libraries in jars. Paths as in a map; keys are `classpath:` and the path.

### 4.3 What changes in the engine

The four places the engine assumes files (resolving against a directory, `toRealPath` as the
identity, `Files.readString`, freshness by re-reading) go through the source. `CallSite`'s
source name stays a display name; the importer's identity is a `ModuleId` the compiled module
carries, so `import` in a function resolves against the module the function is in, as now.
Errors: `Cannot import x.ba: no such module` when `resolve` returns null, with the file
source keeping `no such file: /abs/x.ba`.

## 5. `BIP006-I4`–`BIP006-I6` (`BIP005-I5`): ahead-of-time compilation

### 5.1 What it produces

```
java -jar babble.jar -compile examples/raytracer-argon/raytracer.ba -o argon.jar
java -jar argon.jar > scene.ppm
```

`-compile main.ba [-o app.jar] [-root dir]`: the jar defaults to `main.jar` next to the script,
the root (of `FileModuleSource.rooted`, so of module keys and display names) to the script's
directory; imports may not leave the root. It prints `Wrote app.jar: N modules` and exits with
0, or 1 when the program does not compile (a syntax, import, analysis, or type error),
2 for a bad command line. The API is `compiler.Babblec.compile(main,
root, jar, context)`, over `BabbleScriptEngine.compileProgram(source, mainName)`, which compiles
a program through the engine's module cache and returns its modules (`ProgramModule`: id,
exports, compiled script), the main one first.

`argon.jar` holds:

* one class (and its nested classes) per module of the program: the main script and every
  module it imports statically, transitively;
* `babble/modules.index`, an index from module keys to display names, classes and exports
  (§5.4), the main module's key, and the program's root relative to the jar's directory (`.`
  by default, for modules compiled while running, §5.4) (`runtime.ProgramIndex`, a tab-separated text resource: a
  generated class was the first draft, a resource is simpler to write and to read, and the
  launcher reads it once);
* the runtime classes of §3, copied in (`BIP006-D3`) from wherever the runtime was loaded (the
  classes directory or a jar), so the jar runs on a plain JRE;
* a manifest with `Main-Class: org.babblelang.runtime.Launcher` (the main key is in the index).

Nothing in it parses, analyses or generates code. ANTLR and ASM are not in it. The jar is
reproducible: entries sorted, the manifest and the index first, every time stamp fixed
(2000-01-01), so compiling a program twice gives byte-identical jars. The runtime adds about
100 KB: a hello world jar is 109 KB, argon's (14 modules) 241 KB.

### 5.2 Stable names

The compiler names things from counters that restart with each JVM: that is fine when the
classes live and die with one run, not in a jar.

* **Class names** come from the module key (`BabbleCompiler.className`): `lib/vec3.ba` becomes
  `babble/lib/vec3$ba`, its class expressions `babble/lib/vec3$ba$k$Vec3` as before. A scheme
  (`file:`, `classpath:`) is dropped, each `.` becomes `$`, and a character a class name can't
  hold, `_`. Two modules practically never share a name (only through names differing in those
  characters), and compiling twice gives the same names. A script that is not a module (a string
  a host evaluates, an interactive input) keeps a name of its own, `org/babblelang/generated/Script$N`.
* **Type ids** (`T17`, from `TypeNode`'s JVM-wide counter) become the module key and the type's
  name: `lib/vec3.ba#Vec3`, then `lib/vec3.ba#Vec3#1` for a second type of that name in the
  file (anonymous ones are named `class`, `object` or `interface`). The name rather than the
  index the first draft proposed: with an index, a class inserted earlier would change every
  id after it, and a different class taking a slot would pass the checks meant for the old
  one. Ids are embedded in class shapes and in type descriptors, so classes
  compiled separately must agree on them. The engine uses the same scheme: a module changed
  after a script was compiled keeps its classes' identity (bip005_modules.md §8.2), and a type error
  between two classes of one name gives both ids. Scripts that are not modules keep `T17`.
* **Source names** in `CallSite`s and the `SourceFile` attribute are the modules' display names,
  which `FileModuleSource.rooted` makes relative to the program root, not the build machine's
  absolute paths: error messages and stack traces read the same on every machine.
* **Determinism**: the same module compiled twice, by two engines, gives byte-identical
  classes (`BabbleCompilerTestCase`).

### 5.3 The launcher

`org.babblelang.runtime.Launcher`, in the runtime: reads the index from its class loader,
builds the implicits (§3), binds `args` as `Main` does, creates a `ScriptRuntime` whose writer is
`System.out` and whose `Modules` is the jar's index, runs the main class, and exits like `Main`:
1 when the script fails, with the message on standard error, worded as `Main` words it
(`Error: Not a number: null in lib/broken.ba at line number 2`, the line from the innermost
frame of a program class; `Error: Stack overflow in main.ba`).

Start-up, for a hello world on the test machine: 100 to 140 ms from the jar, 200 to 270 ms
through the engine (which loads ANTLR and ASM, parses, analyses and generates code). argon's
render takes 60 s from its jar against 68 s through the engine, with the same `scene.ppm`.

### 5.4 Imports in a compiled program

* **Static imports** were resolved by `babblec`: the index maps each module key to its class
  and exports. At runtime, `import` resolves the name from the importing module's key with the
  rules every logical source shares (`runtime.LogicalPaths`, moved from the engine: relative to
  the importer's directory, `/` for the root, `..` never above it), then looks the key up:
  nothing is read. The index does not record what each import resolved to: the same rules give
  the same key, and that serves dynamic imports too.
* **Dynamic imports** (`import(name + ".ba")`) cannot be known before running (`BIP006-D4`). In the jar,
  `Modules` looks for the name in the index first, so a dynamic import of a module the program
  also imports statically works (`BIP006-I5`). Otherwise the import fails with
  `Cannot import x.ba: a compiled program only has the modules it imports statically`; `BIP006-I6`
  first asks `ServiceLoader` for a module compiler (`BIP006-I6`).
* **The module compiler** is `runtime.ModuleCompiler`: `compile(root, key)` returns the
  module's script class, display name and exports, which the launcher runs as it runs the
  jar's. The full Babble jar provides one, `compiler.FileModuleCompiler` (registered in
  `META-INF/services`, which the runtime jar and a program's jar don't have): an engine per
  root, in compile mode, compiling through
  `compileProgram` and a `FileModuleSource.rooted(root)`. So with Babble on the class path,

  ```
  java -cp app.jar:babble.jar org.babblelang.runtime.Launcher arguments...
  ```

  a dynamic import of a module the jar doesn't hold is compiled from its file, as the engine
  would. The root is the system property `babble.root`, else the index's root resolved from
  the jar's directory (`-o out/app.jar` records `..`), else the working directory.

* A compiled module's static imports are analysed from their files (the sources must be
  there, even of modules the jar holds), but at runtime an import the jar holds is the jar's
  module: it runs once, and its state is shared with the rest of the program. Their type ids
  are the same (§5.2), so the types agree, as long as the files are those the jar was compiled
  from. Errors read as in the engine (`Cannot import lib/x.ba: no such file: /root/lib/x.ba`,
  `Syntax error: …`), and lines in compiled modules are reported like the jar's.

* **Once per eval, cycles, read-only exports**: unchanged, they are the runtime's `Module` and
  the per-eval table, which do not care where a module's class came from.

### 5.5 Types

`babblec` always runs type checking and fails compilation on any type error, as `compile()` does.
Runtime checks are already in the classes, as descriptors: nothing of the analysis is needed at
runtime.

### 5.6 What is not compiled ahead of time

* The interpreter: it walks parse trees, which a jar no longer has.
* Interactive sessions: each input is compiled when it is typed.
* Modules imported only dynamically, unless a compiler is present (§5.4).

## 6. How `BIP005-I4` and `BIP005-I5` fit

* The `Modules` interface (§3) is the runtime's side; `ModuleSource` (§4) is the compiler's.
  The engine joins them: its `Modules` compiles what its `ModuleSource` reads. The launcher's
  `Modules` reads compiled classes, and needs no source at all.
* `babblec` is the engine with a `FileModuleSource(root)` and a class writer instead of a class
  loader: it compiles the main script, and through static imports every module, as the engine
  does today, then writes what it compiled instead of loading it.
* Logical module keys (§4.2) are what make class names, type ids and messages portable (§5.2).

## 7. Steps

|      Step       |                                                                                               Content                                                                                                |                                                                         State                                                                          |
|-----------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP006-I1`** | The runtime boundary (§3): `Implicits`, `Modules`, `ScriptRuntime` without `javax.script`, the moves, the boundary test, the runtime jar. No change of behaviour but sessions loading a module once. | Done.                                                                                                                                                  |
| **`BIP006-I2`** | `ModuleSource`, `ModuleId`, `FileModuleSource` as the default; the engine's cache keyed by `ModuleId` and versions.                                                                                  | Done.                                                                                                                                                  |
| **`BIP006-I3`** | `MapModuleSource`, `ClassPathModuleSource`, `FileModuleSource(root)`; module tests moved to `MapModuleSource` where files are incidental.                                                            | Done: `BabbleModulesTestCase` runs in memory, `FileModulesTestCase` keeps what is particular to files and the class path.                              |
| **`BIP006-I4`** | Stable class names, type ids and source names (§5.2), in the engine too.                                                                                                                             | Done.                                                                                                                                                  |
| **`BIP006-I5`** | `babblec` (`-compile … -o …`), the index, the launcher, the runtime copied in.                                                                                                                       | Done, with dynamic imports of indexed modules; the index is a text resource rather than a class (§5.1). `BabblecTestCase` runs the jars in fresh JVMs. |
| **`BIP006-I6`** | Dynamic imports in a compiled program of modules it does not index: a module compiler through `ServiceLoader`, else the error of §5.4.                                                               | Done: `runtime.ModuleCompiler`, `compiler.FileModuleCompiler`, the root in the index and `babble.root`.                                                |

Each step leaves both modes passing the whole suite. The acceptance test of `BIP005-I5` is both ray
tracers compiled into jars and run on a JRE without Babble on the class path: argon's
`scene.ppm` byte for byte, and the start-up time with and without `babblec`.

## 8. Testing

* The boundary test of §3, on every build.
* `MapModuleSource` makes module tests self-contained: `BabbleModulesTestCase` keeps a few
  file tests (real paths, symbolic links, `..`) and moves the rest to maps.
* A `babblec` test compiles a small program with modules into a jar in a temporary directory,
  runs it in a fresh JVM whose class path is the jar alone, and compares its output and exit
  status; and checks that the jar contains no `org.antlr` or `org.objectweb` class.
* Determinism: compiling the same program twice gives byte-identical classes.

## 9. Non-goals

* A GraalVM native image. A compiled jar removes the main obstacle, defining classes at
  runtime, and `RM003` eliminates `Faces` dynamic proxies for compiled classes and standard
  `0..16`-argument SAM callbacks, while GraalVM reflection metadata configuration for Java
  interop and native-image packaging remain deferred to a later design.
* Incremental compilation in `babblec`, or a Maven plugin: the CLI first.
* Changing what a module is, or how imports bind (bip005_modules.md).

## 10. Decisions

These were open questions, each with a recommendation. All were decided as recommended; the
rest of the document assumes them.

**`BIP006-Q1` → `BIP006-D1`. One Maven module with a runtime classifier jar, or a multi-module build ?**
Decided: the classifier jar and the boundary test. A multi-module build enforces the
boundary by construction, but moves every file and every path in the docs for a guarantee the
test already gives.

**`BIP006-Q2` → `BIP006-D2`. Remove `javax.script` from the runtime ?**
Decided: yes, in `BIP006-I1`. It is two fields, and `java.base` alone is what makes a `jlink`ed or
native runtime simplest.

**`BIP006-Q3` → `BIP006-D3`. Copy the runtime into each compiled jar, or reference the runtime jar from the manifest ?**
Decided: copy it. It is under 200 KB, and `java -jar app.jar` with nothing else is the point of
`BIP005-I5`.

**`BIP006-Q4` → `BIP006-D4`. Dynamic imports in a compiled program: fail, or compile when Babble is present ?**
Decided: the index first, then compile when a module compiler is on the class path, else
fail with a message that says why.

**`BIP006-Q5` → `BIP006-D5`. Stable type ids in the engine too, or only in `babblec` ?**
Decided: in both. One scheme is simpler to test, and the engine's stale-module case gets
rarer.

**`BIP006-Q6` → `BIP006-D6`. `babblec`'s type checking: the engine's setting, or error mode by default ?**
Superseded: optional typecheck modes were removed. Type checking is always enforced across every
entry point, including `babblec`.

**`BIP006-Q7` → `BIP006-D7`. What `ModuleSource` gets: the name as written, or a path already resolved ?**
Decided: the name as written, and the importer's identity. Resolution is part of where
modules come from.

**`BIP006-Q8` → `BIP006-D8`. A `babblec` Maven goal ?**
Decided: not now; later. A goal has to be an artifact of its own (packaging `maven-plugin`),
so it cannot be a classifier of the single module `BIP006-D1` keeps. When it comes, it is a separate
`babble-maven-plugin` build depending on the babble artifact, or the reason to revisit `BIP006-D1`.

## 10. AOT jar tree-shaking, minimal implicits, and `-dbg`

`babblec` keeps standalone jars small without breaking dynamic-import extensibility (`BIP006-D4`) or runtime stack traces:

* **Runtime hub decoupling.** Core runtime helpers avoid static references to optional subsystems so class-level reachability can prune unused code: `Receivers` (`requireScope`/`requireAssignable`, depending only on `BabbleException`), `DynamicInstance` (implemented by `InterpretedInstance`, keeping interpreter-only instances out of compiled jars), `Ranges` (`of*` factories split off the non-sealed `Range` interface so unused `*Range` implementations drop out), `ErrorFormat` (deep equality/formatting split off `ArraySupport`), `FaceProxy` + `Faces` (`toJava`/`face`/`toJavaSam` moved off `BabbleObjects`/`Values`), `ModuleImportFunction` (`.ba`-only `import` without `JavaPackage`/`JavaClass`), and direct `new ArrayList`/`LinkedHashSet`/`LinkedHashMap` emission for 0-arg `list`/`set`/`map`.
* **Minimal `babble/$Implicits` & ASM tree-shaking (`RuntimeShaker`).** During compilation, `BabbleCompiler` records `CompiledBabbleScript.AotUsage` (`hasDynamicImport`, `hasJavaImport`, `usedImplicits`) from the final optimized `HirModule`. When no compiled module contains a dynamic `import(expr)` (or first-class `import` reference), `Babblec` generates a synthetic `babble/$Implicits` class binding only the implicits the program actually references (recorded in `ProgramIndex.implicitsClass`), and runs `RuntimeShaker.shake` (an ASM constant-pool and bytecode reachability walk seeded from user classes and `Launcher`) to bundle only reachable `org/babblelang/**` runtime classes. When any module uses a dynamic `import(expr)`, `Babblec` automatically keeps the full runtime and `Implicits.create()` so dynamically compiled modules (`BIP006-D4`) have the complete runtime available.
* **Runtime debug attribute stripping & `-dbg`.** By default, `Babblec` strips `LocalVariableTable` and `LocalVariableTypeTable` from bundled `org/babblelang/**` runtime classes via `RuntimeShaker.stripDebugLocals` while keeping `LineNumberTable` and `SourceFile` intact (preserving exact stack-trace file names and line numbers). Passing `-dbg` to `-compile` disables stripping for full runtime debugger inspection.
