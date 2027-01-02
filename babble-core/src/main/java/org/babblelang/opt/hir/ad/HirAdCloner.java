package org.babblelang.opt.hir.ad;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.AnnotationOp;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFieldTarget;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirVar;
import org.babblelang.opt.HirRewriter;
import org.babblelang.opt.hir.ad.HirAdModuleImporter.ImportedModule;
import org.babblelang.opt.hir.ad.HirAdModuleImporter.NotImportable;

/**
 * Copies code with fresh variables. When the code comes from another module, the functions it uses
 * are copied too and its constants are written in place ({@code BIP107}).
 */
class HirAdCloner {
    final HirAdContext ctx;
    final int ownerId;
    final Map<Integer, HirVar> vars;
    private final ImportedModule ext;

    /** {@code ext} is the module that the code comes from, or null for the one being compiled. */
    HirAdCloner(HirAdContext ctx, ImportedModule ext, int ownerId, Map<Integer, HirVar> vars) {
        this.ctx = ctx;
        this.ext = ext;
        this.ownerId = ownerId;
        this.vars = new HashMap<>(vars);
    }

    /**
     * Copies {@code src} as function {@code newId}. {@code outer} maps the variables of the
     * functions around it. A captured variable that it does not map stays the same.
     */
    static HirFunction cloneFunction(
            HirAdContext ctx,
            ImportedModule ext,
            HirFunction src,
            String name,
            int newId,
            Map<Integer, HirVar> outer) {
        HirAdCloner c = new HirAdCloner(ctx, ext, newId, outer);
        List<HirVar> captured = new ArrayList<>(src.capturedVars().size());
        for (HirVar cap : src.capturedVars()) {
            c.vars.putIfAbsent(cap.id(), cap);
            captured.add(c.vars.get(cap.id()));
        }
        List<HirParam> params = new ArrayList<>(src.params().size());
        for (HirParam p : src.params()) {
            params.add(
                    new HirParam(
                            p.name(),
                            c.var(p.var()),
                            p.kind(),
                            p.wideningRank(),
                            p.checkedType(),
                            p.memberIndex(),
                            c.expr(p.defaultValue()),
                            p.samTarget(),
                            p.ownership(),
                            p.mutable(),
                            p.line(),
                            p.nominalDescriptor()));
        }
        HirFunction cloned =
                new HirFunction(
                        newId,
                        name,
                        "fn$" + newId + "$" + HirAdContext.sanitizeIdent(name),
                        -1,
                        null,
                        false,
                        new String[0],
                        c.vars(src.declaredVars()),
                        captured,
                        params,
                        src.requiredParams(),
                        src.keywordOnlyStart(),
                        src.restIndex(),
                        src.packRestIndex(),
                        src.returnKind(),
                        src.bodyWideningRank(),
                        src.effects(),
                        HirRewriter.rewriteList(src.body(), c::expr),
                        src.line(),
                        ext != null ? ext.module().sourceName() : src.sourceModule(),
                        src.returnNominalDescriptor(),
                        false,
                        -1,
                        null,
                        false,
                        src.returnFlagSet());
        ctx.functions.put(newId, cloned);
        return cloned;
    }

    final HirVar var(HirVar v) {
        return v == null ? null : vars.computeIfAbsent(v.id(), _ -> freshVar(v));
    }

    HirVar freshVar(HirVar v) {
        return v.withIdAndOwner(ctx.nextVarId++, ownerId);
    }

    private List<HirVar> vars(List<HirVar> list) {
        List<HirVar> out = new ArrayList<>(list.size());
        for (HirVar v : list) {
            out.add(var(v));
        }
        return out;
    }

    HirExpr expr(HirExpr e) {
        if (e == null) {
            return null;
        }
        if (e instanceof HirExpr.SelfTailCall tail) {
            // No jump: the copy can have other parameters than the function
            int id = ext == null ? tail.functionId() : importedId(tail.functionId());
            ExprMeta meta = ExprMeta.of(tail.meta().line(), PrimitiveKind.NONE);
            List<HirExpr> args = tail.args().stream().map(HirCallArg::value).toList();
            HirExpr.Call call =
                    HirExpr.Call.directBabble(
                            new HirExpr.FunctionRef(id, meta),
                            id,
                            args,
                            tail.binding(),
                            tail.meta());
            return ext == null
                    ? expr(call)
                    : call.withArgExprs(HirRewriter.rewriteList(args, this::expr));
        }
        if (ext == null) {
            return e instanceof HirExpr.FunctionRef fr
                    ? closureHere(fr)
                    : withFreshVars(e).mapChildren(this::expr);
        }
        HirExpr local = localReference(e);
        return local != null ? local : withFreshVars(withClassNames(e)).mapChildren(this::expr);
    }

