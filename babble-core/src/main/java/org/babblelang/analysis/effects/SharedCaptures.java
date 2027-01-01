package org.babblelang.analysis.effects;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.ModuleSummary;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.BindingInfo;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.effects.Effect;

/**
 * What each callable shares with the code around it that another thread must not touch: captured
 * variables that are reassigned or not {@code Sync}, and fields of a {@code this} that is not
 * {@code Sync} ({@code BIP054-D10}).
 *
 * <p>This is weaker than the {@code threadsafe} effect, which also fails for a function that calls
 * unknown Java code. Java code that may run a callback on another thread needs only this.
 */
final class SharedCaptures {
    /** Stands for {@code this} among the captured variables. */
    private static final Object THIS = "this";

    private final Map<Integer, Map<Object, String>> captures = new HashMap<>();
    private final Map<Integer, Set<Integer>> reads = new HashMap<>();
    private Map<Integer, Set<Integer>> calls = Map.of();
    private final Map<Integer, List<Integer>> nested = new HashMap<>();
    private final Map<BindingId, TypedExpr> values = new HashMap<>();

    /** Starts a program, whose callables call each other along {@code calls}. */
    void start(TypedProgramTree tree, Map<Integer, Set<Integer>> calls) {
        captures.clear();
        reads.clear();
        nested.clear();
        values.clear();
        this.calls = calls;
        for (TypedCallable c : tree.callables()) {
            if (c.enclosingCallableId() > 0) {
                nested.computeIfAbsent(c.enclosingCallableId(), _ -> new ArrayList<>()).add(c.id());
            }
        }
    }

    /** Forgets what an earlier, less precise analysis of {@code callableId} recorded. */
    void restart(int callableId) {
        captures.remove(callableId);
        reads.remove(callableId);
    }

    void record(int callableId, Object variable, String detail) {
        if (callableId > 0) {
            captures.computeIfAbsent(callableId, _ -> new LinkedHashMap<>())
                    .putIfAbsent(variable, detail);
        }
    }

    /** Records that {@code w}'s callable uses its {@code this}, of type {@code thisType}. */
    static void onThis(CoreEffectAnalyzer w, Type thisType, Capability cap) {
        if (w.ownerCallableId > 0 && !w.ec.host.isQualSync(thisType, cap)) {
            w.ec.sharedCaptures.record(
                    w.ownerCallableId, THIS, "captures 'this', whose type is not Sync");
        }
    }

    /** Records a write to a variable or field outside {@code w}'s callable. */
    static void onWrite(CoreEffectAnalyzer w, BindingId decl, String name) {
        w.ec.sharedCaptures.record(
                w.ownerCallableId,
                w.isCapturedClassDef(decl) ? THIS : decl,
                "writes captured variable '" + name + "'");
    }

    /** Records a read of a variable or field outside {@code w}'s callable. */
    static void onRead(
            CoreEffectAnalyzer w,
            BindingId decl,
            BindingInfo info,
            Type type,
            Capability cap,
            String name) {
        int owner = w.ownerCallableId;
        if (owner <= 0) {
            return;
        }
        int bound = w.tree.boundCallableId(decl);
        if (bound > 0) {
            w.ec.sharedCaptures.reads.computeIfAbsent(owner, _ -> new HashSet<>()).add(bound);
            return;
        }
        String detail = null;
        if (info != null && info.isReassigned()) {
            detail = "captures reassigned variable '" + name + "'";
        } else if (isFunction(type)) {
            detail = w.ec.sharedCaptures.ofFunction(w, type, owner, "captures '" + name + "'");
        } else if (type != null && type != Type.ERROR && !w.ec.host.isQualSync(type, cap)) {
            detail = "captures variable '" + name + "', whose type is not Sync";
        }
        if (detail != null) {
            w.ec.sharedCaptures.record(owner, w.isCapturedClassDef(decl) ? THIS : decl, detail);
        }
    }

    /** Records a read of a static member or module export. */
    static void onGlobalRead(CoreEffectAnalyzer w, String name, boolean reassigned, Type type) {
        String detail = "uses '" + name + "', whose type is not Sync";
        if (reassigned) {
            detail = "uses '" + name + "', which can change";
        } else if (isFunction(type)) {
            detail =
                    w.ec.sharedCaptures.ofFunction(
                            w, type, w.ownerCallableId, "uses '" + name + "'");
        }
        if (detail != null) {
            w.ec.sharedCaptures.record(w.ownerCallableId, name, detail);
        }
    }

    /** Records a call to a callable of another module. */
    static void onImportedCall(
            EffectChecker ec, int caller, ModuleSummary.CallableEffectTemplate callee) {
        if (callee.sharedCapture() != null) {
            ec.sharedCaptures.record(
                    caller, callee, "calls a function that " + callee.sharedCapture());
        }
    }

    /**
     * What the function values of {@code type} share, or null if nothing. {@code reading} says how
     * the code got the function, or is null for the callback itself.
     */
    private String ofFunction(CoreEffectAnalyzer w, Type type, int reader, String reading) {
        if (type instanceof Type.Overloaded ov) {
            for (FunctionType alt : ov.alternatives()) {
                String detail = ofFunction(w, alt, reader, reading);
                if (detail != null) {
                    return detail;
                }
            }
            return null;
        }
        FunctionType fn = (FunctionType) type;
        int cid = w.ec.callableIdOf(fn);
        if (cid > 0 && w.ec.summaries.containsKey(cid)) {
            if (reader > 0) {
                reads.computeIfAbsent(reader, _ -> new HashSet<>()).add(cid);
                return null;
            }
            return of(w.tree, cid, true);
        }
        ModuleSummary.CallableEffectTemplate imported = w.ec.host.remoteCallableTemplate(fn);
        if (imported != null) {
            return imported.sharedCapture() != null && reading != null
                    ? reading + ", which " + imported.sharedCapture()
                    : imported.sharedCapture();
        }
        return fn.effects().isThreadsafe()
                ? null
                : (reading != null ? reading + "," : "is a function")
                        + " whose type does not say 'threadsafe'";
    }

