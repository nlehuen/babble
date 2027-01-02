package org.babblelang.analysis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.AutogradPlan;
import org.babblelang.analysis.model.AutogradPlan.Kind;
import org.babblelang.analysis.model.AutogradPlan.ParamTreeNode;
import org.babblelang.analysis.model.BoundedScalarType;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.ModuleDescriptor;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.TypeDisplay;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstType;
import org.babblelang.effects.Effect;

/**
 * Call-site typing, parameter-tree validation ({@code E0246}), purity verification ({@code E0247}),
 * and {@link AutogradPlan} emission for {@code std/autograd} ({@code BIP107}).
 */
final class AutogradTyping {

    /** The type of an argument of {@code std/autograd}. */
    private enum Arg {
        /** A function of the primal tree. */
        FUNCTION,
        /** The tree that says what the other trees look like. */
        PRIMAL,
        /** Another tree of the same type. */
        TREE,
        NUMBER
    }

    private record Signature(Kind kind, Arg... args) {}

    private static final Map<String, Signature> FUNCTIONS =
            Map.ofEntries(
                    entry("grad", Kind.GRAD, Arg.FUNCTION, Arg.PRIMAL),
                    entry("valueAndGrad", Kind.VALUE_AND_GRAD, Arg.FUNCTION, Arg.PRIMAL),
                    entry("vjp", Kind.VJP, Arg.FUNCTION, Arg.PRIMAL),
                    entry("jvp", Kind.JVP, Arg.FUNCTION, Arg.PRIMAL, Arg.TREE),
                    entry("checkpoint", Kind.CHECKPOINT, Arg.FUNCTION, Arg.PRIMAL),
                    entry("checkGrad", Kind.CHECK_GRAD, Arg.FUNCTION, Arg.PRIMAL),
                    entry("stopGradient", Kind.STOP_GRADIENT, Arg.PRIMAL),
                    entry("customVjp", Kind.CUSTOM_VJP, Arg.PRIMAL, Arg.FUNCTION, Arg.FUNCTION),
                    entry("zerosLike", Kind.TREE_ZEROS_LIKE, Arg.PRIMAL),
                    entry("onesLike", Kind.TREE_ONES_LIKE, Arg.PRIMAL),
                    entry("sumSq", Kind.TREE_SUM_SQ, Arg.PRIMAL),
                    entry("add", Kind.TREE_ADD, Arg.PRIMAL, Arg.TREE),
                    entry("sub", Kind.TREE_SUB, Arg.PRIMAL, Arg.TREE),
                    entry("mul", Kind.TREE_MUL, Arg.PRIMAL, Arg.TREE),
                    entry("max", Kind.TREE_MAX, Arg.PRIMAL, Arg.TREE),
                    entry("scale", Kind.TREE_SCALE, Arg.PRIMAL, Arg.NUMBER),
                    entry("clamp", Kind.TREE_CLAMP, Arg.PRIMAL, Arg.NUMBER, Arg.NUMBER),
                    entry("axpby", Kind.TREE_AXPBY, Arg.PRIMAL, Arg.NUMBER, Arg.TREE, Arg.NUMBER),
                    entry("emaSq", Kind.TREE_EMA_SQ, Arg.PRIMAL, Arg.NUMBER, Arg.TREE),
                    entry(
                            "adamStep",
                            Kind.TREE_ADAM_STEP,
                            Arg.PRIMAL,
                            Arg.NUMBER,
                            Arg.TREE,
                            Arg.TREE,
                            Arg.NUMBER,
                            Arg.NUMBER,
                            Arg.NUMBER),
                    entry("mapLeaves", Kind.TREE_MAP_LEAVES, Arg.PRIMAL, Arg.FUNCTION),
                    entry("zipLeaves2", Kind.TREE_ZIP_LEAVES_2, zip(2)),
                    entry("zipLeaves3", Kind.TREE_ZIP_LEAVES_3, zip(3)),
                    entry("zipLeaves4", Kind.TREE_ZIP_LEAVES_4, zip(4)));

