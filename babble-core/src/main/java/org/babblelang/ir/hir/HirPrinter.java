package org.babblelang.ir.hir;

/**
 * Human-readable deterministic textual printer for {@link HirModule} ({@code BIP014-I1}, unified
 * onto {@link HirFormatEngine} in {@code BIP091-D4}).
 *
 * <p>Used by {@code -Dbabble.dumpIr} and IR assertions in {@code OptimizerTestCase}.
 */
public final class HirPrinter {
    private HirPrinter() {}

    public static String print(HirModule module) {
        StringBuilder sb = new StringBuilder();
        sb.append("module ")
                .append(module.className())
                .append(" (")
                .append(module.sourceName())
                .append(")\n");
        if (!module.topLevelStatements().isEmpty()) {
            sb.append("  top-level:\n");
            for (HirExpr stmt : module.topLevelStatements()) {
                sb.append("    ");
                HirFormatEngine.printExpr(sb, stmt, HirFormatEngine.RAW_POLICY, 2);
                sb.append('\n');
            }
        }
        for (HirFunction fn : module.functions().values()) {
            sb.append("  fn #")
                    .append(fn.id())
                    .append(' ')
                    .append(fn.name() != null ? fn.name() : "<anon>")
                    .append(" [")
                    .append(fn.jvmMethodName())
                    .append("] (");
            for (int i = 0; i < fn.params().size(); i++) {
                if (i > 0) sb.append(", ");
                HirParam p = fn.params().get(i);
                sb.append(p.name()).append(':').append(HirFormatEngine.kindTag(p.kind()));
                if (p.defaultValue() != null) {
                    sb.append('=');
                    HirFormatEngine.printExpr(sb, p.defaultValue(), HirFormatEngine.RAW_POLICY, 2);
                }
            }
            sb.append(") -> ").append(HirFormatEngine.kindTag(fn.returnKind()));
            String fx = fn.effects().toString();
            if (!fx.isEmpty()) {
                sb.append(" {").append(fx).append('}');
            }
            sb.append('\n');
            for (HirExpr stmt : fn.body()) {
                sb.append("    ");
                HirFormatEngine.printExpr(sb, stmt, HirFormatEngine.RAW_POLICY, 2);
                sb.append('\n');
            }
        }
        for (HirClass cls : module.classes().values()) {
            sb.append("  ")
                    .append(cls.shape().isValue() ? "record" : "class")
                    .append(" #")
                    .append(cls.id())
                    .append(' ')
                    .append(cls.shape().name());
            if (cls.jvmName() != null) {
                sb.append(" [").append(cls.jvmName()).append(']');
            }
            sb.append('\n');
            for (HirExpr stmt : cls.body()) {
                sb.append("    ");
                HirFormatEngine.printExpr(sb, stmt, HirFormatEngine.RAW_POLICY, 2);
                sb.append('\n');
            }
            for (HirConstructor ctor : cls.constructors()) {
                if (ctor.isPrimary() && ctor.body().isEmpty() && !ctor.isDelegating()) {
                    continue;
                }
                sb.append("    init#").append(ctor.index());
                if (ctor.isDelegating()) {
                    sb.append(" -> init#").append(ctor.delegateIndex());
                }
                sb.append('\n');
                for (HirExpr stmt : ctor.preDelegateBody()) {
                    sb.append("      ");
                    HirFormatEngine.printExpr(sb, stmt, HirFormatEngine.RAW_POLICY, 3);
                    sb.append('\n');
                }
                for (HirExpr stmt : ctor.body()) {
                    sb.append("      ");
                    HirFormatEngine.printExpr(sb, stmt, HirFormatEngine.RAW_POLICY, 3);
                    sb.append('\n');
                }
            }
        }
        for (HirInterface iface : module.interfaces().values()) {
            sb.append("  interface #")
                    .append(iface.id())
                    .append(' ')
                    .append(iface.shape().name())
                    .append(" [")
                    .append(iface.jvmName())
                    .append("]\n");
            for (HirExpr stmt : iface.body()) {
                sb.append("    ");
                HirFormatEngine.printExpr(sb, stmt, HirFormatEngine.RAW_POLICY, 2);
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    public static String printExpr(HirExpr expr) {
        StringBuilder sb = new StringBuilder();
        HirFormatEngine.printExpr(sb, expr, HirFormatEngine.RAW_POLICY, 0);
        return sb.toString();
    }
}
