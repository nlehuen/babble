package org.babblelang.engine.impl;

import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.Tuple;

/**
 * Interpreter evaluation for irrefutable {@code def}-level tuple and record destructuring ({@code
 * BIP077-D3}).
 */
final class InterpreterDestructure {
    private InterpreterDestructure() {}

    static Object execute(Interpreter interp, BabbleParser.DefDestructureExpressionContext ctx) {
        Object val = interp.visit(ctx.value);
        bindPattern(interp, ctx.defDestructurePattern(), val);
        return null;
    }

    private static void bindPattern(
            Interpreter interp, BabbleParser.DefDestructurePatternContext pat, Object value) {
        if (pat instanceof BabbleParser.DefTuplePatternContext tp) {
            Tuple tup = (Tuple) value;
            List<BabbleParser.DefTupleElemContext> elems = tp.defTupleElem();
            for (int i = 0; i < elems.size(); i++) {
                BabbleParser.DefTupleElemContext elem = elems.get(i);
                Object ev = tup.get(i);
                if (elem instanceof BabbleParser.DefTupleNestedContext nested) {
                    bindPattern(interp, nested.defDestructurePattern(), ev);
                } else {
                    BabbleParser.DefTupleBindContext bind = (BabbleParser.DefTupleBindContext) elem;
                    String name = bind.name.getText();
                    if (!"_".equals(name)) {
                        Object widened = interp.widenBind(bind, ev);
                        interp.defineLocal(name, widened);
                    }
                }
            }
        } else {
            BabbleParser.DefRecordPatternContext rp = (BabbleParser.DefRecordPatternContext) pat;
            LoweringTargets.RecordDestructureTarget rd = interp.recordDestructureTarget(rp);
            List<BabbleParser.DefRecordArgContext> args = rp.defRecordArg();
            for (int i = 0; i < args.size(); i++) {
                BabbleParser.DefRecordArgContext a = args.get(i);
                String fieldName;
                BabbleParser.DefRecordElemContext elem;
                if (a instanceof BabbleParser.DefNamedRecordArgContext na) {
                    fieldName = na.field.getText();
                    elem = na.defRecordElem();
                } else {
                    fieldName = rd.fieldNames()[i];
                    elem = ((BabbleParser.DefPositionalRecordArgContext) a).defRecordElem();
                }
                Object fv = Members.select(value, fieldName, rp.target.getText());
                bindRecordElem(interp, elem, fv);
            }
        }
    }

    private static void bindRecordElem(
            Interpreter interp, BabbleParser.DefRecordElemContext elem, Object fv) {
        if (elem instanceof BabbleParser.DefRecordNestedContext nested) {
            bindPattern(interp, nested.defDestructurePattern(), fv);
        } else {
            BabbleParser.DefRecordBindContext bind = (BabbleParser.DefRecordBindContext) elem;
            String name = bind.name.getText();
            if (!"_".equals(name)) {
                interp.defineLocal(name, fv);
            }
        }
    }
}