    /** The functions of {@code std/nn} over a tree, and the position of the tree. */
    private static final Map<String, Integer> NN_TREE_FUNCTIONS =
            Map.ofEntries(
                    Map.entry("globalNorm", 0),
                    Map.entry("clipByGlobalNorm", 0),
                    Map.entry("clipByValue", 0),
                    Map.entry("initSgd", 1),
                    Map.entry("sgdStep", 1),
                    Map.entry("initAdam", 1),
                    Map.entry("adamStep", 1),
                    Map.entry("initAdamW", 1),
                    Map.entry("adamWStep", 1),
                    Map.entry("initRmsprop", 1),
                    Map.entry("rmspropStep", 1));

    private static final List<String> CHECK_GRAD_OPTIONS = List.of("eps", "rtol", "atol");

    private static final Set<Type> FLOATS =
            Set.of(Type.FLOAT, Type.DOUBLE, Type.FLOAT16, Type.BFLOAT16);

    private static final Set<Type> PASSIVE_SCALARS =
            Set.of(Type.BYTE, Type.SHORT, Type.INT, Type.LONG, Type.BOOL, Type.CHAR, Type.STRING);

    private final TypeChecker checker;
    private final AstExpr.Call call;
    private final String name;
    private final Signature signature;
    private Type primal;
    private ParamTreeNode tree;
    private boolean ok = true;

    private AutogradTyping(
            TypeChecker checker, AstExpr.Call call, String name, Signature signature) {
        this.checker = checker;
        this.call = call;
        this.name = name;
        this.signature = signature;
    }

    private static Map.Entry<String, Signature> entry(String name, Kind kind, Arg... args) {
        return Map.entry(name, new Signature(kind, args));
    }

    private static Arg[] zip(int trees) {
        Arg[] out = new Arg[trees + 1];
        Arrays.fill(out, Arg.TREE);
        out[0] = Arg.PRIMAL;
        out[trees] = Arg.FUNCTION;
        return out;
    }

    /**
     * Validates {@code DifferentiableTree} constraints ({@code E0246}) on {@code std/nn} generic
     * parameter-tree functions and attaches a {@link Kind#SPECIALIZED_TREE_CALL} plan at concrete
     * call sites so {@code HirAdPass} specializes and unrolls them ahead of {@code PassManager}.
     */
    static Type validateAndRecordStdNnCall(
            TypeChecker checker, FunctionType fn, AstExpr.Call ctx, Type resultType) {
        String name = Type.isUnresolved(resultType) ? null : nnTreeFunction(checker, fn, ctx);
        if (name == null) {
            return resultType;
        }
        int treeParam = NN_TREE_FUNCTIONS.get(name);
        String treeLabel = treeParam == 0 ? "grads" : "params";
        AstExpr treeArg = null;
        for (int i = 0; i < ctx.args().size(); i++) {
            AstExpr.CallArg arg = ctx.args().get(i);
            if (arg.spread()) {
                checker.warn(
                        "Autograd type error: spread arguments are not supported in std/nn." + name,
                        arg);
                return Type.ERROR;
            }
            if (arg.label() != null ? arg.label().equals(treeLabel) : i == treeParam) {
                treeArg = arg.value();
            }
        }
        Type treeType = treeArg != null ? checker.walk.types.get(treeArg) : Type.ERROR;
        if (Type.isUnresolved(treeType)) {
            return resultType;
        }
        ParamTreeNode tree =
                buildParamTree(checker, treeType, true, isOptimizerModule(checker), treeArg);
        if (tree == null) {
            return Type.ERROR;
        }
        if (!isOptimizerModule(checker)) {
            checker.walk.autogradPlans.put(
                    ctx, new AutogradPlan(Kind.SPECIALIZED_TREE_CALL, tree, null));
        }
        return resultType;
    }

    private static String nnTreeFunction(TypeChecker checker, FunctionType fn, AstExpr.Call ctx) {
        AstExpr callee = ctx.callee();
        while (callee instanceof AstExpr.TypeApply ta) {
            callee = ta.target();
        }
        Set<String> names = NN_TREE_FUNCTIONS.keySet();
        String name = calledExport(checker, "std/nn", names, fn, callee);
        return name != null
                ? name
                : calledExport(checker, "std/internal/nn_optim", names, fn, callee);
    }

