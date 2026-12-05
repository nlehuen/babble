package org.babblelang.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.babblelang.analysis.AliasHeap.ValueRef;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.LoopId;
import org.babblelang.analysis.typed.ParsedEffectPrefix;
import org.babblelang.analysis.typed.SourceSpan;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedFieldDecl;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedPattern;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.ClassShape;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link EvalResult} and the independent post-analysis {@link CapabilityVerifier}
 * pass, exercising hand-corrupted {@link TypedProgramTree} / {@code nodeCapabilities} graphs that a
 * sound front end cannot produce directly.
 */
class CapabilityVerifierTestCase {

    private static final SourceSpan SPAN = new SourceSpan(7, 1, 7, 10, 0, 0);

    private static TypeDescriptor boxDescriptor() {
        TypeDescriptor td =
                new TypeDescriptor("Box#1", ClassShape.Kind.CLASS, "Box", List.of(), true);
        TypeDescriptor.Member v =
                new TypeDescriptor.Member("v", ClassShape.MUTABLE, 0, false, false);
        v.capability = Capability.CONST_SHARED;
        td.members.put("v", v);
        TypeDescriptor.Member m =
                new TypeDescriptor.Member("m", ClassShape.MUTABLE, 1, false, false);
        m.capability = Capability.MUT_SHARED;
        td.members.put("m", m);
        return td;
    }

    private static Type.Instance boxType(TypeDescriptor td) {
        return new Type.Instance(td, List.of());
    }

    private static final Predicate<Type> IMMUTABLE =
            t ->
                    t == Type.INT
                            || t == Type.BOOL
                            || t == Type.STRING
                            || t == Type.NULL
                            || t == Type.NOTHING;

    private static TypedProgramTree treeOf(
            List<TypedTypeDecl> types,
            List<TypedCallable> callables,
            List<TypedExpr> topLevel,
            Map<BindingId, BindingInfo> bindings) {
        return new TypedProgramTree(
                types,
                callables,
                topLevel,
                List.of(),
                List.of(),
                new boolean[0],
                List.of(),
                bindings);
    }

    private static BindingId bid(int id, String name) {
        return new BindingId(id, name, BindingId.BindingKind.LOCAL_VAR);
    }

    private static BindingInfo infoFor(BindingId id, Type type, Type declaredType) {
        return new BindingInfo(
                id,
                type,
                declaredType,
                PrimitiveKind.NONE,
                true,
                true,
                false,
                false,
                true,
                false,
                0,
                0,
                0,
                false,
                true,
                false,
                false,
                false,
                VariableKind.DEFINITION,
                false,
                false,
                true,
                SPAN,
                null);
    }

    private static TypedExpr.VarRef varRef(int nodeId, BindingId id, Type type) {
        return new TypedExpr.VarRef(
                nodeId,
                id,
                id.name(),
                TypedExpr.VarRefKind.LOCAL,
                false,
                true,
                false,
                type,
                SPAN,
                null);
    }

    private static TypedExpr.Literal intLit(int nodeId, int value) {
        return new TypedExpr.Literal(
                nodeId, TypedExpr.LiteralKind.INT, value, Type.INT, SPAN, null);
    }

    private static TypedCallable fnCallable(
            int id,
            String name,
            Type.Function sig,
            Type declaredRet,
            List<TypedParam> params,
            TypedExpr body) {
        return new TypedCallable(
                id,
                TypedCallable.CallableKind.FUNCTION,
                name,
                sig,
                declaredRet,
                true,
                params,
                params.size(),
                -1,
                -1,
                false,
                0,
                0,
                null,
                false,
                false,
                false,
                false,
                false,
                false,
                false,
                0,
                7,
                SPAN,
                List.of(),
                ParsedEffectPrefix.EMPTY,
                Set.of(),
                Map.of(),
                Map.of(),
                List.of(),
                List.of(),
                false,
                List.of(),
                new boolean[0],
                body,
                SPAN,
                null);
    }

    // ---------------------------------------------------------------- EvalResult tests

