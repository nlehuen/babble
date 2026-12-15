package org.babblelang.backend.nativecpp;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Locates {@code cosmoc++} (or host C++17 fallback {@code g++}/{@code clang++}), writes {@code
 * --emit-cpp} inspection bundles, and compiles restricted C++17 translation units into native
 * executables ({@code BIP050-I1}, {@code BIP050-D7}).
 */
public final class CosmoToolchain {
    public record ResolvedCompiler(String executable, boolean isCosmo, boolean isClangLike) {}

    public record EmitBundle(Path cppFile, Path headerFile, Path compileScript) {}

    private CosmoToolchain() {}

    /** Loads the embedded self-contained {@code babble_rt.hpp} header text. */
    public static String loadRuntimeHeader() throws IOException {
        return BabbleRuntimeHeader.load();
    }

    /**
     * Resolves the C++17 compiler executable according to {@code options}:
     *
     * <ol>
     *   <li>Explicit {@code -cxx <compiler>} override
     *   <li>{@code $COSMOCC_HOME/bin}, {@code ~/.local/cosmocc/bin}, or {@code $PATH} for {@code
     *       cosmoc++} (or {@code <arch>-unknown-cosmo-c++} when {@code -arch host})
     *   <li>Host {@code g++} or {@code clang++} fallback when Cosmopolitan is not installed
     * </ol>
     */
    public static ResolvedCompiler resolveCompiler(NativeCompileOptions options)
            throws IOException {
        Objects.requireNonNull(options, "options");
        if (options.cxxCompiler() != null) {
            String cmd = options.cxxCompiler().trim();
            boolean cosmo = cmd.contains("cosmo");
            boolean clang = cosmo || cmd.contains("clang");
            return new ResolvedCompiler(cmd, cosmo, clang);
        }
        String cosmoBinName = cosmoCompilerName(options.arch());
        Path foundCosmo = findCosmoBinary(cosmoBinName);
        if (foundCosmo != null) {
            return new ResolvedCompiler(foundCosmo.toString(), true, false);
        }
        if ("host".equals(options.arch())) {
            Path fallbackFat = findCosmoBinary("cosmoc++");
            if (fallbackFat != null) {
                return new ResolvedCompiler(fallbackFat.toString(), true, false);
            }
        }
        Path gxx = findOnPath("g++");
        if (gxx != null) {
            return new ResolvedCompiler(gxx.toString(), false, false);
        }
        Path clangxx = findOnPath("clang++");
        if (clangxx != null) {
            return new ResolvedCompiler(clangxx.toString(), false, true);
        }
        throw new IOException(
                "No C++17 toolchain found: install cosmocc ($COSMOCC_HOME/bin/cosmoc++ or"
                        + " ~/.local/cosmocc/bin/cosmoc++) or g++/clang++, or pass -cxx <compiler>");
    }

    static String cosmoCompilerName(String arch) {
        if ("host".equals(arch)) {
            String osArch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
            if (osArch.contains("aarch64") || osArch.contains("arm64")) {
                return "aarch64-unknown-cosmo-c++";
            }
            return "x86_64-unknown-cosmo-c++";
        }
        return "cosmoc++";
    }

    private static Path findCosmoBinary(String binaryName) {
        String envHome = System.getenv("COSMOCC_HOME");
        if (envHome != null && !envHome.isBlank()) {
            Path candidate = Path.of(envHome, "bin", binaryName);
            if (Files.isExecutable(candidate)) {
                return candidate;
            }
        }
        String userHome = System.getProperty("user.home");
        if (userHome != null && !userHome.isBlank()) {
            Path localCandidate = Path.of(userHome, ".local", "cosmocc", "bin", binaryName);
            if (Files.isExecutable(localCandidate)) {
                return localCandidate;
            }
        }
        return findOnPath(binaryName);
    }