    /**
     * The functions over a tree of any type are those of this module: the calls of them say which
     * tree it is, so that they can be compiled for it.
     */
    private static boolean isOptimizerModule(TypeChecker checker) {
        String key = checker.pass.moduleKey;
        return key != null && key.startsWith("std-file:internal/nn_optim.ba@");
    }

    static Type tryCall(TypeChecker checker, Type callee, AstExpr.Call ctx, Type expected) {
        String name =
                calledExport(checker, "std/autograd", FUNCTIONS.keySet(), callee, ctx.callee());
        if (name == null) {
            return null;
        }
        return new AutogradTyping(checker, ctx, name, FUNCTIONS.get(name)).type(expected);
    }

    /** Which of {@code names} of a standard module is called, directly or through an alias. */
    private static String calledExport(
            TypeChecker checker,
            String modulePath,
            Set<String> names,
            Type callee,
            AstExpr calleeExpr) {
        if (calleeExpr instanceof AstExpr.Select sel
                && checker.walk.types.get(sel.target()) instanceof Type.Module mod) {
            return modulePath.equals(mod.module().name()) && names.contains(sel.member())
                    ? sel.member()
                    : null;
        }
        for (ModuleInterface imported : checker.pass.analysis.importedModules()) {
            ModuleDescriptor desc = imported.descriptor();
            if (modulePath.equals(desc.name())) {
                for (String name : names) {
                    if (desc.exports().contains(name) && desc.exportedType(name) == callee) {
                        return name;
                    }
                }
            }
        }
        return null;
    }

    private Type type(Type expected) {
        List<AstExpr.CallArg> args = call.args();
        for (AstExpr.CallArg a : args) {
            if (a.spread()) {
                return fail(
                        "Autograd type error: spread arguments are not supported in std/autograd."
                                + name,
                        call);
            }
        }
        boolean gradient = signature.kind() == Kind.GRAD || signature.kind() == Kind.VALUE_AND_GRAD;
        if (gradient && args.size() == 1) {
            return typeGradientFunction(expected);
        }
        int options = signature.kind() == Kind.CHECK_GRAD ? CHECK_GRAD_OPTIONS.size() : 0;
        int arity = signature.args().length;
        for (int i = 0; i < args.size(); i++) {
            AstExpr.CallArg a = args.get(i);
            if (a.label() != null
                    && (i < arity || !CHECK_GRAD_OPTIONS.subList(0, options).contains(a.label()))) {
                return fail("Unknown named parameter '" + a.label() + "' in " + name, a);
            }
        }
        if (args.size() < arity || args.size() > arity + options) {
            return fail(
                    "Wrong number of parameters for "
                            + name
                            + ": expected "
                            + (options > 0 ? arity + " to " + (arity + options) : arity)
                            + ", got "
                            + args.size(),
                    call);
        }
        for (AstExpr.CallArg a : args.subList(arity, args.size())) {
            checker.check(a.value(), Type.DOUBLE);
        }
        List<Arg> expectedArgs = List.of(signature.args());
        int primalIndex = expectedArgs.indexOf(Arg.PRIMAL);
        AstExpr primalArg = args.get(primalIndex).value();
        if (signature.kind() == Kind.STOP_GRADIENT && expected != null) {
            checker.walk.literalContexts.putIfAbsent(primalArg, expected);
        }
        primal = checker.synth(primalArg);
        if (Type.isUnresolved(primal)) {
            synthAll();
            return primal;
        }
        boolean passiveAllowed =
                signature.kind() == Kind.STOP_GRADIENT || signature.kind() == Kind.CHECKPOINT;
        boolean generic = signature.kind() == Kind.STOP_GRADIENT || isOptimizerModule(checker);
        tree = buildParamTree(checker, primal, !passiveAllowed, generic, primalArg);
        ok = tree != null;
        for (int i = 0; i < arity; i++) {
            switch (signature.args()[i]) {
                case NUMBER -> checker.check(args.get(i).value(), Type.DOUBLE);
                case TREE -> ok &= checkMatchingTreeArg(args.get(i).value());
                default -> {}
            }
        }
        if (!ok) {
            synthAll();
            return Type.ERROR;
        }
        return switch (signature.kind()) {
            case CUSTOM_VJP -> typeCustomVjp();
            case TREE_MAP_LEAVES, TREE_ZIP_LEAVES_2, TREE_ZIP_LEAVES_3, TREE_ZIP_LEAVES_4 ->
                    typeLeafFunction();
            case TREE_SUM_SQ -> plan(Kind.TREE_SUM_SQ, null, Type.DOUBLE);
            default -> signature.args()[0] == Arg.FUNCTION ? typeTransform() : simplePlan();
        };
    }