    @Test
    void evalResultRejectsNullsAndSupportsFactories() {
        assertThrows(
                NullPointerException.class, () -> new EvalResult(null, Capability.CONST_SHARED));
        assertThrows(NullPointerException.class, () -> new EvalResult(ValueRef.EMPTY, null));
        assertThrows(NullPointerException.class, () -> EvalResult.of(ValueRef.EMPTY, null));

        EvalResult ofNullRef = EvalResult.of(null, Capability.MUT_UNIQUE);
        assertSame(ValueRef.EMPTY, ofNullRef.ref());
        assertEquals(Capability.MUT_UNIQUE, ofNullRef.cap());

        EvalResult base = EvalResult.of(ValueRef.EXTERNAL, Capability.MUT_UNIQUE);
        assertSame(ValueRef.EXTERNAL, base.ref());
        assertEquals(Capability.MUT_UNIQUE, base.cap());

        assertSame(EvalResult.EMPTY_CONST_SHARED, EvalResult.constShared(null));
        assertSame(EvalResult.EMPTY_CONST_SHARED, EvalResult.constShared(ValueRef.EMPTY));
        EvalResult extShared = EvalResult.constShared(ValueRef.EXTERNAL);
        assertSame(ValueRef.EXTERNAL, extShared.ref());
        assertEquals(Capability.CONST_SHARED, extShared.cap());

        assertSame(EvalResult.EMPTY_CONST_BORROWED, EvalResult.constBorrowed(null));
        assertSame(EvalResult.EMPTY_CONST_BORROWED, EvalResult.constBorrowed(ValueRef.EMPTY));
        EvalResult extBorrowed = EvalResult.constBorrowed(ValueRef.EXTERNAL);
        assertSame(ValueRef.EXTERNAL, extBorrowed.ref());
        assertEquals(Capability.CONST_BORROWED, extBorrowed.cap());
    }

    // ---------------------------------------------------------------- Completeness & stored types

    @Test
    void rejectsMissingNodeCapability() {
        TypedExpr.Literal lit = intLit(10, 42);
        TypedProgramTree tree = treeOf(List.of(), List.of(), List.of(lit), Map.of());
        IllegalStateException ex =
                assertThrows(
                        IllegalStateException.class,
                        () -> CapabilityVerifier.verify(IMMUTABLE, Map.of(), tree));
        assertTrue(ex.getMessage().contains("Missing capability for Literal #10"));
    }

    @Test
    void rejectsBorrowedAndUniqueInStoredFieldAndNestedTypes() {
        TypeDescriptor td = boxDescriptor();
        Type.Instance box = boxType(td);
        BindingId fid = bid(1, "f");

        TypedFieldDecl borrowedField =
                new TypedFieldDecl(
                        0,
                        "f",
                        fid,
                        box,
                        Capability.CONST_BORROWED,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false,
                        null,
                        0,
                        List.of(),
                        SPAN,
                        null);
        TypedTypeDecl clsDecl =
                new TypedTypeDecl(
                        1,
                        td.id(),
                        ClassShape.Kind.CLASS,
                        "Holder",
                        td,
                        true,
                        true,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(borrowedField),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        false,
                        SPAN,
                        false,
                        List.of(),
                        List.of(),
                        List.of(),
                        true,
                        Set.of(),
                        SPAN,
                        null);
        IllegalStateException fieldEx =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                CapabilityVerifier.verify(
                                        IMMUTABLE,
                                        Map.of(),
                                        treeOf(List.of(clsDecl), List.of(), List.of(), Map.of())));
        assertTrue(fieldEx.getMessage().contains("illegal capability const borrowed"));

