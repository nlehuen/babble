package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.babblelang.analysis.model.Type;
import org.babblelang.ast.AstExpr;

/**
 * The unannotated function literals whose results are being inferred, innermost first: one frame
 * per literal, holding its provisional result (the converged one, re-checked by the final walk) and
 * whether it called itself while inferring. A literal is "inferring" exactly while it has a frame,
 * so the state cannot disagree with itself (BIP010 §7.7).
 */
final class ResultInference {
    /** One literal being inferred. */
    static final class Frame {
        final AstExpr.Fn literal;
        final Type provisional;
        boolean recursive;

        private Frame(AstExpr.Fn literal, Type provisional) {
            this.literal = literal;
            this.provisional = provisional;
        }
    }

    private final Deque<Frame> frames = new ArrayDeque<>();

    /** Starts inferring {@code literal}, with its converged result as provisional (or null). */
    Frame enter(AstExpr.Fn literal, Type provisional) {
        Frame frame = new Frame(literal, provisional);
        frames.push(frame);
        return frame;
    }

    /** Ends the innermost inference, which must be {@code literal}'s. */
    Frame exit(AstExpr.Fn literal) {
        Frame frame = frames.pop();
        if (frame.literal != literal) {
            throw new IllegalStateException("Unbalanced result inference");
        }
        return frame;
    }

    /** The frame of {@code literal}, or null when its result is not being inferred. */
    Frame frame(AstExpr.Fn literal) {
        for (Frame frame : frames) {
            if (frame.literal == literal) {
                return frame;
            }
        }
        return null;
    }

    boolean isInferring(AstExpr.Fn literal) {
        return frame(literal) != null;
    }

    /** Whether {@code literal} is the innermost literal being inferred. */
    boolean isInnermost(AstExpr.Fn literal) {
        return !frames.isEmpty() && frames.peek().literal == literal;
    }

    /** Whether the innermost literal being inferred has called itself (seeding its result). */
    boolean seedingRecursion() {
        return !frames.isEmpty() && frames.peek().recursive;
    }

    boolean isEmpty() {
        return frames.isEmpty();
    }

    /** The literals being inferred, innermost first, down to and including {@code literal}. */
    List<AstExpr.Fn> through(AstExpr.Fn literal) {
        List<AstExpr.Fn> out = new ArrayList<>();
        for (Frame frame : frames) {
            out.add(frame.literal);
            if (frame.literal == literal) {
                break;
            }
        }
        return out;
    }

    void clear() {
        frames.clear();
    }
}
