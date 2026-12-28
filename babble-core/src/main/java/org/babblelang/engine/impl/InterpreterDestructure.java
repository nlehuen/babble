package org.babblelang.engine.impl;

import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstPattern;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.Tuple;

/**
 * Interpreter evaluation for irrefutable {@code def}-level tuple and record destructuring ({@code
 * BIP077-D3}).
 */
final class InterpreterDestructure {
    private InterpreterDestructure() {}

    static Object execute(Interpreter interp, AstExpr.DefDestructure ctx) {
        Object val = interp.eval(ctx.value());
        bindPattern(interp, ctx.pattern(), val);
        return null;
    }

    private static void bindPattern(
            Interpreter interp, AstPattern.DefDestrPattern pat, Object value) {
        switch (pat) {
            case AstPattern.DefDestrPattern.DefTuple tp -> {
                Tuple tup = (Tuple) value;
                List<AstPattern.DefTupleElem> elems = tp.elements();
                for (int i = 0; i < elems.size(); i++) {
                    Object ev = tup.get(i);
                    switch (elems.get(i)) {
                        case AstPattern.DefTupleElem.Nested nested ->
                                bindPattern(interp, nested.pattern(), ev);
                        case AstPattern.DefTupleElem.Bind bind -> {
                            String name = bind.name();
                            if (!"_".equals(name)) {
                                Object widened = interp.widenBind(bind, ev);
                                interp.defineLocal(name, widened);
                            }
                        }
                    }
                }
            }
            case AstPattern.DefDestrPattern.DefRecord rp -> {
                LoweringTargets.RecordDestructureTarget rd = interp.recordDestructureTarget(rp);
                List<AstPattern.DefRecordArg> args = rp.args();
                for (int i = 0; i < args.size(); i++) {
                    AstPattern.DefRecordArg a = args.get(i);
                    String fieldName = a.fieldName() != null ? a.fieldName() : rd.fieldNames()[i];
                    // The checker lets a pattern skip a private field with _, but not read it.
                    Object fv = Members.selectOwn(value, fieldName);
                    bindRecordElem(interp, a.elem(), fv);
                }
            }
        }
    }

    private static void bindRecordElem(
            Interpreter interp, AstPattern.DefRecordElem elem, Object fv) {
        switch (elem) {
            case AstPattern.DefRecordElem.Nested nested ->
                    bindPattern(interp, nested.pattern(), fv);
            case AstPattern.DefRecordElem.Bind bind -> {
                String name = bind.name();
                if (!"_".equals(name)) {
                    interp.defineLocal(name, fv);
                }
            }
        }
    }
}