        // Nested borrowed element inside nullable Type.Union stored in a shared local declaration.
        Type badNullableList =
                Type.union(
                        List.of(
                                new Type.JavaInstance(
                                        List.class,
                                        List.of(box),
                                        List.of(Capability.CONST_BORROWED)),
                                Type.NULL));
        BindingId localId = bid(2, "bad");
        TypedExpr.Literal nullLit =
                new TypedExpr.Literal(11, TypedExpr.LiteralKind.NULL, null, Type.NULL, SPAN, null);
        TypedExpr.LocalDecl decl =
                new TypedExpr.LocalDecl(
                        12,
                        localId,
                        "bad",
                        LoweringTargets.DefKind.LEXICAL,
                        -1,
                        0,
                        badNullableList,
                        Capability.CONST_SHARED,
                        false,
                        false,
                        false,
                        nullLit,
                        SPAN,
                        badNullableList,
                        SPAN,
                        null);
        IllegalStateException unionEx =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                CapabilityVerifier.verify(
                                        IMMUTABLE,
                                        Map.of(
                                                11,
                                                Capability.CONST_SHARED,
                                                12,
                                                Capability.CONST_SHARED),
                                        treeOf(
                                                List.of(),
                                                List.of(),
                                                List.of(decl),
                                                Map.of(
                                                        localId,
                                                        infoFor(
                                                                localId,
                                                                badNullableList,
                                                                badNullableList)))));
        assertTrue(
                unionEx.getMessage().contains("illegal type-argument capability const borrowed"));

        // Stored array with UNIQUE element capability on a non-const-borrowed parameter.
        Type badArr = new Type.Array(box, Capability.MUT_UNIQUE);
        TypedParam p =
                new TypedParam(
                        0,
                        bid(3, "arr"),
                        "arr",
                        badArr,
                        badArr,
                        false,
                        false,
                        false,
                        -1,
                        false,
                        false,
                        false,
                        Capability.CONST_SHARED,
                        false,
                        null,
                        0,
                        null,
                        null,
                        SPAN,
                        null);
        Type.Function fnSig =
                new Type.Function(
                        List.of(),
                        List.of(
                                new Type.Parameter(
                                        "arr",
                                        badArr,
                                        false,
                                        false,
                                        false,
                                        Capability.CONST_SHARED)),
                        Type.INT,
                        Capability.CONST_SHARED,
                        EffectSet.EMPTY,
                        Set.of(),
                        Set.of());
        TypedExpr.Literal body = intLit(13, 0);
        TypedCallable fn = fnCallable(1, "f", fnSig, Type.INT, List.of(p), body);
        IllegalStateException arrEx =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                CapabilityVerifier.verify(
                                        IMMUTABLE,
                                        Map.of(13, Capability.CONST_SHARED),
                                        treeOf(List.of(), List.of(fn), List.of(), Map.of())));
        assertTrue(arrEx.getMessage().contains("illegal element capability mut unique"));
    }

    // ---------------------------------------------------------------- Sink transfer violations

    @Test
    void rejectsInvalidLocalDeclAndAssignAndOuterVarTransfers() {
        TypeDescriptor td = boxDescriptor();
        Type.Instance box = boxType(td);
        BindingId srcId = bid(1, "src");
        BindingId dstId = bid(2, "dst");

        TypedExpr.VarRef srcRef = varRef(20, srcId, box);
        TypedExpr.LocalDecl badDecl =
                new TypedExpr.LocalDecl(
                        21,
                        dstId,
                        "dst",
                        LoweringTargets.DefKind.LEXICAL,
                        -1,
                        0,
                        box,
                        Capability.CONST_SHARED,
                        true,
                        false,
                        false,
                        srcRef,
                        SPAN,
                        box,
                        SPAN,
                        null);
        // MUT_SHARED -> CONST_SHARED on LocalDecl must fail.
        IllegalStateException declEx =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                CapabilityVerifier.verify(
                                        IMMUTABLE,
                                        Map.of(
                                                20,
                                                Capability.MUT_SHARED,
                                                21,
                                                Capability.CONST_SHARED),
                                        treeOf(
                                                List.of(),
                                                List.of(),
                                                List.of(badDecl),
                                                Map.of(dstId, infoFor(dstId, box, box)))));
        assertTrue(
                declEx.getMessage()
                        .contains("Invalid capability transfer mut shared -> const shared"));

        // Named MUT_UNIQUE -> CONST_SHARED on Assign without freeze(move(...)) must fail.
        TypedExpr.Assign badAssign =
                new TypedExpr.Assign(22, dstId, "dst", null, null, srcRef, SPAN, box, SPAN, null);
        TypedProgramTree assignTree =
                treeOf(
                        List.of(),
                        List.of(),
                        List.of(badAssign),
                        Map.of(dstId, infoFor(dstId, box, box)));
        assignTree.setSessionBindingCapabilities(Map.of(dstId, Capability.CONST_SHARED));
        IllegalStateException assignEx =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                CapabilityVerifier.verify(
                                        IMMUTABLE,
                                        Map.of(
                                                20,
                                                Capability.MUT_UNIQUE,
                                                22,
                                                Capability.MUT_UNIQUE),
                                        assignTree));
        assertTrue(
                assignEx.getMessage()
                        .contains("Invalid capability transfer mut unique -> const shared"));

        // Valid transfer CONST_SHARED -> CONST_SHARED passes.
        CapabilityVerifier.verify(
                IMMUTABLE,
                Map.of(20, Capability.CONST_SHARED, 22, Capability.CONST_SHARED),
                assignTree);
    }

    @Test
    void rejectsInvalidFieldWriteAndFieldRead() {
        TypeDescriptor td = boxDescriptor();
        Type.Instance box = boxType(td);
        BindingId bId = bid(1, "b");
        BindingId valId = bid(2, "val");

        TypedExpr.VarRef recv = varRef(30, bId, box);
        TypedExpr.VarRef val = varRef(31, valId, box);
        TypedExpr.FieldWrite fw =
                new TypedExpr.FieldWrite(
                        32, recv, false, 1, 0, "v", null, null, val, SPAN, SPAN, box, SPAN, null);

        // Non-mut receiver on FieldWrite must fail.
        IllegalStateException nonMutEx =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                CapabilityVerifier.verify(
                                        IMMUTABLE,
                                        Map.of(
                                                30, Capability.CONST_BORROWED,
                                                31, Capability.CONST_SHARED,
                                                32, Capability.CONST_SHARED),
                                        treeOf(List.of(), List.of(), List.of(fw), Map.of())));
        assertTrue(nonMutEx.getMessage().contains("through non-mut receiver"));

        // Invalid transfer MUT_SHARED -> CONST_SHARED field .v must fail.
        IllegalStateException badFieldTransfer =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                CapabilityVerifier.verify(
                                        IMMUTABLE,
                                        Map.of(
                                                30, Capability.MUT_SHARED,
                                                31, Capability.MUT_SHARED,
                                                32, Capability.MUT_SHARED),
                                        treeOf(List.of(), List.of(), List.of(fw), Map.of())));
        assertTrue(
                badFieldTransfer
                        .getMessage()
                        .contains("Invalid capability transfer mut shared -> const shared"));

        // FieldRead through const receiver producing mut must fail.
        TypedExpr.FieldRead fr =
                new TypedExpr.FieldRead(
                        33, recv, false, "m", td, 1, 1, false, false, false, true, false, SPAN, box,
                        SPAN, null);
        IllegalStateException constToMut =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                CapabilityVerifier.verify(
                                        IMMUTABLE,
                                        Map.of(
                                                30,
                                                Capability.CONST_BORROWED,
                                                33,
                                                Capability.MUT_SHARED),
                                        treeOf(List.of(), List.of(), List.of(fr), Map.of())));
        assertTrue(
                constToMut
                        .getMessage()
                        .contains("through const borrowed receiver produced mut shared"));

        // FieldRead through deeply immutable CONST_SHARED producing non-frozen CONST_BORROWED must
        // fail.
        IllegalStateException frozenToBorrowed =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                CapabilityVerifier.verify(
                                        IMMUTABLE,
                                        Map.of(
                                                30, Capability.CONST_SHARED,
                                                33, Capability.CONST_BORROWED),
                                        treeOf(List.of(), List.of(), List.of(fr), Map.of())));
        assertTrue(
                frozenToBorrowed
                        .getMessage()
                        .contains(
                                "through deeply immutable const shared receiver produced non-frozen"));
    }

    @Test
    void rejectsInvalidReturnAndBreakDominance() {
        TypeDescriptor td = boxDescriptor();
        Type.Instance box = boxType(td);
        BindingId bId = bid(1, "b");
        TypedExpr.VarRef bRef = varRef(40, bId, box);
        TypedExpr.Return ret = new TypedExpr.Return(41, 1, bRef, Type.NOTHING, SPAN, null);

        Type.Function fnSig =
                new Type.Function(
                        List.of(),
                        List.of(),
                        box,
                        Capability.CONST_SHARED,
                        EffectSet.EMPTY,
                        Set.of(),
                        Set.of());
        TypedCallable fn = fnCallable(1, "leak", fnSig, box, List.of(), ret);
        IllegalStateException retEx =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                CapabilityVerifier.verify(
                                        IMMUTABLE,
                                        Map.of(
                                                40,
                                                Capability.CONST_BORROWED,
                                                41,
                                                Capability.CONST_SHARED),
                                        treeOf(List.of(), List.of(fn), List.of(), Map.of())));
        assertTrue(
                retEx.getMessage()
                        .contains("Invalid capability transfer const borrowed -> const shared"));

        // While loop with CONST_SHARED cap whose Break yields MUT_SHARED must fail.
        LoopId loopId = new LoopId(1);
        TypedExpr.Literal cond =
                new TypedExpr.Literal(42, TypedExpr.LiteralKind.BOOL, true, Type.BOOL, SPAN, null);
        TypedExpr.Break brk = new TypedExpr.Break(43, loopId, bRef, Type.NOTHING, SPAN, null);
        TypedExpr.While loop = new TypedExpr.While(44, loopId, cond, brk, false, box, SPAN, null);
        IllegalStateException brkEx =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                CapabilityVerifier.verify(
                                        IMMUTABLE,
                                        Map.of(
                                                40, Capability.MUT_SHARED,
                                                42, Capability.CONST_SHARED,
                                                43, Capability.CONST_SHARED,
                                                44, Capability.CONST_SHARED),
                                        treeOf(List.of(), List.of(), List.of(loop), Map.of())));
        assertTrue(
                brkEx.getMessage().contains("does not dominate break value capability mut shared"));
    }

    @Test
    void rejectsMutableCatchBindingAndMutableConstSeqRest() {
        TypeDescriptor td = boxDescriptor();
        Type.Instance box = boxType(td);

        // Try/catch binding resolved to MUT_SHARED must fail.
        BindingId catchId = bid(1, "e");
        TypedExpr.VarRef catchRef = varRef(50, catchId, box);
        TypedExpr.TypedCatch tc =
                new TypedExpr.TypedCatch(1, catchId, "e", true, box, catchRef, SPAN, null);
        TypedExpr.Literal tryBody = intLit(51, 0);
        TypedExpr.Try tryExpr =
                new TypedExpr.Try(52, tryBody, List.of(tc), null, Type.ANY, SPAN, null);
        IllegalStateException catchEx =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                CapabilityVerifier.verify(
                                        IMMUTABLE,
                                        Map.of(
                                                50, Capability.MUT_SHARED,
                                                51, Capability.CONST_SHARED,
                                                52, Capability.CONST_SHARED),
                                        treeOf(
                                                List.of(),
                                                List.of(),
                                                List.of(tryExpr),
                                                Map.of(catchId, infoFor(catchId, box, box)))));
        assertTrue(
                catchEx.getMessage()
                        .contains("catch binding e resolved to mutable capability mut shared"));

        // Match SeqDestructure ...rest on CONST_SHARED scrutinee resolved to MUT_SHARED must fail.
        BindingId scrutId = bid(2, "xs");
        BindingId restId = bid(3, "rest");
        Type listOfBox =
                new Type.JavaInstance(List.class, List.of(box), List.of(Capability.MUT_SHARED));
        TypedExpr.VarRef scrutRef = varRef(60, scrutId, listOfBox);
        TypedExpr.VarRef restRef = varRef(61, restId, listOfBox);
        TypedPattern.SeqDestructure pat =
                new TypedPattern.SeqDestructure(
                        1, false, null, listOfBox, null, box, null, List.of(), true, restId, SPAN,
                        null);
        TypedExpr.TypedMatchArm arm =
                new TypedExpr.TypedMatchArm(pat, List.of(restId), null, restRef, SPAN, null);
        TypedExpr.Match matchExpr =
                new TypedExpr.Match(62, scrutRef, List.of(arm), null, true, listOfBox, SPAN, null);
        Map<Integer, Capability> caps = new HashMap<>();
        caps.put(60, Capability.CONST_SHARED);
        caps.put(61, Capability.MUT_SHARED);
        caps.put(62, Capability.CONST_SHARED);
        IllegalStateException restEx =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                CapabilityVerifier.verify(
                                        IMMUTABLE,
                                        caps,
                                        treeOf(
                                                List.of(),
                                                List.of(),
                                                List.of(matchExpr),
                                                Map.of())));
        assertTrue(
                restEx.getMessage()
                        .contains(
                                "const sequence ...rest binding rest resolved to mutable capability mut shared"));
    }
}