    private Type plan(Kind kind, ParamTreeNode output, Type result) {
        checker.walk.autogradPlans.put(call, new AutogradPlan(kind, tree, output));
        return result;
    }

    /** The plan of an operation that gives a tree like the primal one. */
    private Type simplePlan() {
        return plan(signature.kind(), tree, primal);
    }

    /** {@code grad(f)} and {@code valueAndGrad(f)}. */
    private Type typeGradientFunction(Type expected) {
        AstExpr fnArg = call.args().get(0).value();
        List<Type> hint =
                expected instanceof FunctionType want && want.parameters().size() == 1
                        ? List.of(want.parameters().get(0).type())
                        : List.of();
        FunctionType fn = typeCallback(fnArg, hint);
        if (fn == null) {
            return Type.ERROR;
        }
        if (fn.parameters().size() != 1) {
            return fail(
                    "Autograd type error: "
                            + name
                            + " expects a single-parameter function, got "
                            + fn.parameters().size()
                            + " parameter(s)",
                    fnArg);
        }
        primal = fn.parameters().get(0).type();
        tree = buildParamTree(checker, primal, true, false, fnArg);
        ParamTreeNode loss = checkScalarLossType(checker, fn.result(), fnArg);
        if (tree == null || loss == null) {
            return Type.ERROR;
        }
        return signature.kind() == Kind.GRAD
                ? plan(Kind.GRAD_HOF, loss, functionType("x", primal, primal, true))
                : plan(
                        Kind.VALUE_AND_GRAD_HOF,
                        loss,
                        functionType("x", primal, TupleType.of(fn.result(), primal), false));
    }

    private static FunctionType functionType(
            String param, Type domain, Type result, boolean unique) {
        return new FunctionType(
                List.of(),
                List.of(
                        new CallableParam(
                                param, domain, false, false, false, Capability.CONST_BORROWED)),
                result,
                unique ? Capability.CONST_UNIQUE : Capability.CONST_SHARED,
                EffectSet.ofInferred(
                        EnumSet.of(
                                Effect.PURE,
                                Effect.HERMETIC,
                                Effect.DETERMINISTIC,
                                Effect.THREADSAFE),
                        false,
                        true,
                        unique,
                        true),
                Set.of(),
                Set.of());
    }

    /** The functions that take a function and its argument. */
    private Type typeTransform() {
        AstExpr fnArg = call.args().get(0).value();
        FunctionType fn = typeCallback(fnArg, List.of(primal));
        if (fn == null || !checkCallbackDomain(fn, List.of(primal), fnArg)) {
            return Type.ERROR;
        }
        Type out = fn.result();
        Kind kind = signature.kind();
        ParamTreeNode outTree =
                switch (kind) {
                    case VJP, JVP -> buildParamTree(checker, out, true, false, fnArg);
                    case CHECKPOINT -> buildParamTree(checker, out, false, false, fnArg);
                    default -> checkScalarLossType(checker, out, fnArg);
                };
        if (outTree == null) {
            return Type.ERROR;
        }
        Type result =
                switch (kind) {
                    case GRAD -> primal;
                    case VALUE_AND_GRAD -> TupleType.of(out, primal);
                    case VJP -> TupleType.of(out, functionType("dy", out, primal, true));
                    case JVP -> TupleType.of(out, out);
                    case CHECKPOINT -> out;
                    default -> Type.BOOL;
                };
        return plan(kind, outTree, result);
    }