    /** A closure over variables that have been renamed is copied too. */
    private HirExpr closureHere(HirExpr.FunctionRef fr) {
        HirFunction fn = ctx.functions.get(fr.functionId());
        for (HirVar cap : fn.capturedVars()) {
            if (!cap.equals(vars.getOrDefault(cap.id(), cap))) {
                int id = ctx.nextOwnerId++;
                cloneFunction(ctx, null, fn, fn.name(), id, vars);
                return new HirExpr.FunctionRef(id, fr.meta());
            }
        }
        return fr;
    }

    /** Renames the variables that {@code e} itself names, and not those of its children. */
    private HirExpr withFreshVars(HirExpr e) {
        return switch (e) {
            case HirExpr.VarRead r -> new HirExpr.VarRead(var(r.var()), r.meta());
            case HirExpr.Def d ->
                    new HirExpr.Def(d.name(), d.target(), var(d.var()), d.value(), d.meta());
            case HirExpr.VarAssign a ->
                    new HirExpr.VarAssign(
                            var(a.var()),
                            a.operator(),
                            a.value(),
                            a.targetText(),
                            a.valueText(),
                            a.meta());
            case HirExpr.Block b ->
                    new HirExpr.Block(
                            b.statements(),
                            b.opensNamespaceScope(),
                            b.declaredNames(),
                            vars(b.declaredVars()),
                            b.innerWideningRank(),
                            b.meta());
            case HirExpr.For f ->
                    new HirExpr.For(
                            f.iterable(),
                            f.target(),
                            var(f.loopVar()),
                            vars(f.bodyDeclaredVars()),
                            f.body(),
                            f.bodyWideningRank(),
                            f.elemSamTarget(),
                            f.countedRange(),
                            f.meta());
            case HirExpr.Try t -> {
                List<HirExpr.HirCatch> catches = new ArrayList<>(t.catches().size());
                for (HirExpr.HirCatch c : t.catches()) {
                    catches.add(
                            new HirExpr.HirCatch(
                                    var(c.var()),
                                    c.target(),
                                    c.body(),
                                    vars(c.declaredVars()),
                                    c.opensNamespaceScope(),
                                    c.declaredNames(),
                                    c.wideningRank(),
                                    c.line()));
                }
                yield new HirExpr.Try(
                        t.tryBody(),
                        vars(t.tryDeclaredVars()),
                        t.tryOpensNamespaceScope(),
                        t.tryDeclaredNames(),
                        t.tryWideningRank(),
                        catches,
                        t.finallyBody(),
                        vars(t.finallyDeclaredVars()),
                        t.finallyOpensNamespaceScope(),
                        t.finallyDeclaredNames(),
                        t.finallyNothrow(),
                        t.hasFinally(),
                        t.meta());
            }
            case HirExpr.Match m -> {
                HirVar scrutinee = var(m.scrutineeVar());
                List<HirExpr.MatchArm> arms = new ArrayList<>(m.arms().size());
                for (HirExpr.MatchArm arm : m.arms()) {
                    arms.add(
                            new HirExpr.MatchArm(
                                    pattern(arm.pattern()),
                                    vars(arm.boundVars()),
                                    arm.guard(),
                                    arm.body(),
                                    arm.bodyWideningRank(),
                                    arm.line()));
                }
                HirExpr.MatchElse other = m.elseArm();
                if (other != null) {
                    other =
                            new HirExpr.MatchElse(
                                    var(other.var()),
                                    other.body(),
                                    other.bodyWideningRank(),
                                    other.line());
                }
                yield new HirExpr.Match(
                        m.scrutinee(), scrutinee, arms, other, m.exhaustive(), m.meta());
            }
            case HirExpr.Annotation a when a.op() instanceof AnnotationOp.Move mv ->
                    HirExpr.Annotation.move(var(mv.var()), a.operand(), a.meta());
            default -> e;
        };
    }

