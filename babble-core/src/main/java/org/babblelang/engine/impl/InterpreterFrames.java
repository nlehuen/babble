package org.babblelang.engine.impl;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import org.babblelang.analysis.AstSpans;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.SourceSpan;
import org.babblelang.runtime.jvm.InterpretedInstance;

/**
 * Lightweight per-thread call-frame stack for the tree-walking {@link Interpreter} ({@code
 * BIP062-D6}).
 *
 * <p>Pushed/popped on module evaluation, {@link Function#invoke} (outside the {@code BIP024} self
 * tail-call loop so self tail calls occupy a single frame), and {@code constructAt}. Snapshots the
 * innermost failing {@link SourceSpan} and full cross-module {@link BabbleFrame} list before
 * unwinding.
 */
final class InterpreterFrames {
    private static final class Entry {
        final Interpreter interpreter;
        final String symbol;
        int callLine;

        Entry(Interpreter interpreter, String symbol) {
            this.interpreter = interpreter;
            this.symbol = symbol;
        }
    }

    record FailureSnapshot(SourceSpan span, List<BabbleFrame> frames) {}

    private static final ThreadLocal<InterpreterFrames> CURRENT = new ThreadLocal<>();

    private final Deque<Entry> stack = new ArrayDeque<>();
    private Throwable capturedThrowable;
    private FailureSnapshot capturedSnapshot;

    private static InterpreterFrames getOrCreate() {
        InterpreterFrames frames = CURRENT.get();
        if (frames == null) {
            frames = new InterpreterFrames();
            CURRENT.set(frames);
        }
        return frames;
    }

    private static final InterpreterFrames SHARED_SCOPE = new InterpreterFrames();

    /**
     * Enters a fresh {@link InterpreterFrames} stack when {@code isolate} is {@code true} (for an
     * independent root evaluation or work-stolen {@code parallel} worker task), returning a token
     * for {@link #leave(InterpreterFrames)}.
     */
    static InterpreterFrames enter(boolean isolate) {
        if (!isolate) {
            return SHARED_SCOPE;
        }
        InterpreterFrames prev = CURRENT.get();
        CURRENT.set(new InterpreterFrames());
        return prev;
    }

    /** Restores the thread-local {@link InterpreterFrames} state saved by {@link #enter}. */
    static void leave(InterpreterFrames saved) {
        if (saved == SHARED_SCOPE) {
            return;
        }
        if (saved == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(saved);
        }
    }

    static Object inFrame(
            Interpreter interpreter, String symbol, java.util.function.Supplier<Object> body) {
        push(interpreter, symbol);
        try {
            return body.get();
        } catch (Throwable t) {
            recordFailure(t);
            throw t;
        } finally {
            pop();
        }
    }

    static void push(Interpreter interpreter, String symbol) {
        InterpreterFrames frames = getOrCreate();
        Entry caller = frames.stack.peek();
        if (caller != null) {
            caller.callLine = lineOf(caller.interpreter.getLast());
        }
        frames.stack.push(new Entry(interpreter, symbol));
    }

    static void pop() {
        InterpreterFrames frames = CURRENT.get();
        frames.stack.pop();
        if (frames.stack.isEmpty()) {
            frames.capturedThrowable = null;
            frames.capturedSnapshot = null;
            CURRENT.remove();
        }
    }

    /** Records the innermost failure snapshot if {@code t} has not been captured yet. */
    static void recordFailure(Throwable t) {
        InterpreterFrames frames = CURRENT.get();
        if (frames.capturedThrowable == t) {
            return;
        }
        frames.capturedThrowable = t;
        frames.capturedSnapshot = frames.snapshot();
    }

    /**
     * Records a failure snapshot captured on a {@code parallel} worker thread onto the joining
     * thread, combining the worker's branch frames with the joining thread's outer call frames.
     */
    static void recordWorkerFailure(Throwable t, FailureSnapshot workerSnap) {
        InterpreterFrames frames = CURRENT.get();
        FailureSnapshot outer = frames.snapshot();
        List<BabbleFrame> merged =
                new ArrayList<>(workerSnap.frames().size() + outer.frames().size());
        merged.addAll(workerSnap.frames());
        merged.addAll(outer.frames());
        frames.capturedThrowable = t;
        frames.capturedSnapshot = new FailureSnapshot(workerSnap.span(), List.copyOf(merged));
    }

    /** Consumes any captured snapshot for {@code t}, or snapshots the current top-level frame. */
    static FailureSnapshot consumeFailure(Throwable t, Interpreter fallback) {
        InterpreterFrames frames = CURRENT.get();
        if (frames.capturedThrowable == t) {
            FailureSnapshot snap = frames.capturedSnapshot;
            frames.capturedThrowable = null;
            frames.capturedSnapshot = null;
            return snap;
        }
        return frames.snapshot();
    }

    private FailureSnapshot snapshot() {
        List<BabbleFrame> out = new ArrayList<>(stack.size());
        SourceSpan innermost = SourceSpan.UNKNOWN;
        boolean first = true;
        for (Entry e : stack) {
            String mod = e.interpreter.sourceName;
            int line;
            if (first) {
                first = false;
                innermost = AstSpans.of(mod, e.interpreter.getLast());
                line = innermost.line();
            } else {
                line = e.callLine;
            }
            out.add(new BabbleFrame(mod, e.symbol, line, false));
        }
        return new FailureSnapshot(innermost, List.copyOf(out));
    }

    static String symbolFor(AstExpr.Fn def, Object thiz, ScopeAnalysis scopes, String moduleName) {
        String name = scopes.functionName(def);
        if (name != null) {
            String memberOwner = enclosingMemberOwnerName(def, scopes);
            if (memberOwner != null) {
                return memberOwner + "." + name;
            }
            if (thiz instanceof InterpretedInstance inst) {
                return inst.babbleClass().shape().name() + "." + name;
            }
            return name;
        }
        String enclosing = enclosingSymbolName(def, scopes);
        if (enclosing != null) {
            return enclosing + ".<fn>";
        }
        int line = def.line();
        return "<fn at " + moduleName + ":" + line + ">";
    }

    private static String enclosingMemberOwnerName(AstExpr.Fn function, ScopeAnalysis scopes) {
        AstNode cur = function;
        while (scopes.parent(cur) instanceof AstExpr.Overload ov) {
            cur = ov;
        }
        AstNode defParent = scopes.parent(cur);
        if (defParent != null && scopes.parent(defParent) instanceof AstExpr.Block blk) {
            AstNode owner = scopes.parent(blk);
            if (owner instanceof AstExpr.InterfaceDef iface) {
                return Objects.requireNonNullElse(scopes.definedName(iface), "interface");
            }
            if (owner instanceof AstExpr.ClassDef cls && blk == cls.staticBody()) {
                return Objects.requireNonNullElse(
                        scopes.definedName(cls), cls.isRecord() ? "record" : "class");
            }
            if (owner instanceof AstExpr.EnumDef en && blk == en.staticBody()) {
                return Objects.requireNonNullElse(scopes.definedName(en), "enum");
            }
        }
        return null;
    }

    private static String enclosingSymbolName(AstNode ctx, ScopeAnalysis scopes) {
        for (AstNode cur = scopes.parent(ctx); cur != null; cur = scopes.parent(cur)) {
            if (cur instanceof AstExpr.Fn fn) {
                String n = scopes.functionName(fn);
                if (n != null) {
                    return n;
                }
            }
        }
        return null;
    }

    private static int lineOf(AstNode node) {
        return node == null ? -1 : node.line();
    }
}