    public static Path findOnPath(String binaryName) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null || pathEnv.isBlank()) {
            return null;
        }
        String sep = System.getProperty("path.separator", ":");
        for (String entry : pathEnv.split(java.util.regex.Pattern.quote(sep), -1)) {
            if (entry.isBlank()) {
                continue;
            }
            Path p = Path.of(entry, binaryName);
            if (Files.isRegularFile(p) && Files.isExecutable(p)) {
                return p;
            }
        }
        return null;
    }

    /** Constructs the C++17 compiler invocation arguments for {@code cppFile} -> {@code outExe}. */
    public static List<String> buildCompileCommand(
            ResolvedCompiler compiler,
            NativeCompileOptions options,
            Path cppFile,
            Path includeDir,
            Path outExe) {
        List<String> cmd = new ArrayList<>();
        String rawExe = compiler.executable();
        boolean hasSanitizer = rawExe.contains("-fsanitize");
        appendCompilerTokens(cmd, compiler, options);
        cmd.add("-std=c++17");
        if (options.optLevel() == 0) {
            cmd.add("-O0");
        } else {
            cmd.add("-O2");
            cmd.add("-foptimize-sibling-calls");
        }
        if (options.debug() || hasSanitizer) {
            cmd.add("-g");
        }
        cmd.add("-fno-strict-aliasing");
        cmd.add("-fwrapv");
        cmd.add("-ffp-contract=off");
        if (options.isNoGc()) {
            cmd.add("-fno-exceptions");
            cmd.add("-fno-rtti");
        } else if (!hasSanitizer) {
            cmd.add("-fno-rtti");
        }
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!options.isNoGc()
                && !compiler.isClangLike()
                && !hasSanitizer
                && !osName.contains("mac")) {
            cmd.add("-freorder-blocks-and-partition");
        }
        appendCpuFlags(cmd, compiler, options.cpu());
        if (!compiler.isCosmo() && !options.isNoGc()) {
            cmd.add("-pthread");
        }
        cmd.add("-Wno-unused-variable");
        cmd.add("-Wno-unused-function");
        cmd.add("-Wno-unused-but-set-variable");
        cmd.add("-Wno-unused-label");
        cmd.add("-Wno-unused-parameter");
        Path abslSrc = null;
        if (!options.isNoGc()) {
            abslSrc = AbseilToolchainSupport.ensureExtractedSourceDirUnchecked();
            cmd.add("-I");
            cmd.add(abslSrc.toAbsolutePath().toString());
        }
        cmd.add("-I");
        cmd.add(includeDir.toAbsolutePath().toString());
        cmd.add(cppFile.toAbsolutePath().toString());
        String cppName = cppFile.getFileName().toString();
        String outName = outExe.getFileName().toString();
        boolean isHeader =
                cppName.endsWith(".hpp") || cppName.endsWith(".h") || outName.endsWith(".gch");
        if (!options.isNoGc() && !isHeader) {
            Path abslInput =
                    AbseilToolchainSupport.isCompilerReachable(compiler, options)
                            ? AbseilToolchainSupport.ensureCompiledObjectUnchecked(
                                    compiler, options)
                            : abslSrc.resolve("babble_absl.cpp");
            cmd.add(abslInput.toAbsolutePath().toString());
        }
        cmd.add("-o");
        cmd.add(outExe.toAbsolutePath().toString());
        if (!compiler.isCosmo() && !options.isNoGc() && osName.contains("linux")) {
            cmd.add("-ldl");
        }
        return List.copyOf(cmd);
    }

    static void appendCompilerTokens(
            List<String> cmd, ResolvedCompiler compiler, NativeCompileOptions options) {
        String rawExe = compiler.executable();
        if (options.cxxCompiler() != null && rawExe.contains(" ")) {
            for (String tok : rawExe.trim().split("\\s+")) {
                if (!tok.isEmpty()) {
                    cmd.add(tok);
                }
            }
        } else {
            cmd.add(rawExe);
        }
    }

    /**
     * Writes a self-contained C++17 source bundle for {@code --emit-cpp} ({@code BIP050-I1}).
     *
     * <p>When {@code outputPath} ends in {@code .cpp}, writes {@code outputPath} and sibling {@code
     * babble_rt.hpp} (plus bundled Abseil sources when GC is enabled). Otherwise treats {@code
     * outputPath} as an output directory and writes {@code program.cpp}, {@code babble_rt.hpp}, an
     * executable {@code compile.sh}, and bundled Abseil sources when GC is enabled.
     */
    public static EmitBundle writeCppBundle(
            String cppSource, Path outputPath, NativeCompileOptions options) throws IOException {
        String headerText = loadRuntimeHeader();
        String fileName = outputPath.getFileName().toString();
        if (fileName.endsWith(".cpp") || fileName.endsWith(".cc") || fileName.endsWith(".cxx")) {
            Path parent = outputPath.toAbsolutePath().normalize().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path bundleDir = parent != null ? parent : Path.of(".");
            Path headerPath = bundleDir.resolve("babble_rt.hpp");
            Files.writeString(headerPath, headerText, StandardCharsets.UTF_8);
            if (!options.isNoGc()) {
                AbseilToolchainSupport.copySourceIntoBundleDir(bundleDir);
            }
            Files.writeString(outputPath, cppSource, StandardCharsets.UTF_8);
            return new EmitBundle(outputPath, headerPath, null);
        }
        Path dir = outputPath.toAbsolutePath().normalize();
        Files.createDirectories(dir);
        Path headerPath = dir.resolve("babble_rt.hpp");
        Path cppPath = dir.resolve("program.cpp");
        Path scriptPath = dir.resolve("compile.sh");
        Files.writeString(headerPath, headerText, StandardCharsets.UTF_8);
        if (!options.isNoGc()) {
            AbseilToolchainSupport.copySourceIntoBundleDir(dir);
        }
        Files.writeString(cppPath, cppSource, StandardCharsets.UTF_8);
        Files.writeString(scriptPath, buildCompileShellScript(options), StandardCharsets.UTF_8);
        makeExecutableBestEffort(scriptPath);
        return new EmitBundle(cppPath, headerPath, scriptPath);
    }

    static void appendCpuFlags(List<String> cmd, ResolvedCompiler compiler, String cpu) {
        if (cpu == null || "baseline".equals(cpu)) {
            return;
        }
        boolean dualArchCosmo =
                compiler.isCosmo() && !compiler.executable().contains("-unknown-cosmo-");
        if (dualArchCosmo) {
            if ("x86-64-v3".equals(cpu) || "native".equals(cpu)) {
                cmd.add("-Xx86_64-march=x86-64-v3");
                cmd.add("-Xaarch64-march=armv8.2-a+simd");
            }
            return;
        }
        String osArch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean isArm64 =
                compiler.executable().contains("aarch64")
                        || osArch.contains("aarch64")
                        || osArch.contains("arm64");
        if ("x86-64-v3".equals(cpu)) {
            cmd.add(isArm64 ? "-march=armv8.2-a+simd" : "-march=x86-64-v3");
        } else if ("native".equals(cpu)) {
            cmd.add(
                    compiler.isCosmo()
                            ? (isArm64 ? "-march=armv8.2-a+simd" : "-march=x86-64-v3")
                            : "-march=native");
        }
    }

    private static String buildCompileShellScript(NativeCompileOptions options) {
        String optFlag = options.optLevel() == 0 ? "-O0" : "-O2 -foptimize-sibling-calls";
        String dbgFlag = options.debug() ? " -g" : "";
        String ehFlag = options.isNoGc() ? " -fno-exceptions" : "";
        String hostLibs = options.isNoGc() ? "" : "-pthread";
        String cosmoCpuFlag =
                ("x86-64-v3".equals(options.cpu()) || "native".equals(options.cpu()))
                        ? " -Xx86_64-march=x86-64-v3 -Xaarch64-march=armv8.2-a+simd"
                        : "";
        String hostCpuFlag =
                "x86-64-v3".equals(options.cpu())
                        ? " -march=x86-64-v3"
                        : ("native".equals(options.cpu()) ? " -march=native" : "");
        String extraSources = options.isNoGc() ? "" : " \"$DIR/babble_absl.cpp\"";
        return """
        #!/usr/bin/env sh
        set -eu
        DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
        if [ -n "${CXX:-}" ]; then
          COMPILER="$CXX"
          OUT="${1:-$DIR/program}"
          EXTRA_LIBS="%s"
          CPU_FLAGS="%s"
        elif [ -n "${COSMOCC_HOME:-}" ] && [ -x "$COSMOCC_HOME/bin/cosmoc++" ]; then
          COMPILER="$COSMOCC_HOME/bin/cosmoc++"
          OUT="${1:-$DIR/program.com}"
          EXTRA_LIBS=""
          CPU_FLAGS="%s"
        elif [ -x "${HOME:-}/.local/cosmocc/bin/cosmoc++" ]; then
          COMPILER="$HOME/.local/cosmocc/bin/cosmoc++"
          OUT="${1:-$DIR/program.com}"
          EXTRA_LIBS=""
          CPU_FLAGS="%s"
        elif command -v cosmoc++ >/dev/null 2>&1; then
          COMPILER="cosmoc++"
          OUT="${1:-$DIR/program.com}"
          EXTRA_LIBS=""
          CPU_FLAGS="%s"
        elif command -v g++ >/dev/null 2>&1; then
          COMPILER="g++"
          OUT="${1:-$DIR/program}"
          EXTRA_LIBS="%s"
          CPU_FLAGS="%s"
        else
          COMPILER="clang++"
          OUT="${1:-$DIR/program}"
          EXTRA_LIBS="%s"
          CPU_FLAGS="%s"
        fi
        exec "$COMPILER" -std=c++17 %s%s -fwrapv -ffp-contract=off -fno-rtti%s $CPU_FLAGS $EXTRA_LIBS \\
          -Wno-unused-variable -Wno-unused-function -Wno-unused-but-set-variable -Wno-unused-label -Wno-unused-parameter \\
          -I "$DIR" "$DIR/program.cpp"%s -o "$OUT"
        """
                .formatted(
                        hostLibs,
                        hostCpuFlag,
                        cosmoCpuFlag,
                        cosmoCpuFlag,
                        cosmoCpuFlag,
                        hostLibs,
                        hostCpuFlag,
                        hostLibs,
                        hostCpuFlag,
                        optFlag,
                        dbgFlag,
                        ehFlag,
                        extraSources);
    }

    /** Compiles {@code cppSource} into an executable at {@code outputExe}. */
    public static ResolvedCompiler compileToExecutable(
            String cppSource, Path outputExe, NativeCompileOptions options) throws IOException {
        ResolvedCompiler compiler = resolveCompiler(options);
        Path outAbs = outputExe.toAbsolutePath().normalize();
        if (outAbs.getParent() != null) {
            Files.createDirectories(outAbs.getParent());
        }
        Path tmpDir = Files.createTempDirectory("babble-native-");
        try {
            Path headerPath = tmpDir.resolve("babble_rt.hpp");
            Path cppPath = tmpDir.resolve("program.cpp");
            Files.writeString(headerPath, loadRuntimeHeader(), StandardCharsets.UTF_8);
            Files.writeString(cppPath, cppSource, StandardCharsets.UTF_8);
            Path tmpOut = tmpDir.resolve("out_bin");
            List<String> cmd = buildCompileCommand(compiler, options, cppPath, tmpDir, tmpOut);
            String compilerOut = "";
            int exit = -1;
            for (int attempt = 0; attempt < 2; attempt++) {
                Files.deleteIfExists(tmpOut);
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.redirectErrorStream(true);
                Process proc = pb.start();
                try (InputStream in = proc.getInputStream()) {
                    compilerOut = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                try {
                    exit = proc.waitFor();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while running " + compiler.executable(), e);
                }
                if (exit == 0 || !compilerOut.contains("internal compiler error:")) {
                    break;
                }
            }
            if (exit != 0) {
                throw new IOException(
                        "Native C++17 compilation failed ("
                                + compiler.executable()
                                + " exited with "
                                + exit
                                + "):\n"
                                + compilerOut);
            }
            Files.move(tmpOut, outAbs, StandardCopyOption.REPLACE_EXISTING);
            makeExecutableBestEffort(outAbs);
            if (options.zipDir() != null) {
                bundleZipAssets(outAbs, options.zipDir());
            }
            return compiler;
        } finally {
            deleteRecursivelyBestEffort(tmpDir);
        }
    }

    public static void bundleZipAssets(Path apeExe, Path zipDir) throws IOException {
        if (!Files.isDirectory(zipDir)) {
            throw new IOException("Asset directory for -zip does not exist: " + zipDir);
        }
        Path targetAbs = apeExe.toAbsolutePath().normalize();
        Path zipCmd = findOnPath("zip");
        if (zipCmd != null && hasZipEocd(targetAbs)) {
            // Existing Cosmopolitan APE /zip directory: use a .zip symlink so Info-ZIP never
            // renames extensionless output binaries to <name>.zip.
            Path linkDir = Files.createTempDirectory("babble-zip-link-");
            try {
                Path zipLink = linkDir.resolve("bundle.zip");
                Files.createSymbolicLink(zipLink, targetAbs);
                ProcessBuilder pb =
                        new ProcessBuilder(zipCmd.toString(), "-qr", zipLink.toString(), ".");
                pb.directory(zipDir.toFile());
                pb.redirectErrorStream(true);
                Process proc = pb.start();
                String out;
                try (InputStream in = proc.getInputStream()) {
                    out = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                int code;
                try {
                    code = proc.waitFor();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while bundling -zip assets", e);
                }
                if (code != 0) {
                    throw new IOException(
                            "Failed to bundle -zip assets into " + apeExe + ":\n" + out);
                }
                return;
            } finally {
                deleteRecursivelyBestEffort(linkDir);
            }
        }
        // Pure-Java SFX ZIP trailer (adjusts central-directory & EOCD offsets by executable size)
        Path root = zipDir.toAbsolutePath().normalize();
        List<Path> entries;
        try (Stream<Path> walk = Files.walk(root)) {
            entries = walk.filter(Files::isRegularFile).sorted().toList();
        }
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        try (var zos = new java.util.zip.ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            for (Path file : entries) {
                String rel = root.relativize(file).toString().replace('\\', '/');
                zos.putNextEntry(new java.util.zip.ZipEntry(rel));
                Files.copy(file, zos);
                zos.closeEntry();
            }
        }
        byte[] zipBytes = relocateZipOffsets(baos.toByteArray(), Files.size(targetAbs));
        Files.write(targetAbs, zipBytes, java.nio.file.StandardOpenOption.APPEND);
    }

    private static boolean hasZipEocd(Path file) throws IOException {
        long size = Files.size(file);
        if (size < 22) {
            return false;
        }
        int inspect = (int) Math.min(size, 65557L);
        byte[] tail = new byte[inspect];
        try (var ch = Files.newByteChannel(file, java.nio.file.StandardOpenOption.READ)) {
            ch.position(size - inspect);
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(tail);
            while (buf.hasRemaining()) {
                if (ch.read(buf) < 0) break;
            }
        }
        return findEocdOffset(tail) >= 0;
    }

    private static int findEocdOffset(byte[] buf) {
        for (int i = buf.length - 22; i >= 0; i--) {
            if (buf[i] == 0x50 && buf[i + 1] == 0x4b && buf[i + 2] == 0x05 && buf[i + 3] == 0x06) {
                return i;
            }
        }
        return -1;
    }

    private static byte[] relocateZipOffsets(byte[] zipBytes, long baseOffset) {
        if (baseOffset == 0 || baseOffset > 0xFFFF_FFFFL) {
            return zipBytes;
        }
        int eocd = findEocdOffset(zipBytes);
        if (eocd < 0) {
            return zipBytes;
        }
        java.nio.ByteBuffer bb =
                java.nio.ByteBuffer.wrap(zipBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int totalEntries = Short.toUnsignedInt(bb.getShort(eocd + 10));
        int cdOffset = bb.getInt(eocd + 16);
        int pos = cdOffset;
        for (int i = 0; i < totalEntries && pos + 46 <= eocd; i++) {
            if (bb.getInt(pos) != 0x02014b50) {
                break;
            }
            long oldLocalOff = Integer.toUnsignedLong(bb.getInt(pos + 42));
            bb.putInt(pos + 42, (int) (oldLocalOff + baseOffset));
            int nameLen = Short.toUnsignedInt(bb.getShort(pos + 28));
            int extraLen = Short.toUnsignedInt(bb.getShort(pos + 30));
            int commentLen = Short.toUnsignedInt(bb.getShort(pos + 32));
            pos += 46 + nameLen + extraLen + commentLen;
        }
        bb.putInt(eocd + 16, (int) (Integer.toUnsignedLong(cdOffset) + baseOffset));
        return zipBytes;
    }

    private static void makeExecutableBestEffort(Path path) {
        try {
            Files.setPosixFilePermissions(
                    path,
                    EnumSet.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE,
                            PosixFilePermission.GROUP_READ,
                            PosixFilePermission.GROUP_EXECUTE,
                            PosixFilePermission.OTHERS_READ,
                            PosixFilePermission.OTHERS_EXECUTE));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystem
        }
    }

    private static void deleteRecursivelyBestEffort(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path p : paths) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
            // Best-effort temp cleanup
        }
    }
}
