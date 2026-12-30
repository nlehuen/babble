package org.babblelang.analysis.typed;

import org.babblelang.analysis.model.CoreCollectionSpec;
import org.babblelang.analysis.model.CoreOpId;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;

/**
 * Canonical AST-free and reflection-free resolved member and call targets attached directly onto
 * {@link TypedExpr} nodes during front-end elaboration ({@code BIP098-D6}).
 */
public sealed interface ResolvedTarget {

    /** Pre-resolved static member selection or field write target. */
    sealed interface Member extends ResolvedTarget {
        record ModuleExport(
                ModuleDescriptor module, int exportIndex, String exportName, Type exportType)
                implements Member {}

        record PublicStaticDef(TypeDescriptor owner, String memberName) implements Member {}

        record JavaField(LoweringTargets.JavaFieldTarget target) implements Member {}

        record ClassField(TypeDescriptor owner, String fieldName, int memberIndex, boolean mutable)
                implements Member {}
    }

    /** Pre-resolved static call dispatch target. */
    sealed interface Call extends ResolvedTarget {
        record ModuleImport(ModuleDescriptor module, boolean nonCyclicStatic) implements Call {}

        record BuiltinOwnership(String name) implements Call {
            /** {@code move(this.f)} of an owned {@code var} field: reads it and leaves null. */
            public static final String TAKE = "take";

            /** {@code this.f = v} of an owned field: yields null instead of {@code v}. */
            public static final String PUT = "put";
        }

        /**
         * A call of a core collection factory held by a value ({@code def mk = list of double} then
         * {@code mk(3, f)}); {@code initFn} marks {@code (size, fn)}, which calls {@code fn} once
         * per index.
         */
        record CollectionFactory(CoreCollectionSpec spec, boolean initFn) implements Call {}

        record ListToArray(Type.Array resultArray) implements Call {}

        record ArrayOp(CoreOpId opId, LoweringTargets.ArrayOpTarget target) implements Call {}

        record SliceOp(CoreOpId opId, LoweringTargets.SliceOpTarget target) implements Call {}

        record JavaMethod(LoweringTargets.JavaCallTarget target) implements Call {}

        record JavaConstructor(LoweringTargets.JavaConstructorTarget target) implements Call {}

        record Overload(TypedOverloadResolution resolution, PrimitiveKind restKind)
                implements Call {}

        record Babble(FunctionType function, LoweringTargets.ArgumentBinding binding)
                implements Call {}
    }
}
