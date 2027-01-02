# Babble Axioms (`org.babblelang.axioms`)

Every assumption the analysis, compiler, interpreter, and optimizer make about specific Java classes, third-party nullability annotations, or Babble built-ins lives in this directory ([BIP019](../../../../../../../docs/design/04-implemented/bip019_refactoring-axioms.md)).

## Format and Canonical Order

- **One file per Java package:** axioms about the classes of a package `a.b` live in `a/b/curated.ba`.
- **Babble prelude:** `builtins.ba` declares Babble's ordinary built-in functions (`int`, `assert`, `same`, `classof`, …).
- **Third-party annotation stubs:** one `.java` stub per annotation, declaring what the annotation means (`@MeansNonNull`, `@MeansNullable`, `@MeansNullMarked`, `@MeansNullUnmarked`).
- **Canonical order** (enforced by `AxiomsTestCase` and `babblefmt`):
  1. Top-level axioms are sorted by the target class's binary name (`java.util.AbstractMap$SimpleEntry` after `java.util.AbstractMap`), with a class's `class (...)` axiom before standalone member axioms for that class, and member axioms sorted by member name then parameter descriptors.
  2. Class words come in fixed order: `exact`, `notnull`, `immutable`, `unordered`, `send`, `sync` (`BIP030` renamed `nullmarked` → `notnull`; `BIP043` added `send` and `sync`; `BIP054-I1` added `unordered`, which marks a container iterating in hash or identity order, `volatile` unless its keys hash deterministically, and which, unlike the other words, a subclass does not inherit: `LinkedHashMap` extends `HashMap`).
  3. Within `class (...)` and `static (...)`, members are sorted by name (`*` first, then `new`, then alphabetically), then by parameter Java erasures compared as JVM type descriptors.
  4. Effect words come in canonical order (`io`, `...`, `volatile`, `pure`, `mut`, `shared`, `nothrow`, `threadsafe`, `idempotent`, `commutative`, `associative`, `monotone`, `injective`, `view`, `shallow`, `storesCallback`, `fresh`, `aliasesElements`, `foldable`, `nonneg`, `positive`, `nonzero`, `unique`, followed optionally by `calling <param>`), where `...` keeps tier-7 bytecode-inferred effects while declaring return/parameter nullability (`BIP030`), `storesCallback` + `calling <param>` declare synchronous Java SAM element flow and callback-return storage into the receiver (`BIP052-D14`), `aliasesElements` marks a factory whose returned container holds its arguments as elements, possibly in more than one slot (`List.of`, `Collections.nCopies`, `BIP054-I1`; it combines with `...`), and `nonneg`/`positive`/`nonzero` declare scalar return bounds (`BIP047-D14`, restricted to `final` classes and `static` methods so Babble classes implementing open Java interfaces like `CharSequence`/`Collection`/`Map` cannot violate them).
  5. Every concrete reference type in a Java axiom signature or return type explicitly states `!` (non-null) or `?` (nullable) (unless in a `| null` union); primitives take neither `!` (nullable boxed uses `?`), and type variables distinguish `T` (parametric), `T!` (non-null), and `T?` (nullable). The element nullness of an array return type is honored too: `(array of T?)!` (`Arrays.copyOf`, `Collection.toArray`, `Stream.toArray`, whose elements may be `null` even in a `class notnull`) types the result's elements nullable, `(array of java.lang.Throwable!)!` non-null (`BIP032` `J3`).
  6. Every `.ba` file is formatter-clean; comments sit directly above an axiom or member.

## Verified and Trusted Facts

`babble -axioms <class>` prints the tier of each fact about a member (`BIP054-D4`):

- `# verified:` the bytecode proves it with no axiom at all.
- `# trusted:` it rests on an axiom, on this member or on one that its body calls.

`BIP054-I4` verifies three additional pockets from bytecode without axioms: structural immutability of `final` classes (all-`final` deeply immutable fields across the superclass chain and constructors that do not leak `this`, enabling `Send` and `Sync`), synchronous callback lifetimes (`calling`, `BIP054-D9`), and single concrete return classes (`BIP054-D8`). A callback passed to a Java SAM parameter that is neither proved/curated `calling` nor declared `threadsafe` — or stored into a Java field — must be `threadsafe` with `Sync` captures (`E0311`, `BIP054-D10`).