    private List<HirPattern> patterns(List<HirPattern> list) {
        List<HirPattern> out = new ArrayList<>(list.size());
        for (HirPattern p : list) {
            out.add(pattern(p));
        }
        return out;
    }

    private HirPattern pattern(HirPattern p) {
        return switch (p) {
            case HirPattern.Bind b ->
                    new HirPattern.Bind(
                            var(b.var()), b.inner() != null ? pattern(b.inner()) : null, b.line());
            case HirPattern.Or o -> new HirPattern.Or(patterns(o.alternatives()), o.line());
            case HirPattern.RecordDestructure rd -> {
                HirClass cls = ext != null ? ext.module().clazz(rd.babbleClassId()) : null;
                yield new HirPattern.RecordDestructure(
                        rd.typeTest(),
                        rd.isJavaRecord(),
                        ext != null ? -1 : rd.babbleClassId(),
                        rd.babbleTypeId(),
                        cls != null ? cls.jvmName() : rd.babbleJvmName(),
                        rd.javaRecordClass(),
                        rd.fieldNames(),
                        rd.babbleMemberIndices(),
                        rd.fieldKinds(),
                        rd.javaAccessors(),
                        patterns(rd.fieldPatterns()),
                        rd.line(),
                        rd.fieldNominalDescriptors());
            }
            case HirPattern.SequenceDestructure sd ->
                    new HirPattern.SequenceDestructure(
                            sd.typeTest(),
                            sd.isArray(),
                            sd.isTuple(),
                            sd.arrayClass(),
                            sd.elemKind(),
                            sd.elemKinds(),
                            patterns(sd.elemPatterns()),
                            sd.hasRest(),
                            var(sd.restVar()),
                            sd.line());
            default -> p;
        };
    }

    /**
     * What stands here for a use of a function or a constant of module {@code ext}, or null when
     * {@code e} is no such use.
     */
    private HirExpr localReference(HirExpr e) {
        return switch (e) {
            case HirExpr.OverloadSelect os -> {
                HirExpr inner = HirRewriter.unwrapTransparent(os.set());
                if (inner instanceof HirExpr.NameRead nr) {
                    String resolved = ext.resolve(nr.name());
                    HirFieldTarget.ModuleExport reexport = ext.reexports().get(resolved);
                    if (reexport != null) {
                        yield importedOverloadRef(os, reexport.target());
                    }
                    yield functionRef(ext.functionId(resolved, os.index()), os.meta());
                }
                if (inner instanceof HirExpr.FieldGet fg
                        && fg.target() instanceof HirFieldTarget.ModuleExport me) {
                    yield importedOverloadRef(os, me.target());
                }
                yield null;
            }
            case HirExpr.NameRead nr -> {
                if ("java".equals(nr.name()) || "javax".equals(nr.name())) {
                    yield nr;
                }
                if (ext.isImport(nr.name())) {
                    // The receiver of an operation that does not read it
                    yield HirAdContext.constNull(nr.meta().line());
                }
                HirExpr constant = ext.constant(nr.name());
                if (constant != null) {
                    yield expr(constant);
                }
                HirFieldTarget.ModuleExport reexport = ext.reexports().get(ext.resolve(nr.name()));
                if (reexport != null) {
                    yield moduleExport(
                            HirExpr.FieldGet.moduleExport(
                                    HirAdContext.constNull(nr.meta().line()),
                                    reexport.target(),
                                    nr.meta()),
                            reexport.target());
                }
                yield functionRef(ext.functionId(nr.name(), -1), nr.meta());
            }
            case HirExpr.FieldGet fg when fg.target() instanceof HirFieldTarget.ModuleExport me ->
                    moduleExport(fg, me.target());
            case HirExpr.FunctionRef fr -> functionRef(fr.functionId(), fr.meta());
            case HirExpr.Call c when c.target() instanceof HirCallTarget.DirectBabble db -> {
                List<HirExpr> args = HirRewriter.rewriteList(c.argExprs(), this::expr);
                var target = db.externalTarget();
                int id;
                if (target == null) {
                    id = importedId(db.targetFunctionId());
                } else {
                    HirFunction imported =
                            HirAdModuleImporter.importCrossModuleFunction(
                                    ctx,
                                    target.moduleKey(),
                                    target.moduleName(),
                                    target.exportName(),
                                    target.overloadAltIndex());
                    if (imported == null) {
                        HirExpr callee =
                                target.captureFreeStatic()
                                        ? HirAdContext.constNull(c.meta().line())
                                        : expr(c.receiver());
                        yield c.withReceiverAndArgExprs(callee, args);
                    }
                    id = imported.id();
                }
                ExprMeta meta = ExprMeta.of(c.meta().line(), PrimitiveKind.NONE);
                yield HirExpr.Call.directBabble(
                        new HirExpr.FunctionRef(id, meta), id, args, db.binding(), c.meta());
            }
            default -> null;
        };
    }