    /**
     * What running {@code callableId} on another thread would share, or null if nothing. {@code
     * withThis} says whether its own {@code this} counts.
     */
    String of(TypedProgramTree tree, int callableId, boolean withThis) {
        TypedCallable root = tree.callable(callableId);
        Set<Integer> reached = new HashSet<>();
        Set<Integer> bodies = new HashSet<>();
        Deque<Integer> work = new ArrayDeque<>();
        reached.add(callableId);
        work.add(callableId);
        while (!work.isEmpty()) {
            int cid = work.poll();
            TypedCallable callable = tree.callable(cid);
            if (callable != null
                    && callable.declaredEffects().axiom()
                    && callable.declaredEffects().effects().contains(Effect.THREADSAFE)) {
                continue;
            }
            bodies.add(cid);
            for (Map<Integer, ? extends Iterable<Integer>> next : List.of(reads, calls, nested)) {
                Iterable<Integer> targets = next.get(cid);
                if (targets != null) {
                    for (int target : targets) {
                        if (reached.add(target)) {
                            work.add(target);
                        }
                    }
                }
            }
        }
        for (int cid : bodies) {
            Map<Object, String> captured = captures.getOrDefault(cid, Map.of());
            for (Map.Entry<Object, String> e : captured.entrySet()) {
                boolean shared =
                        switch (e.getKey()) {
                            case BindingId decl -> {
                                BindingInfo info = tree.bindingInfo(decl);
                                yield info == null
                                        || !reached.contains(info.enclosingFunctionCallableId());
                            }
                            case Object key when key == THIS ->
                                    withThis && sameThis(tree, root, cid);
                            default -> true;
                        };
                if (shared) {
                    return e.getValue();
                }
            }
        }
        return null;
    }

    private static boolean sameThis(TypedProgramTree tree, TypedCallable root, int cid) {
        TypedCallable c = tree.callable(cid);
        return root != null
                && c != null
                && root.hasThis()
                && c.ownerTypeDeclId() == root.ownerTypeDeclId();
    }

    /** Remembers the value of a variable, for {@link #ofCallback}. */
    void define(BindingId variable, TypedExpr value) {
        if (value != null) {
            values.put(variable, value);
        }
    }

    /**
     * What a callback that Java code may keep and run on another thread would share, or null if
     * nothing. {@code sam} names the method that runs it. An object of Java is accepted unless this
     * file shows which function of Babble it wraps.
     */
    static String ofCallback(CoreEffectAnalyzer w, TypedExpr callback, String sam) {
        Type function = w.ec.sharedCaptures.wrappedFunction(callback);
        for (Type member :
                Type.membersOf(function != null ? function : w.effectiveType(callback))) {
            String detail = ofCallbackType(w, member, w.capOf(callback), sam);
            if (detail != null) {
                return detail;
            }
        }
        return null;
    }

    /** The type of the function that {@code expr} converts to a Java interface, or null. */
    private Type wrappedFunction(TypedExpr expr) {
        return switch (expr) {
            case TypedExpr.VarRef ref when values.containsKey(ref.binding()) -> {
                TypedExpr value = values.get(ref.binding());
                yield isFunction(value.type()) ? value.type() : wrappedFunction(value);
            }
            case TypedExpr.InvokeValue call
                    when call.calleeExpr() != null
                            && call.calleeExpr().type() instanceof Type.JavaClassValue
                            && call.args().size() == 1 -> {
                Type arg = call.args().getFirst().expr().type();
                yield isFunction(arg) ? arg : null;
            }
            case TypedExpr.TypeCast cast -> wrappedFunction(cast.expr());
            case null, default -> null;
        };
    }

    private static boolean isFunction(Type type) {
        return type instanceof FunctionType || type instanceof Type.Overloaded;
    }

    private static String ofCallbackType(
            CoreEffectAnalyzer w, Type type, Capability cap, String sam) {
        return switch (type) {
            case IntersectionType inter -> {
                // A Java interface beside the function or class says nothing about its captures.
                String detail = null;
                for (Type part : inter.members()) {
                    if (isFunction(part) || part instanceof InstanceType) {
                        detail = ofCallbackType(w, part, cap, sam);
                        if (detail == null) {
                            break;
                        }
                    }
                }
                yield detail;
            }
            case FunctionType fn -> w.ec.sharedCaptures.ofFunction(w, fn, 0, null);
            case Type.Overloaded ov -> w.ec.sharedCaptures.ofFunction(w, ov, 0, null);
            case InstanceType inst -> {
                boolean sync = w.ec.host.isQualSync(inst, cap);
                TypeDescriptor.Member impl = w.ec.host.findMember(inst.descriptor(), sam);
                int cid = impl != null ? w.ec.host.memberCallableId(impl) : 0;
                String detail = cid > 0 ? w.ec.sharedCaptures.of(w.tree, cid, !sync) : null;
                yield detail != null || sync ? detail : "is an object whose type is not Sync";
            }
            default -> null;
        };
    }
}