    private Type typeCustomVjp() {
        AstExpr fwdArg = call.args().get(1).value();
        AstExpr bwdArg = call.args().get(2).value();
        FunctionType fwd = typeCallback(fwdArg, List.of(primal));
        if (fwd == null || !checkCallbackDomain(fwd, List.of(primal), fwdArg)) {
            checker.synth(bwdArg);
            return Type.ERROR;
        }
        if (!(fwd.result() instanceof TupleType pair) || pair.size() != 2) {
            return fail(
                    "Autograd type error: customVjp forward function must return a 2-element"
                            + " tuple(output, residuals), got "
                            + TypeDisplay.display(fwd.result()),
                    fwdArg);
        }
        Type out = pair.elements().get(0).type();
        Type residual = pair.elements().get(1).type();
        ParamTreeNode outTree = buildParamTree(checker, out, true, false, fwdArg);
        FunctionType bwd = typeCallback(bwdArg, List.of(residual, out));
        if (outTree == null
                || bwd == null
                || !checkCallbackDomain(bwd, List.of(residual, out), bwdArg)) {
            return Type.ERROR;
        }
        if (!checker.algebra.borrowAssignable(bwd.result(), primal)) {
            return fail(
                    "Autograd type error: customVjp backward return type "
                            + TypeDisplay.display(bwd.result())
                            + " does not match primal input type "
                            + TypeDisplay.display(primal),
                    bwdArg);
        }
        return plan(Kind.CUSTOM_VJP, outTree, out);
    }

    /** {@code mapLeaves} and {@code zipLeavesN}. */
    private Type typeLeafFunction() {
        int trees = call.args().size() - 1;
        AstExpr fnArg = call.args().get(trees).value();
        List<Type> leaves = new ArrayList<>();
        collectActiveLeafTypes(tree, leaves);
        Type leaf = commonLeafType(leaves);
        if (leaf == null) {
            return fail(
                    "Autograd type error: "
                            + name
                            + " requires all active leaves of "
                            + TypeDisplay.display(primal)
                            + " to share a common scalar or tensor dtype",
                    call.args().get(0).value());
        }
        FunctionType fn = typeCallback(fnArg, Collections.nCopies(trees, leaf));
        if (fn == null) {
            return Type.ERROR;
        }
        if (fn.parameters().size() != trees) {
            return fail(
                    "Autograd type error: "
                            + name
                            + " callback expects "
                            + trees
                            + " parameter(s), got "
                            + fn.parameters().size(),
                    fnArg);
        }
        return checkLeafCallback(fn, leaves, fnArg) ? simplePlan() : Type.ERROR;
    }

    private Type fail(String message, AstNode at) {
        synthAll();
        checker.warn(message, at);
        return Type.ERROR;
    }

    private void synthAll() {
        for (AstExpr.CallArg a : call.args()) {
            if (!checker.walk.types.containsKey(a.value())) {
                checker.synth(a.value());
            }
        }
    }

    // ---------------------------------------------------------------- Parameter-tree schema

    private static ParamTreeNode buildParamTree(
            TypeChecker checker,
            Type type,
            boolean requireActiveLeaf,
            boolean allowTypeVar,
            AstNode at) {
        ParamTreeNode node =
                new TreeBuilder(checker, at, allowTypeVar).build(type, new HashSet<>());
        if (node == null || !requireActiveLeaf || node.hasActiveFloatLeaf()) {
            return node;
        }
        checker.warn(
                "Autograd type error: parameter type "
                        + TypeDisplay.display(type)
                        + " has no differentiable floating-point leaves",
                at);
        return null;
    }

    /** Builds the tree of a type. Reports what is no tree at {@code at}. */
    private record TreeBuilder(TypeChecker checker, AstNode at, boolean allowTypeVar) {

