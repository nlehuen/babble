package org.babblelang.ir.hir;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.NominalRefTypes;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.IrDumpable;
import org.babblelang.ir.IrTarget;
import org.babblelang.ir.IrTier;

/**
 * Self-contained, AST-free High-Level Typed IR ({@code HIR}) of a compiled Babble module or script
 * (BIP014-I1, BIP014-D8).
 */
public record HirModule(
        String className,
        String sourceName,
        int startLine,
        String[] exports,
        String[] topLevelDeclaredNames,
        boolean[] topLevelDeclaredFinals,
        PrimitiveKind[] topLevelDeclaredKinds,
        String[] topLevelDeclaredDescriptors,
        HirFlagSetMeta[] topLevelDeclaredFlagSets,
        List<HirExpr> topLevelStatements,
        Map<Integer, HirFunction> functions,
        Map<Integer, HirClass> classes,
        Map<Integer, HirInterface> interfaces,
        Map<String, LoweringTargets.TypeHierarchyInfo> typeHierarchies,
        Map<String, String> allInterfaceJvmNames,
        Map<String, String> allClassJvmNames,
        Map<String, String> ownInterfaceJvmNames,
        Map<String, String> ownClassJvmNames,
        Map<String, LoweringTargets.ExportedFunctionTarget> ownExportedFunctions,
        int nextVarId,
        int nextOwnerId,
        List<LoweringTargets.WasmImportSpec> wasmImports,
        HirTensorSymMeta tensorSymMeta)
        implements IrDumpable {
    public HirModule {
        exports = exports != null ? exports.clone() : new String[0];
        topLevelDeclaredNames =
                topLevelDeclaredNames != null ? topLevelDeclaredNames.clone() : new String[0];
        topLevelDeclaredFinals =
                topLevelDeclaredFinals != null ? topLevelDeclaredFinals.clone() : new boolean[0];
        int topCount = topLevelDeclaredNames.length;
        if (topLevelDeclaredKinds != null) {
            topLevelDeclaredKinds = topLevelDeclaredKinds.clone();
        } else {
            topLevelDeclaredKinds = new PrimitiveKind[topCount];
            Arrays.fill(topLevelDeclaredKinds, PrimitiveKind.NONE);
        }
        topLevelDeclaredDescriptors =
                topLevelDeclaredDescriptors != null
                        ? topLevelDeclaredDescriptors.clone()
                        : NominalRefTypes.defaultRefDescs(topLevelDeclaredKinds);
        topLevelDeclaredFlagSets =
                topLevelDeclaredFlagSets != null
                        ? topLevelDeclaredFlagSets.clone()
                        : new HirFlagSetMeta[topCount];
        topLevelStatements = List.copyOf(topLevelStatements);
        functions = Collections.unmodifiableMap(new LinkedHashMap<>(functions));
        classes = Collections.unmodifiableMap(new LinkedHashMap<>(classes));
        interfaces = Collections.unmodifiableMap(new LinkedHashMap<>(interfaces));
        typeHierarchies = Collections.unmodifiableMap(new LinkedHashMap<>(typeHierarchies));
        allInterfaceJvmNames =
                Collections.unmodifiableMap(new LinkedHashMap<>(allInterfaceJvmNames));
        allClassJvmNames = Collections.unmodifiableMap(new LinkedHashMap<>(allClassJvmNames));
        ownInterfaceJvmNames =
                Collections.unmodifiableMap(new LinkedHashMap<>(ownInterfaceJvmNames));
        ownClassJvmNames = Collections.unmodifiableMap(new LinkedHashMap<>(ownClassJvmNames));
        ownExportedFunctions =
                ownExportedFunctions != null
                        ? Collections.unmodifiableMap(new LinkedHashMap<>(ownExportedFunctions))
                        : Map.of();
        wasmImports = wasmImports != null ? List.copyOf(wasmImports) : List.of();
        tensorSymMeta = tensorSymMeta != null ? tensorSymMeta : HirTensorSymMeta.EMPTY;
    }

    public HirModule(
            String className,
            String sourceName,
            int startLine,
            String[] exports,
            String[] topLevelDeclaredNames,
            boolean[] topLevelDeclaredFinals,
            List<HirExpr> topLevelStatements,
            Map<Integer, HirFunction> functions,
            Map<Integer, HirClass> classes,
            Map<Integer, HirInterface> interfaces,
            Map<String, LoweringTargets.TypeHierarchyInfo> typeHierarchies,
            Map<String, String> allInterfaceJvmNames,
            Map<String, String> allClassJvmNames,
            Map<String, String> ownInterfaceJvmNames,
            Map<String, String> ownClassJvmNames,
            Map<String, LoweringTargets.ExportedFunctionTarget> ownExportedFunctions,
            int nextVarId,
            int nextOwnerId,
            List<LoweringTargets.WasmImportSpec> wasmImports,
            HirTensorSymMeta tensorSymMeta) {
        this(
                className,
                sourceName,
                startLine,
                exports,
                topLevelDeclaredNames,
                topLevelDeclaredFinals,
                null,
                null,
                null,
                topLevelStatements,
                functions,
                classes,
                interfaces,
                typeHierarchies,
                allInterfaceJvmNames,
                allClassJvmNames,
                ownInterfaceJvmNames,
                ownClassJvmNames,
                ownExportedFunctions,
                nextVarId,
                nextOwnerId,
                wasmImports,
                tensorSymMeta);
    }

    public HirModule(
            String className,
            String sourceName,
            int startLine,
            String[] exports,
            String[] topLevelDeclaredNames,
            boolean[] topLevelDeclaredFinals,
            List<HirExpr> topLevelStatements,
            Map<Integer, HirFunction> functions,
            Map<Integer, HirClass> classes,
            Map<Integer, HirInterface> interfaces,
            Map<String, LoweringTargets.TypeHierarchyInfo> typeHierarchies,
            Map<String, String> allInterfaceJvmNames,
            Map<String, String> allClassJvmNames,
            Map<String, String> ownInterfaceJvmNames,
            Map<String, String> ownClassJvmNames,
            Map<String, LoweringTargets.ExportedFunctionTarget> ownExportedFunctions,
            int nextVarId,
            int nextOwnerId,
            List<LoweringTargets.WasmImportSpec> wasmImports) {
        this(
                className,
                sourceName,
                startLine,
                exports,
                topLevelDeclaredNames,
                topLevelDeclaredFinals,
                null,
                null,
                null,
                topLevelStatements,
                functions,
                classes,
                interfaces,
                typeHierarchies,
                allInterfaceJvmNames,
                allClassJvmNames,
                ownInterfaceJvmNames,
                ownClassJvmNames,
                ownExportedFunctions,
                nextVarId,
                nextOwnerId,
                wasmImports,
                HirTensorSymMeta.EMPTY);
    }

    /** Target-neutral module identifier ({@code BIP025-D3}). */
    public String moduleId() {
        return className;
    }

    public HirFunction function(int id) {
        return functions.get(id);
    }

    public HirClass clazz(int id) {
        return classes.get(id);
    }

    public HirInterface iface(int id) {
        return interfaces.get(id);
    }

    public LoweringTargets.TypeHierarchyInfo typeHierarchy(String id) {
        return typeHierarchies.get(id);
    }

    public boolean isOwnedExportTarget(LoweringTargets.ExportedFunctionTarget t) {
        if (t == null) {
            return false;
        }
        if (className.equals(t.ownerJvmName())) {
            return true;
        }
        return t.isStaticMethod()
                && t.staticOwnerTypeId() != null
                && (ownClassJvmNames.containsKey(t.staticOwnerTypeId())
                        || ownInterfaceJvmNames.containsKey(t.staticOwnerTypeId()));
    }

    public HirModule withUpdates(
            List<HirExpr> newTopLevelStatements,
            Map<Integer, HirFunction> newFunctions,
            Map<Integer, HirClass> newClasses,
            Map<Integer, HirInterface> newInterfaces,
            int newNextVarId,
            int newNextOwnerId) {
        return new HirModule(
                className,
                sourceName,
                startLine,
                exports,
                topLevelDeclaredNames,
                topLevelDeclaredFinals,
                topLevelDeclaredKinds,
                topLevelDeclaredDescriptors,
                topLevelDeclaredFlagSets,
                newTopLevelStatements,
                newFunctions,
                newClasses,
                newInterfaces,
                typeHierarchies,
                allInterfaceJvmNames,
                allClassJvmNames,
                ownInterfaceJvmNames,
                ownClassJvmNames,
                ownExportedFunctions,
                newNextVarId,
                newNextOwnerId,
                wasmImports,
                tensorSymMeta);
    }

    public HirModule withOwnExportedFunctions(
            Map<String, LoweringTargets.ExportedFunctionTarget> newExportedFunctions) {
        return new HirModule(
                className,
                sourceName,
                startLine,
                exports,
                topLevelDeclaredNames,
                topLevelDeclaredFinals,
                topLevelDeclaredKinds,
                topLevelDeclaredDescriptors,
                topLevelDeclaredFlagSets,
                topLevelStatements,
                functions,
                classes,
                interfaces,
                typeHierarchies,
                allInterfaceJvmNames,
                allClassJvmNames,
                ownInterfaceJvmNames,
                ownClassJvmNames,
                newExportedFunctions,
                nextVarId,
                nextOwnerId,
                wasmImports,
                tensorSymMeta);
    }

    @Override
    public IrTier tier() {
        return IrTier.HIR;
    }

    @Override
    public String printRaw() {
        return HirPrinter.print(this);
    }

    @Override
    public String printCanonical(IrTarget target) {
        return HirCanonicalPrinter.print(this, target);
    }
}