What the bytecode of a method shows says nothing about a subclass that overrides it. Such facts are marked `(only on an object built in the same function)`: everywhere else, a call to that method gets the strictest contract (`BIP054-I3`). An axiom on an overridable method is trusted for every subclass, and is marked `(a subclass may override it)`.

An axiom that the bytecode does not prove stays, and stays trusted. An axiom that the bytecode *disproves*, because the contrary happens on every path that returns normally (including `class immutable` and `calling` axioms), is an error (`BIP054-D5`): `AxiomsTestCase` checks the curated axioms, and the compiler checks the axioms of a program (`E0501`).

## Files

### Built-in Prelude

- `builtins.ba` — ordinary Babble built-ins (`assert`, `bool`, `byte`, `char`, `classof`, `double`, `float`, `int`, `long`, `same`, `short`, `string`, `suppose`)

### Curated Java Package Axioms

- `java/io/curated.ba` — `FileInputStream`, `FileOutputStream`, `InputStream`, `OutputStream`, `PrintStream`, `StringWriter`
- `java/lang/curated.ba` — protocol contracts (`Comparable`, `Iterable`, `Object`), `Class`, `CharacterData.digit` (package-private, JDK-only implementations), `IO` (`JEP 512`), `String`, `StringBuilder`/`StringBuffer`, `CharSequence`, boxed wrappers, `Math`/`StrictMath`, `System` (`arraycopy`), `Runtime`, `ProcessBuilder`, `Thread`, `Throwable` and `Error` constructors (JFR's `jfrTracing` read, JDK 22+)
- `java/lang/foreign/curated.ba` — `Arena`, `FunctionDescriptor`, `Linker`, `MemoryLayout` hierarchy, `MemorySegment`, `SegmentAllocator`, `SymbolLookup`, `ValueLayout` (`JEP 454`)
- `java/lang/reflect/curated.ba` — `Array` (`set`), `Proxy`
- `java/math/curated.ba` — `BigInteger`
- `java/net/curated.ba` — `DatagramPacket`, `DatagramSocket`, `HttpURLConnection`, `InetAddress`, `InetSocketAddress`, `ServerSocket`, `Socket`, `URI`, `URL` (`equals`, `hashCode` perform DNS I/O), `URLConnection`
- `java/nio/curated.ba` — `CharBuffer`
- `java/nio/file/curated.ba` — `DirectoryStream` (`iterator` performs OS directory I/O), `Files`, `Path`
- `java/time/curated.ba` — `LocalDate`
- `java/util/curated.ba` — core collections, maps, entries, iterators (including `PrimitiveIterator` `nextInt` / `nextLong` / `nextDouble`, which the inherited `Iterator.next` default calls), `Comparator`, `Optional`, `Arrays`, `Collections`, `IdentityHashMap`, `Scanner`, `ServiceLoader`, `StringTokenizer`, `WeakHashMap`, and collection/entry constructors
- `java/util/concurrent/curated.ba` — `ConcurrentHashMap`, `CopyOnWriteArrayList`
- `java/util/concurrent/atomic/curated.ba` — `AtomicBoolean`, `AtomicInteger`, `AtomicLong`, `AtomicReference`
- `java/util/function/curated.ba` — null-marked `java.util.function` functional interfaces, whose generic abstract methods declare their type variables parametric (`fn ... (t: T): R`, as JSpecify bounds them `T extends @Nullable Object`)
- `java/util/regex/curated.ba` — `Pattern`
- `java/util/stream/curated.ba` — `BaseStream`, `Gatherer`/`Gatherers` (`JEP 485`), `Stream`, primitive streams, `StreamSupport`
- `jdk/internal/util/curated.ba` — `DecimalDigits.uncheckedGetChars*` (JDK 25+ `Unsafe` digit writers), `Preconditions.outOfBounds` (unexported, JDK-only exception formatters)
- `org/babblelang/runtime/jvm/curated.ba` — `Range`, `IntRange`, `LongRange`, `CharRange`, `DoubleRange`, `ComparableRange`, `ParallelSupport`, `Float16`, `BFloat16`
- `org/babblelang/runtime/jvm/mmap/curated.ba` — `FfmMappedRegion`, `HeapByteMappedRegion`, `MappedFile`, `MappedFiles`, `MappedRegion`, `MappedRegionProvider`
- `org/babblelang/runtime/tensor/curated.ba` — `DType`, `StorageFormat`, `Tensor`, `TensorBackend`, `TensorBuilder`, `TensorShapeException`

### Third-Party Nullness Annotation Stubs

- `android/annotation/NonNullAxioms.java`, `NullableAxioms.java`
- `androidx/annotation/NonNullAxioms.java`, `NullableAxioms.java`
- `edu/umd/cs/findbugs/annotations/NonNullAxioms.java`, `NullableAxioms.java`
- `io/micronaut/core/annotation/NonNullAxioms.java`, `NullableAxioms.java`
- `jakarta/annotation/NonnullAxioms.java`, `NullableAxioms.java`
- `javax/annotation/CheckForNullAxioms.java`, `NonnullAxioms.java`, `NullableAxioms.java`
- `lombok/NonNullAxioms.java`
- `org/babblelang/effects/NotNullAxioms.java`
- `org/jetbrains/annotations/NotNullAxioms.java`, `NullableAxioms.java`
- `org/jspecify/annotations/NonNullAxioms.java`, `NullableAxioms.java`, `NullMarkedAxioms.java`, `NullUnmarkedAxioms.java`
- `reactor/util/annotation/NonNullAxioms.java`, `NullableAxioms.java`

## `QUESTIONABLE` Axioms

Every axiom below is statically enforced as an inherited contract on Babble classes/interfaces (and SAM lambdas for `Comparator`), on every Babble callback a Java call keeps in an object of these types or of a type that yields one (`Comparator.comparing(key)`, `stream.map(f)` whose `iterator()` runs `f`: `BuiltinAxioms.retainedCallbackContract`, `BIP032` round 16), and known offending JDK classes (`java.net.URL`, `java.util.Scanner`, `java.util.ServiceLoader`, `java.nio.file.DirectoryStream`, `java.util.WeakHashMap`, `java.util.IdentityHashMap`) carry explicit overrides, but arbitrary external Java implementations behind these open supertypes remain trusted:

- `java/lang/curated.ba`: `java.lang.Comparable` (`compareTo` assumed pure on every Java implementation)
- `java/lang/curated.ba`: `java.lang.Iterable` (`iterator` assumed pure shared view on every other Java implementation; not `nothrow`, since a stale `subList` view throws `ConcurrentModificationException`, `BIP032` round 13)
- `java/lang/curated.ba`: `java.lang.Object.equals` (assumed pure on every other Java implementation)
- `java/lang/curated.ba`: `java.lang.Object.hashCode` and `java.lang.Object.toString` (assumed pure volatile on every other Java implementation)
- `java/lang/curated.ba`: `java.lang.Throwable.getMessage` and `java/io/curated.ba`: `java.io.StringWriter.getBuffer` (assumed pure and `nothrow` on every subclass, `BIP054-I3`)
- `java/util/curated.ba`: `java.util.Collection`, `java.util.List`, `java.util.Map`, `java.util.Iterator`, `java.util.ListIterator` (core collection/iterator effect contracts assumed for every other Java implementation, and sub-views such as `SubList` / `TreeMap` `subMap` / access-order `LinkedHashMap` can still mutate; `Collection.size` / `isEmpty` / `iterator`, `Iterator.hasNext` and `Map.Entry.getKey` / `getValue` are not `nothrow`, since stale `subList` views, closed `Scanner`s and removed `IdentityHashMap` / `EnumMap` entries throw, `BIP032` round 13)
- `java/util/curated.ba`: `java.util.Comparator` (`compare` assumed pure on every Java implementation)
