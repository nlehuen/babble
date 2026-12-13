package org.babblelang.ir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.babblelang.runtime.jvm.BabbleException;

/**
 * CLI {@code -Dbabble.dumpIr} observer backed by the unified {@link IrObserver} pipeline ({@code
 * BIP029-I1}, {@code BIP029-D6}).
 */
public final class CliIrDumper {
    private CliIrDumper() {}

    public static IrObserver forSpec(String spec, String internalName, int optLevel) {
        if (spec == null || spec.isBlank()) {
            return null;
        }
        String lower = spec.toLowerCase(Locale.ROOT);
        boolean canonical = lower.endsWith(":canonical") || "canonical".equals(lower);
        String baseSpec =
                canonical && lower.endsWith(":canonical")
                        ? spec.substring(0, spec.length() - ":canonical".length())
                        : spec;
        String baseLower = baseSpec.toLowerCase(Locale.ROOT);
        if (baseLower.equals("mir") || baseLower.startsWith("mir:")) {
            throw new IllegalArgumentException(
                    "Unknown IR tier: mir (expected hir, wat, jvm, or cpp)");
        }
        boolean hirOnly = baseLower.startsWith("hir");
        boolean watOnly = baseLower.startsWith("wat");
        boolean jvmOnly = baseLower.startsWith("jvm");
        boolean cppOnly = baseLower.startsWith("cpp");
        boolean beforeOnly = baseLower.endsWith(":before");
        String afterPrefix =
                baseLower.contains(":after:")
                        ? baseSpec.substring(baseLower.indexOf(":after:") + 1)
                        : null;
        return new IrObserver() {
            @Override
            public boolean wants(IrTier tier, int activeOpt, String stage) {
                if (hirOnly && tier != IrTier.HIR) {
                    return false;
                }
                if (watOnly && tier != IrTier.WAT) {
                    return false;
                }
                if (jvmOnly && tier != IrTier.JVM) {
                    return false;
                }
                if (cppOnly && tier != IrTier.CPP) {
                    return false;
                }
                if (afterPrefix != null) {
                    return afterPrefix.equals(stage);
                }
                if (beforeOnly) {
                    return IrSnapshot.STAGE_BEFORE.equals(stage);
                }
                if (IrSnapshot.STAGE_BEFORE.equals(stage)) {
                    return true;
                }
                if (tier != IrTier.HIR && IrSnapshot.STAGE_FINAL.equals(stage)) {
                    return true;
                }
                return IrSnapshot.STAGE_FINAL.equals(stage) && optLevel > 0;
            }

            @Override
            public void onSnapshot(IrSnapshot snapshot) {
                String tierPrefix = snapshot.tier().label();
                String phase =
                        IrSnapshot.STAGE_BEFORE.equals(snapshot.stage())
                                ? tierPrefix + "-before"
                                : (IrSnapshot.STAGE_FINAL.equals(snapshot.stage())
                                        ? tierPrefix + "-after"
                                        : tierPrefix + "-" + snapshot.stage().replace(':', '-'));
                String text =
                        canonical
                                ? snapshot.ir().printCanonical(new IrTarget.Module())
                                : snapshot.ir().printRaw();
                writeDump(spec, internalName, phase, text);
            }
        };
    }

    private static void writeDump(String target, String internalName, String phase, String text) {
        String lower = target.toLowerCase(Locale.ROOT);
        if ("stderr".equals(lower)
                || "true".equals(lower)
                || "all".equals(lower)
                || "canonical".equals(lower)
                || lower.startsWith("hir")
                || lower.startsWith("wat")
                || lower.startsWith("jvm")
                || lower.startsWith("cpp")) {
            System.err.println("=== " + phase + ": " + internalName + " ===");
            System.err.println(text);
            return;
        }
        Path path = Path.of(target).resolve(internalName + "." + phase + ".txt");
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, text);
        } catch (IOException e) {
            throw new BabbleException("Cannot dump IR to " + path, e);
        }
    }
}
