package org.babblelang.backend.nativecpp;

import java.util.List;
import org.babblelang.ir.IrDumpable;
import org.babblelang.ir.IrTarget;
import org.babblelang.ir.IrTier;

/**
 * Linked restricted-C++17 translation unit model & {@link IrDumpable} printer for {@link
 * IrTier#CPP} ({@code BIP050-I1}).
 *
 * <p>{@link #fullTranslationUnit()} includes {@code #include "babble_rt.hpp"}, static string and
 * {@code BIP062} site tables, module globals, forward declarations, function bodies, and {@code
 * main()}, while {@link IrDumpable#printCanonical(IrTarget)} omits runtime boilerplate so {@code
 * -Dbabble.dumpIr=cpp} and {@code .batest.md} {@code ```cpp} assertions stay concise and readable.
 */
public record CppModuleModel(
        String fullTranslationUnit,
        String canonicalProgramBody,
        List<RenderedFunc> functions,
        List<RenderedInit> moduleInits)
        implements IrDumpable {

    public record RenderedFunc(
            int moduleIndex,
            String moduleDisplayName,
            int functionId,
            String babbleName,
            String cppName,
            String declaration,
            String definition) {}

    public record RenderedInit(
            int moduleIndex, String moduleDisplayName, String cppName, String definition) {}

    public CppModuleModel {
        functions = List.copyOf(functions);
        moduleInits = List.copyOf(moduleInits);
    }

    @Override
    public IrTier tier() {
        return IrTier.CPP;
    }

    @Override
    public String printRaw() {
        return canonicalProgramBody;
    }

    @Override
    public String printCanonical(IrTarget target) {
        if (target instanceof IrTarget.Module) {
            return canonicalProgramBody.strip();
        }
        if (target instanceof IrTarget.TopLevel) {
            if (!moduleInits.isEmpty()) {
                return moduleInits.get(moduleInits.size() - 1).definition().strip();
            }
            throw new IllegalArgumentException("No top-level module init function in C++17 module");
        }
        if (target instanceof IrTarget.Fn f) {
            StringBuilder sb = new StringBuilder();
            for (RenderedFunc fn : functions) {
                if (f.name().equals(fn.babbleName()) || f.name().equals(fn.cppName())) {
                    if (!sb.isEmpty()) {
                        sb.append("\n\n");
                    }
                    sb.append(fn.definition().strip());
                }
            }
            if (!sb.isEmpty()) {
                return sb.toString();
            }
            throw new IllegalArgumentException("No C++17 function matching: " + f.format());
        }
        throw new IllegalArgumentException(
                "Target not supported in BIP050-I1 C++17 printer: " + target.format());
    }
}