        /** {@code outer} holds the records that {@code type} is part of. */
        ParamTreeNode build(Type type, Set<TypeDescriptor> outer) {
            if (Type.isUnresolved(type)) {
                return null;
            }
            if (type instanceof BoundedScalarType
                    || PASSIVE_SCALARS.contains(type)
                    || type instanceof Type.FlagSet) {
                return new ParamTreeNode.PassiveLeaf(type);
            }
            if (FLOATS.contains(type)) {
                return new ParamTreeNode.FloatScalarLeaf(PrimitiveKind.storageOf(type), type);
            }
            return switch (type) {
                case TypeVar _ when allowTypeVar -> new ParamTreeNode.DynamicTreeNode(type);
                case TypeVar v ->
                        reject(
                                "the tree must have a concrete type, got the type parameter "
                                        + TypeDisplay.display(v));
                case Type.Tensor t ->
                        FLOATS.contains(t.element())
                                ? new ParamTreeNode.FloatTensorLeaf(
                                        PrimitiveKind.storageOf(t.element()), t.shape(), t)
                                : new ParamTreeNode.PassiveLeaf(t);
                case Type.Union u
                        when u.members().size() == 2 && u.members().contains(Type.NULL) -> {
                    int nonNull = u.members().get(0) == Type.NULL ? 1 : 0;
                    ParamTreeNode inner = build(u.members().get(nonNull), outer);
                    yield inner != null ? new ParamTreeNode.NullableNode(inner, type) : null;
                }
                case TupleType tuple -> {
                    List<ParamTreeNode> elems = new ArrayList<>(tuple.size());
                    for (TupleElem el : tuple.elements()) {
                        ParamTreeNode child =
                                el.spread()
                                        ? reject(
                                                "variadic pack tuple is not a concrete parameter"
                                                        + " tree: "
                                                        + TypeDisplay.display(type))
                                        : build(el.type(), outer);
                        if (child == null) {
                            yield null;
                        }
                        elems.add(child);
                    }
                    yield new ParamTreeNode.TupleNode(elems, tuple);
                }
                case InstanceType inst when inst.descriptor().isEnum() ->
                        new ParamTreeNode.PassiveLeaf(inst);
                case InstanceType inst when inst.descriptor().isRecord() ->
                        buildRecord(inst, outer);
                case InstanceType inst ->
                        reject(
                                "unsupported nominal type in parameter tree (expected record or"
                                        + " enum, got "
                                        + inst.descriptor().name
                                        + ")");
                case JavaInstanceType jit when jit.type() == List.class -> {
                    ParamTreeNode elem = build(jit.typeArguments().get(0), outer);
                    yield elem != null ? new ParamTreeNode.ListNode(elem, jit) : null;
                }
                case Type.Array arr when arr.isRank1() -> {
                    ParamTreeNode elem = build(arr.element(), outer);
                    yield elem != null ? new ParamTreeNode.ArrayNode(elem, arr) : null;
                }
                default -> reject("unsupported parameter tree type " + TypeDisplay.display(type));
            };
        }

        private ParamTreeNode buildRecord(InstanceType inst, Set<TypeDescriptor> outer) {
            TypeDescriptor desc = inst.descriptor();
            if (!outer.add(desc)) {
                return reject("recursive record type in parameter tree: " + desc.name);
            }
            List<TypeDescriptor.Member> fields = DefDestructureTyper.headerFieldMembers(desc);
            Map<TypeVar, Type> env = checker.algebra.instanceEnv(inst);
            List<String> names = new ArrayList<>(fields.size());
            int[] indices = new int[fields.size()];
            List<ParamTreeNode> children = new ArrayList<>(fields.size());
            for (int i = 0; i < fields.size(); i++) {
                TypeDescriptor.Member m = fields.get(i);
                Type ft = checker.algebra.substitute(checker.memberType(desc, m), env);
                ParamTreeNode child = build(applyInstanceDimRefinements(ft, inst), outer);
                if (child == null) {
                    break;
                }
                names.add(m.name);
                indices[i] = m.index;
                children.add(child);
            }
            outer.remove(desc);
            return children.size() < fields.size()
                    ? null
                    : new ParamTreeNode.RecordNode(desc, names, indices, children, inst);
        }