    /**
     * What module {@code ext} reads from a module it imports: a copy of the function or constant,
     * or a member of a standard library module, which can be imported here too.
     */
    private HirExpr moduleExport(HirExpr.FieldGet fg, LoweringTargets.ModuleExportTarget target) {
        HirFunction imported =
                HirAdModuleImporter.importCrossModuleFunction(
                        ctx, target.moduleKey(), target.moduleName(), target.name(), -1);
        if (imported != null) {
            return new HirExpr.FunctionRef(imported.id(), fg.meta());
        }
        HirModule source = ctx.importedRawHirs.get(target.moduleKey());
        if (source != null) {
            ImportedModule owner = ImportedModule.of(source);
            HirExpr constant = owner.constant(target.name());
            if (constant != null) {
                return new HirAdCloner(ctx, owner, ownerId, Map.of()).expr(constant);
            }
        }
        if (!target.moduleName().startsWith("std/")) {
            throw new NotImportable();
        }
        HirExpr module = HirAdContext.importStd(target.moduleName(), fg.meta().line());
        return HirExpr.FieldGet.moduleExport(module, target, fg.meta());
    }

    /** Names a class of module {@code ext} by its JVM name, because its number differs here. */
    private HirExpr withClassNames(HirExpr e) {
        return switch (e) {
            case HirExpr.FieldGet fg
                    when fg.target() instanceof HirFieldTarget.ThisField tf && tf.classId() >= 0 ->
                    HirExpr.FieldGet.thisField(
                            fg.receiver(),
                            tf.receiverText(),
                            -1,
                            ext.module().clazz(tf.classId()).jvmName(),
                            tf.memberIndex(),
                            tf.memberName(),
                            tf.fieldKind(),
                            tf.immutableField(),
                            true,
                            fg.meta(),
                            tf.fieldNominalDescriptor());
            case HirExpr.DirectNew dn when dn.classId() >= 0 ->
                    new HirExpr.DirectNew(
                            -1,
                            dn.classTypeId(),
                            ext.module().clazz(dn.classId()).jvmName(),
                            dn.ctorIndex(),
                            dn.plainRecord(),
                            HirAdContext.constNull(dn.meta().line()),
                            false,
                            dn.paramKinds(),
                            dn.optionalParamBits(),
                            dn.args(),
                            dn.binding(),
                            dn.meta(),
                            dn.paramNominalDescriptors(),
                            dn.valueType(),
                            dn.directJvmInit(),
                            dn.singletonBabbleClass());
            default -> e;
        };
    }

    private int importedId(Integer id) {
        if (id == null) {
            throw new NotImportable();
        }
        return HirAdModuleImporter.importFunction(ctx, ext, id, vars);
    }

    private HirExpr importedOverloadRef(
            HirExpr.OverloadSelect os, LoweringTargets.ModuleExportTarget target) {
        ExprMeta meta = os.meta();
        HirFunction imported =
                HirAdModuleImporter.importCrossModuleFunction(
                        ctx, target.moduleKey(), target.moduleName(), target.name(), os.index());
        if (imported != null) {
            return new HirExpr.FunctionRef(imported.id(), meta);
        }
        if (target.moduleName().startsWith("std/")) {
            HirExpr module = HirAdContext.importStd(target.moduleName(), meta.line());
            return new HirExpr.OverloadSelect(
                    HirExpr.FieldGet.moduleExport(module, target, meta),
                    os.index(),
                    os.signatureKey(),
                    os.exactSet(),
                    meta);
        }
        throw new NotImportable();
    }

    private HirExpr functionRef(Integer id, ExprMeta meta) {
        return new HirExpr.FunctionRef(importedId(id), meta);
    }
}