        private ParamTreeNode reject(String why) {
            checker.warn("Autograd type error: " + why, at);
            return null;
        }
    }

    private static Type applyInstanceDimRefinements(Type fieldType, InstanceType owner) {
        if (!(fieldType instanceof Type.Tensor t)) {
            return fieldType;
        }
        List<TensorShape.ShapeItem> out = new ArrayList<>(t.shape().items());
        out.replaceAll(item ->
                item instanceof TensorShape.ShapeItem.Axis ax
                                && ax.dim() instanceof TensorShape.DimExpr.Path p
                                && p.root() instanceof TensorShape.DimRoot.This
                                && owner.dimRefinements().containsKey(p.fields().get(0))
                        ? new TensorShape.ShapeItem.Axis(
                                ax.label(), owner.dimRefinements().get(p.fields().get(0)))
                        : item);
        return out.equals(t.shape().items())
                ? fieldType
                : new Type.Tensor(t.element(), new TensorShape(out));
    }

    private static ParamTreeNode checkScalarLossType(TypeChecker checker, Type ret, AstNode at) {
        if (Type.isUnresolved(ret)) {
            return null;
        }
        if (FLOATS.contains(ret)) {
            return new ParamTreeNode.FloatScalarLeaf(PrimitiveKind.storageOf(ret), ret);
        }
        if (ret instanceof Type.Tensor t
                && FLOATS.contains(t.element())
                && t.shape().isFixedRank()
                && t.shape().items().isEmpty()) {
            return new ParamTreeNode.FloatTensorLeaf(
                    PrimitiveKind.storageOf(t.element()), t.shape(), t);
        }
        checker.warn(
                "Autograd type error: objective function must return a floating-point scalar or"
                        + " 0-D floating tensor, got "
                        + TypeDisplay.display(ret),
                at);
        return null;
    }

    // ---------------------------------------------------------------- Callbacks & matching helpers

    /** The type of a pure function argument, whose untyped parameters get {@code domain}. */
    private FunctionType typeCallback(AstExpr fnExpr, List<Type> domain) {
        if (fnExpr instanceof AstExpr.Fn lit) {
            int n = Math.min(lit.params().size(), domain.size());
            for (int i = 0; i < n; i++) {
                AstExpr.Param p = lit.params().get(i);
                if (p.type() == null && p.restKind() == AstType.RestKind.NONE) {
                    checker.walk.declarationTypes.putIfAbsent(p, domain.get(i));
                }
            }
        }
        Type t = checker.synth(fnExpr);
        if (Type.isUnresolved(t)) {
            return null;
        }
        if (!(t instanceof FunctionType fn)) {
            checker.warn(
                    "Autograd type error: expected function argument, got "
                            + TypeDisplay.display(t),
                    fnExpr);
            return null;
        }
        if (!fn.effects().isPure() || !fn.effects().isDeterministic()) {
            checker.warn(
                    "Autograd differentiability error: expected pure function, got "
                            + TypeDisplay.display(fn),
                    fnExpr);
            return null;
        }
        return fn;
    }

    private boolean checkCallbackDomain(FunctionType fn, List<Type> domain, AstNode at) {
        List<CallableParam> params = fn.parameters();
        boolean fits = params.size() >= domain.size();
        for (int i = domain.size(); i < params.size(); i++) {
            CallableParam p = params.get(i);
            fits &= p.optional() || p.rest() || p.packRest();
        }
        if (!fits) {
            checker.warn(
                    "Autograd type error: function expects "
                            + params.size()
                            + " parameter(s), got "
                            + domain.size(),
                    at);
            return false;
        }
        for (int i = 0; i < domain.size(); i++) {
            if (!checker.algebra.borrowAssignable(domain.get(i), params.get(i).type())) {
                checker.warn(
                        "Autograd type error: function parameter "
                                + (i + 1)
                                + " expects "
                                + TypeDisplay.display(params.get(i).type())
                                + ", incompatible with "
                                + TypeDisplay.display(domain.get(i)),
                        at);
                return false;
            }
        }
        return true;
    }

    /** Checks that a tree argument has the type of the primal, so that shapes and dtypes match. */
    private boolean checkMatchingTreeArg(AstExpr arg) {
        checker.walk.literalContexts.putIfAbsent(arg, primal);
        Type actual = checker.synth(arg);
        if (Type.isUnresolved(actual)) {
            return false;
        }
        int rank = checker.algebra.wideningRank(actual, primal);
        if (rank >= 0 && (arg instanceof AstExpr.IntLit || arg instanceof AstExpr.DoubleLit)) {
            checker.walk.widened.merge(arg, rank, Math::max);
            return true;
        }
        if (checker.algebra.borrowAssignable(actual, primal)
                && checker.algebra.borrowAssignable(primal, actual)) {
            return true;
        }
        checker.warn(
                "Autograd type error: "
                        + treeRole()
                        + " type "
                        + TypeDisplay.display(actual)
                        + " does not match primal type "
                        + TypeDisplay.display(primal),
                arg);
        return false;
    }

    private String treeRole() {
        return signature.kind() == Kind.JVP ? "tangent" : "parameter tree";
    }

    /** One type for all leaves, which may be a tensor of any rank, or null. */
    private static Type commonLeafType(List<Type> leaves) {
        Type first = leaves.get(0);
        for (Type cur : leaves) {
            if (first.equals(cur)) {
                continue;
            }
            if (!(first instanceof Type.Tensor a)
                    || !(cur instanceof Type.Tensor b)
                    || !a.element().equals(b.element())) {
                return null;
            }
            first = new Type.Tensor(a.element(), TensorShape.DYN_RANK);
        }
        return first;
    }

    private static void collectActiveLeafTypes(ParamTreeNode node, List<Type> out) {
        switch (node) {
            case ParamTreeNode.FloatScalarLeaf s -> out.add(s.nodeType());
            case ParamTreeNode.FloatTensorLeaf t -> out.add(t.nodeType());
            case ParamTreeNode.PassiveLeaf _ -> {}
            case ParamTreeNode.NullableNode n -> collectActiveLeafTypes(n.inner(), out);
            case ParamTreeNode.TupleNode tup -> {
                for (ParamTreeNode e : tup.elements()) {
                    collectActiveLeafTypes(e, out);
                }
            }
            case ParamTreeNode.RecordNode rec -> {
                for (ParamTreeNode f : rec.fields()) {
                    collectActiveLeafTypes(f, out);
                }
            }
            case ParamTreeNode.ListNode l -> collectActiveLeafTypes(l.element(), out);
            case ParamTreeNode.ArrayNode a -> collectActiveLeafTypes(a.element(), out);
            case ParamTreeNode.DynamicTreeNode d -> out.add(d.nodeType());
        }
    }

    private boolean checkLeafCallback(FunctionType fn, List<Type> leaves, AstNode at) {
        Type ret = fn.result();
        for (Type leaf : leaves) {
            for (int i = 0; i < fn.parameters().size(); i++) {
                Type param = fn.parameters().get(i).type();
                if (!checker.algebra.borrowAssignable(leaf, param)) {
                    checker.warn(
                            "Autograd type error: leaf callback parameter "
                                    + (i + 1)
                                    + " ("
                                    + TypeDisplay.display(param)
                                    + ") cannot accept leaf "
                                    + TypeDisplay.display(leaf),
                            at);
                    return false;
                }
            }
            // The shape of a result of unknown rank is checked at run time
            boolean unknownRank =
                    leaf instanceof Type.Tensor a
                            && ret instanceof Type.Tensor b
                            && a.element().equals(b.element())
                            && b.shape().isDynRank();
            if (!unknownRank && !checker.algebra.borrowAssignable(ret, leaf)) {
                checker.warn(
                        "Autograd type error: leaf callback return type "
                                + TypeDisplay.display(ret)
                                + " is incompatible with leaf "
                                + TypeDisplay.display(leaf),
                        at);
                return false;
            }
        }
        return true;
    }
}
