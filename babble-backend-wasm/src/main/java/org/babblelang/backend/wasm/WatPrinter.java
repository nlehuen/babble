package org.babblelang.backend.wasm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic human-readable WebAssembly Text ({@code .wat}) printer for {@link WasmModule}
 * ({@code BIP025-I0}, {@code BIP025-D2}, {@code BIP029} {@code wat} blocks).
 */
public final class WatPrinter {
    private WatPrinter() {}

    public static String print(WasmModule module) {
        return print(module, false);
    }

    /**
     * Prints {@code module}, or with {@code programOnly} the outline of what the program adds after
     * the shared runtime prelude ({@link WasmModule#markProgramStart()}): its own imports, types,
     * tags, globals and function signatures (with any runtime helper only it demands), and every
     * export, without function bodies. Outline signatures spell out their parameters and results
     * but name no type: a program signature may share its type index with a runtime type the
     * outline does not print ({@code BIP071-I4}).
     */
    private static String print(WasmModule module, boolean programOnly) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("(module");
        if (!programOnly && module.moduleName() != null && !module.moduleName().isEmpty()) {
            sb.append(" $").append(sanitize(module.moduleName()));
        }
        sb.append('\n');

        // Types / rec groups
        int typeStart = programOnly ? module.programTypeStart() : 0;
        for (WasmTypeDef.RecGroup group : module.recGroups()) {
            if (group.types().stream().noneMatch(t -> t.index() >= typeStart)) {
                continue;
            }
            if (group.types().size() == 1) {
                sb.append("  ");
                printSubType(sb, module, group.types().get(0));
                sb.append('\n');
            } else {
                sb.append("  (rec\n");
                for (WasmTypeDef.SubType sub : group.types()) {
                    sb.append("    ");
                    printSubType(sb, module, sub);
                    sb.append('\n');
                }
                sb.append("  )\n");
            }
        }

        // Imports
        List<WasmModule.FuncImport> imports = module.funcImports();
        if (programOnly) {
            imports = imports.subList(0, module.userImportCount());
        }
        for (WasmModule.FuncImport imp : imports) {
            sb.append("  (import \"")
                    .append(escape(imp.module()))
                    .append("\" \"")
                    .append(escape(imp.field()))
                    .append("\" (func ")
                    .append(funcLabel(module, imp.funcIndex()))
                    .append(" (type ")
                    .append(typeLabel(module, imp.typeIndex()))
                    .append(")))\n");
        }
        for (WasmModule.MemoryImport imp : module.memoryImports()) {
            sb.append("  (import \"")
                    .append(escape(imp.module()))
                    .append("\" \"")
                    .append(escape(imp.field()))
                    .append("\" (memory ")
                    .append(memoryLabel(module, imp.memoryIndex()));
            printLimits(sb, imp.limits());
            sb.append("))\n");
        }

        // Defined memories
        for (WasmModule.MemoryDef mem : module.definedMemories()) {
            sb.append("  (memory ").append(memoryLabel(module, mem.memoryIndex()));
            printLimits(sb, mem.limits());
            sb.append(")\n");
        }

        // Tags
        List<WasmModule.TagDef> tags = module.tags();
        for (WasmModule.TagDef tag :
                programOnly ? tags.subList(module.programTagStart(), tags.size()) : tags) {
            sb.append("  (tag ")
                    .append(tagLabel(module, tag.tagIndex()))
                    .append(" (type ")
                    .append(typeLabel(module, tag.typeIndex()))
                    .append("))\n");
        }

        // Globals
        List<WasmModule.GlobalDef> globals = module.globals();
        for (WasmModule.GlobalDef g :
                programOnly
                        ? globals.subList(module.programGlobalStart(), globals.size())
                        : globals) {
            sb.append("  (global ").append(globalLabel(module, g.globalIndex())).append(' ');
            if (g.mutable()) {
                sb.append("(mut ").append(formatType(module, g.type())).append(')');
            } else {
                sb.append(formatType(module, g.type()));
            }
            sb.append(' ');
            printInlineInstrs(sb, module, g.init());
            sb.append(")\n");
        }

        // Exports
        for (WasmModule.ExportDef exp : module.exports()) {
            sb.append("  (export \"")
                    .append(escape(exp.name()))
                    .append("\" (")
                    .append(exp.kind().wat())
                    .append(' ');
            switch (exp.kind()) {
                case FUNC -> sb.append(funcLabel(module, exp.index()));
                case MEMORY -> sb.append(memoryLabel(module, exp.index()));
                case GLOBAL -> sb.append(globalLabel(module, exp.index()));
                case TAG -> sb.append(tagLabel(module, exp.index()));
            }
            sb.append("))\n");
        }

        // Start
        if (module.startFuncIndex() >= 0) {
            sb.append("  (start ").append(funcLabel(module, module.startFuncIndex())).append(")\n");
        }

        // Declarative func refs
        Set<Integer> funcRefs = programOnly ? Set.of() : module.allReferencedFuncIndices();
        if (!funcRefs.isEmpty()) {
            sb.append("  (elem declare func");
            for (int idx : funcRefs) {
                sb.append(' ').append(funcLabel(module, idx));
            }
            sb.append(")\n");
        }

        // Data segments (passive & active)
        for (int i = 0; !programOnly && i < module.dataSegments().size(); i++) {
            WasmModule.DataSegment seg = module.dataSegments().get(i);
            switch (seg) {
                case WasmModule.PassiveData p ->
                        sb.append("  (data $d")
                                .append(i)
                                .append(" \"")
                                .append(escapeBytes(p.bytes()))
                                .append("\")\n");
                case WasmModule.ActiveData a -> {
                    sb.append("  (data $d").append(i);
                    if (a.memoryIndex() > 0) {
                        sb.append(" (memory ")
                                .append(memoryLabel(module, a.memoryIndex()))
                                .append(')');
                    }
                    sb.append(" (i32.const ")
                            .append(a.offset())
                            .append(") \"")
                            .append(escapeBytes(a.bytes()))
                            .append("\")\n");
                }
            }
        }

        // Defined functions
        List<WasmModule.FuncDef> funcs = module.definedFuncs();
        for (WasmModule.FuncDef fn :
                programOnly ? funcs.subList(module.programFuncStart(), funcs.size()) : funcs) {
            if (programOnly) {
                printFuncSignature(sb, module, fn, false, localNames(fn));
                sb.append(")\n");
            } else {
                printFunc(sb, module, fn);
            }
        }

        sb.append(")\n");
        return sb.toString();
    }

    private static void printSubType(StringBuilder sb, WasmModule module, WasmTypeDef.SubType sub) {
        sb.append("(type ").append(typeLabel(module, sub.index())).append(' ');
        boolean wrapSub = !sub.isFinal() || sub.hasSuper();
        if (wrapSub) {
            sb.append(sub.isFinal() ? "(sub final" : "(sub");
            if (sub.hasSuper()) {
                sb.append(' ').append(typeLabel(module, sub.superTypeIndex()));
            }
            sb.append(' ');
        }
        switch (sub.body()) {
            case WasmTypeDef.FuncType f -> {
                sb.append("(func");
                for (WasmValType p : f.params()) {
                    sb.append(" (param ").append(formatType(module, p)).append(')');
                }
                for (WasmValType r : f.results()) {
                    sb.append(" (result ").append(formatType(module, r)).append(')');
                }
                sb.append(')');
            }
            case WasmTypeDef.StructType s -> {
                sb.append("(struct");
                for (WasmTypeDef.Field f : s.fields()) {
                    sb.append(" (field");
                    if (f.name() != null && !f.name().isEmpty()) {
                        sb.append(" $").append(sanitize(f.name()));
                    }
                    sb.append(' ');
                    if (f.mutable()) {
                        sb.append("(mut ").append(formatType(module, f.type())).append(')');
                    } else {
                        sb.append(formatType(module, f.type()));
                    }
                    sb.append(')');
                }
                sb.append(')');
            }
            case WasmTypeDef.ArrayType a -> {
                sb.append("(array ");
                if (a.element().mutable()) {
                    sb.append("(mut ").append(formatType(module, a.element().type())).append(')');
                } else {
                    sb.append(formatType(module, a.element().type()));
                }
                sb.append(')');
            }
        }
        if (wrapSub) {
            sb.append(')');
        }
        sb.append(')');
    }

    private static void printFunc(StringBuilder sb, WasmModule module, WasmModule.FuncDef fn) {
        List<String> names = localNames(fn);
        printFuncSignature(sb, module, fn, true, names);
        sb.append('\n');
        int paramCount = fn.paramNames().size();
        for (int i = 0; i < fn.locals().size(); i++) {
            WasmModule.Local loc = fn.locals().get(i);
            sb.append("    (local");
            String name = names.get(paramCount + i);
            if (name != null) {
                sb.append(" $").append(name);
            }
            sb.append(' ').append(formatType(module, loc.type())).append(")\n");
        }
        int indent = 2;
        for (WasmInstr ins : fn.code().instructionsView()) {
            if (ins instanceof WasmInstr.Simple s
                    && (s.op() == WasmInstr.SimpleOp.END || s.op() == WasmInstr.SimpleOp.ELSE)) {
                indent = Math.max(2, indent - 1);
            }
            sb.append("  ".repeat(indent));
            printInstr(sb, module, ins);
            sb.append('\n');
            if (ins instanceof WasmInstr.Block || ins instanceof WasmInstr.TryTable) {
                indent++;
            } else if (ins instanceof WasmInstr.Simple s && s.op() == WasmInstr.SimpleOp.ELSE) {
                indent++;
            }
        }
        sb.append("  )\n");
    }

    private static void printFuncSignature(
            StringBuilder sb,
            WasmModule module,
            WasmModule.FuncDef fn,
            boolean withType,
            List<String> names) {
        sb.append("  (func ").append(funcLabel(module, fn.funcIndex()));
        if (withType) {
            sb.append(" (type ").append(typeLabel(module, fn.typeIndex())).append(')');
        }
        WasmTypeDef.FuncType ft = (WasmTypeDef.FuncType) module.typeAt(fn.typeIndex()).body();
        for (int i = 0; i < ft.params().size(); i++) {
            sb.append(" (param");
            if (i < fn.paramNames().size() && names.get(i) != null) {
                sb.append(" $").append(names.get(i));
            }
            sb.append(' ').append(formatType(module, ft.params().get(i))).append(')');
        }
        for (WasmValType r : ft.results()) {
            sb.append(" (result ").append(formatType(module, r)).append(')');
        }
    }

    /**
     * The sanitized names of {@code fn}'s parameters followed by its locals ({@code null} when
     * unnamed), with every name that occurs more than once numbered by occurrence ({@code
     * $$stTmp0}, {@code $$stTmp1}, ...) so the printed function is valid WebAssembly text, which
     * forbids duplicate identifiers in one function ({@code BIP071-I4}). Instructions refer to
     * locals by index, so only declarations change.
     */
    private static List<String> localNames(WasmModule.FuncDef fn) {
        List<String> raw = new ArrayList<>(fn.paramNames().size() + fn.locals().size());
        for (String p : fn.paramNames()) {
            raw.add(p == null || p.isEmpty() ? null : sanitize(p));
        }
        for (WasmModule.Local loc : fn.locals()) {
            raw.add(loc.name() == null || loc.name().isEmpty() ? null : sanitize(loc.name()));
        }
        Map<String, Integer> counts = new HashMap<>();
        for (String n : raw) {
            if (n != null) {
                counts.merge(n, 1, Integer::sum);
            }
        }
        Set<String> taken = new HashSet<>(counts.keySet());
        Map<String, Integer> nextSuffix = new HashMap<>();
        List<String> names = new ArrayList<>(raw.size());
        for (String n : raw) {
            if (n == null || counts.get(n) == 1) {
                names.add(n);
                continue;
            }
            String numbered;
            do {
                int k = nextSuffix.getOrDefault(n, 0);
                nextSuffix.put(n, k + 1);
                numbered = n + k;
            } while (!taken.add(numbered));
            names.add(numbered);
        }
        return names;
    }

    private static void printInlineInstrs(
            StringBuilder sb, WasmModule module, List<WasmInstr> instrs) {
        for (int i = 0; i < instrs.size(); i++) {
            if (i > 0) sb.append(' ');
            sb.append('(');
            printInstr(sb, module, instrs.get(i));
            sb.append(')');
        }
    }

    private static void printInstr(StringBuilder sb, WasmModule module, WasmInstr ins) {
        switch (ins) {
            case WasmInstr.Simple s -> sb.append(s.op().wat());
            case WasmInstr.I32Const c -> sb.append("i32.const ").append(c.value());
            case WasmInstr.I64Const c -> sb.append("i64.const ").append(c.value());
            case WasmInstr.F32Const c -> sb.append("f32.const ").append(formatF32(c.value()));
            case WasmInstr.F64Const c -> sb.append("f64.const ").append(formatF64(c.value()));
            case WasmInstr.Idx i -> {
                sb.append(i.op().wat());
                if (i.op().idxKind() == WasmInstr.IdxOp.IdxKind.MEMORY) {
                    if (i.index() > 0) {
                        sb.append(' ').append(memoryLabel(module, i.index()));
                    }
                } else {
                    sb.append(' ');
                    switch (i.op().idxKind()) {
                        case FUNC -> sb.append(funcLabel(module, i.index()));
                        case TYPE -> sb.append(typeLabel(module, i.index()));
                        case GLOBAL -> sb.append(globalLabel(module, i.index()));
                        case TAG -> sb.append(tagLabel(module, i.index()));
                        case DATA -> sb.append("$d").append(i.index());
                        case LOCAL, LABEL -> sb.append(i.index());
                        case MEMORY -> {}
                    }
                }
            }
            case WasmInstr.Idx2 i -> {
                sb.append(i.op().wat());
                switch (i.op()) {
                    case STRUCT_GET, STRUCT_GET_S, STRUCT_GET_U, STRUCT_SET ->
                            sb.append(' ')
                                    .append(typeLabel(module, i.index1()))
                                    .append(' ')
                                    .append(i.index2());
                    case ARRAY_NEW_FIXED ->
                            sb.append(' ')
                                    .append(typeLabel(module, i.index1()))
                                    .append(' ')
                                    .append(i.index2());
                    case ARRAY_NEW_DATA ->
                            sb.append(' ')
                                    .append(typeLabel(module, i.index1()))
                                    .append(" $d")
                                    .append(i.index2());
                    case ARRAY_COPY ->
                            sb.append(' ')
                                    .append(typeLabel(module, i.index1()))
                                    .append(' ')
                                    .append(typeLabel(module, i.index2()));
                    case MEMORY_INIT -> {
                        if (i.index2() > 0) {
                            sb.append(' ').append(memoryLabel(module, i.index2()));
                        }
                        sb.append(" $d").append(i.index1());
                    }
                    case MEMORY_COPY -> {
                        if (i.index1() > 0 || i.index2() > 0) {
                            sb.append(' ')
                                    .append(memoryLabel(module, i.index1()))
                                    .append(' ')
                                    .append(memoryLabel(module, i.index2()));
                        }
                    }
                }
            }
            case WasmInstr.Block b -> {
                sb.append(b.kind().wat());
                printBlockType(sb, module, b.blockType());
            }
            case WasmInstr.TryTable t -> {
                sb.append("try_table");
                printBlockType(sb, module, t.blockType());
                for (WasmInstr.CatchClause c : t.catches()) {
                    sb.append(" (").append(c.kind().wat());
                    if (c.kind().hasTag()) {
                        sb.append(' ').append(tagLabel(module, c.tagIndex()));
                    }
                    sb.append(' ').append(c.labelIndex()).append(')');
                }
            }
            case WasmInstr.BrTable b -> {
                sb.append("br_table");
                for (int lbl : b.labels()) {
                    sb.append(' ').append(lbl);
                }
                sb.append(' ').append(b.defaultLabel());
            }
            case WasmInstr.RefNull r ->
                    sb.append("ref.null ").append(formatHeapType(module, r.heapType()));
            case WasmInstr.RefTypeOp r ->
                    sb.append(r.kind().wat())
                            .append(" (ref ")
                            .append(r.kind().nullable() ? "null " : "")
                            .append(formatHeapType(module, r.heapType()))
                            .append(')');
            case WasmInstr.BrOnCast b ->
                    sb.append(b.fail() ? "br_on_cast_fail " : "br_on_cast ")
                            .append(b.labelIndex())
                            .append(" (ref ")
                            .append(b.srcNullable() ? "null " : "")
                            .append(formatHeapType(module, b.srcType()))
                            .append(')')
                            .append(" (ref ")
                            .append(b.dstNullable() ? "null " : "")
                            .append(formatHeapType(module, b.dstType()))
                            .append(')');
            case WasmInstr.SelectTyped s ->
                    sb.append("select (result ").append(formatType(module, s.type())).append(')');
            case WasmInstr.MemOp m -> {
                sb.append(m.op().wat());
                WasmInstr.MemArg ma = m.memArg();
                if (ma.memoryIndex() > 0) {
                    sb.append(' ').append(memoryLabel(module, ma.memoryIndex()));
                }
                if (ma.offset() > 0) {
                    sb.append(" offset=").append(ma.offset());
                }
                if (ma.alignLog2() != m.op().naturalAlignLog2()) {
                    sb.append(" align=").append(1 << ma.alignLog2());
                }
            }
            case WasmInstr.V128Const v -> {
                sb.append("v128.const i8x16");
                for (byte b : v.bytes()) {
                    sb.append(String.format(java.util.Locale.ROOT, " 0x%02x", b & 0xFF));
                }
            }
            case WasmInstr.V128Shuffle sh -> {
                sb.append("i8x16.shuffle");
                for (byte lane : sh.lanes()) {
                    sb.append(' ').append(lane & 0xFF);
                }
            }
            case WasmInstr.SimdLane sl -> sb.append(sl.op().wat()).append(' ').append(sl.lane());
            case WasmInstr.AtomicFence ignored -> sb.append("atomic.fence");
        }
    }

    private static void printBlockType(
            StringBuilder sb, WasmModule module, WasmInstr.BlockType bt) {
        switch (bt) {
            case WasmInstr.BlockType.Empty e -> {}
            case WasmInstr.BlockType.Val v ->
                    sb.append(" (result ").append(formatType(module, v.type())).append(')');
            case WasmInstr.BlockType.TypeIdx t ->
                    sb.append(" (type ").append(typeLabel(module, t.typeIndex())).append(')');
        }
    }

    private static String formatType(WasmModule module, WasmValType type) {
        if (type instanceof WasmValType.Ref r) {
            if (r.nullable() && r.heapType() instanceof WasmValType.HeapType.Abstract) {
                return r.wat();
            }
            String ht = formatHeapType(module, r.heapType());
            return r.nullable() ? "(ref null " + ht + ")" : "(ref " + ht + ")";
        }
        return type.wat();
    }

    private static String formatHeapType(WasmModule module, WasmValType.HeapType ht) {
        if (ht instanceof WasmValType.HeapType.Indexed idx) {
            return typeLabel(module, idx.typeIndex());
        }
        return ht.wat();
    }

    private static String typeLabel(WasmModule module, int idx) {
        if (idx >= 0 && idx < module.flatTypes().size()) {
            WasmTypeDef.SubType st = module.typeAt(idx);
            if (st != null && st.name() != null && !st.name().isEmpty()) {
                return "$" + sanitize(st.name());
            }
        }
        return "$t" + idx;
    }

    private static String funcLabel(WasmModule module, int idx) {
        if (idx >= 0 && idx < module.totalFuncCount()) {
            String name = module.funcName(idx);
            if (name != null && !name.isEmpty()) {
                return "$" + sanitize(name);
            }
        }
        return "$f" + idx;
    }

    private static String globalLabel(WasmModule module, int idx) {
        if (idx >= 0 && idx < module.globals().size()) {
            String name = module.globals().get(idx).name();
            if (name != null && !name.isEmpty()) {
                return "$" + sanitize(name);
            }
        }
        return "$g" + idx;
    }

    private static String tagLabel(WasmModule module, int idx) {
        if (idx >= 0 && idx < module.tags().size()) {
            String name = module.tags().get(idx).name();
            if (name != null && !name.isEmpty()) {
                return "$" + sanitize(name);
            }
        }
        return "$tag" + idx;
    }

    private static String memoryLabel(WasmModule module, int idx) {
        if (idx >= 0 && idx < module.totalMemoryCount()) {
            String name = module.memoryName(idx);
            if (name != null && !name.isEmpty()) {
                return "$" + sanitize(name);
            }
        }
        return "$mem" + idx;
    }

    private static void printLimits(StringBuilder sb, WasmModule.Limits limits) {
        sb.append(' ').append(limits.minPages());
        if (limits.maxPages() >= 0) {
            sb.append(' ').append(limits.maxPages());
        }
        if (limits.shared()) {
            sb.append(" shared");
        }
    }

    private static String formatF32(float v) {
        if (Float.isNaN(v)) return "nan";
        if (v == Float.POSITIVE_INFINITY) return "inf";
        if (v == Float.NEGATIVE_INFINITY) return "-inf";
        return Float.toString(v);
    }

    private static String formatF64(double v) {
        if (Double.isNaN(v)) return "nan";
        if (v == Double.POSITIVE_INFINITY) return "inf";
        if (v == Double.NEGATIVE_INFINITY) return "-inf";
        return Double.toString(v);
    }

    private static String sanitize(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '_'
                    || c == '$'
                    || c == '.'
                    || c == '-') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.toString();
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                sb.append("\\\\");
            } else if (c == '"') {
                sb.append("\\\"");
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\r') {
                sb.append("\\r");
            } else if (c == '\t') {
                sb.append("\\t");
            } else if (c < 0x20 || c == 0x7F) {
                sb.append(String.format(java.util.Locale.ROOT, "\\%02x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String escapeBytes(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int u = b & 0xFF;
            if (u >= 0x20 && u <= 0x7E && u != '"' && u != '\\') {
                sb.append((char) u);
            } else {
                sb.append(String.format(java.util.Locale.ROOT, "\\%02x", u));
            }
        }
        return sb.toString();
    }

    /**
     * Wraps {@code module} as an {@link org.babblelang.ir.IrDumpable} for {@link
     * org.babblelang.ir.IrTier#WAT}.
     */
    public static org.babblelang.ir.IrDumpable asDumpable(WasmModule module) {
        return new org.babblelang.ir.IrDumpable() {
            @Override
            public org.babblelang.ir.IrTier tier() {
                return org.babblelang.ir.IrTier.WAT;
            }

            @Override
            public String printRaw() {
                return print(module);
            }

            @Override
            public String printCanonical(org.babblelang.ir.IrTarget target) {
                return renumber(printTarget(module, target));
            }
        };
    }

    private static final Pattern RUNTIME_INDEXED_LABEL =
            Pattern.compile("(?<![A-Za-z0-9_$.\\-])\\$(t|S_)(\\d+)(?![A-Za-z0-9_$.\\-])");

    /**
     * Renumbers the anonymous {@code $t<N>} types and {@code $S_<N>} string globals of a canonical
     * dump in order of first appearance, so a golden does not change when the shared runtime gains
     * a type or a string ({@code BIP029} {@code wat} blocks).
     */
    private static String renumber(String wat) {
        Map<String, String> labels = new HashMap<>();
        Map<String, Integer> next = new HashMap<>();
        Matcher m = RUNTIME_INDEXED_LABEL.matcher(wat);
        StringBuilder sb = new StringBuilder(wat.length());
        while (m.find()) {
            String prefix = m.group(1);
            String label =
                    labels.computeIfAbsent(
                            m.group(),
                            k -> "$" + prefix + next.merge(prefix, 1, Integer::sum).intValue());
            m.appendReplacement(sb, Matcher.quoteReplacement(label));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * Bound-method adapters ({@code C<n>_bm_<name>}) decode a dynamic call's positional and named
     * arguments; they share the method's name suffix, but a {@code fn=<name>} target leaves them
     * out so the golden shows the method's own code ({@code BIP071-I4}).
     */
    private static final Pattern BOUND_METHOD_ADAPTER = Pattern.compile("C\\d+_bm_.*");

    /**
     * Removes the indentation common to every non-blank line of {@code text}, so a scoped target
     * prints from column 0 with its nesting intact ({@code BIP071-I4}).
     */
    private static String dedent(String text) {
        List<String> lines = text.stripTrailing().lines().toList();
        int common =
                lines.stream()
                        .filter(line -> !line.isBlank())
                        .mapToInt(line -> line.length() - line.stripLeading().length())
                        .min()
                        .orElse(0);
        StringBuilder sb = new StringBuilder(text.length());
        for (String line : lines) {
            sb.append(line.isBlank() ? "" : line.substring(common)).append('\n');
        }
        return sb.toString().stripTrailing();
    }

    private static String printTarget(WasmModule module, org.babblelang.ir.IrTarget target) {
        if (target instanceof org.babblelang.ir.IrTarget.Module) {
            return print(module, true).strip();
        }
        StringBuilder sb = new StringBuilder(512);
        if (target instanceof org.babblelang.ir.IrTarget.TopLevel) {
            for (WasmModule.FuncDef fn : module.definedFuncs()) {
                if ("M0_init".equals(fn.name())) {
                    printFunc(sb, module, fn);
                    return dedent(sb.toString());
                }
            }
            throw new IllegalArgumentException("No top-level M0_init function in WAT module");
        }
        if (target instanceof org.babblelang.ir.IrTarget.Fn f) {
            String suffix = "_" + sanitize(f.name());
            for (WasmModule.FuncDef fn : module.definedFuncs()) {
                String n = fn.name();
                if (n != null
                        && !n.endsWith("_generic")
                        && !n.contains("$")
                        && !BOUND_METHOD_ADAPTER.matcher(n).matches()
                        && (n.equals(f.name()) || n.endsWith(suffix))) {
                    printFunc(sb, module, fn);
                }
            }
            if (!sb.isEmpty()) {
                return dedent(sb.toString());
            }
            throw new IllegalArgumentException("No WAT function matching: " + f.format());
        }
        if (target instanceof org.babblelang.ir.IrTarget.Method m) {
            String marker = "_" + sanitize(m.ownerName()) + "$" + sanitize(m.methodName());
            for (WasmModule.FuncDef fn : module.definedFuncs()) {
                String n = fn.name();
                if (n != null
                        && !n.endsWith("_generic")
                        && (n.endsWith(marker) || n.contains(marker + "$"))) {
                    printFunc(sb, module, fn);
                }
            }
            if (!sb.isEmpty()) {
                return dedent(sb.toString());
            }
            throw new IllegalArgumentException("No WAT method matching: " + m.format());
        }
        if (target instanceof org.babblelang.ir.IrTarget.TypeDef td) {
            String suffix = "_" + sanitize(td.name());
            for (WasmTypeDef.SubType sub : module.flatTypes()) {
                if (sub != null
                        && sub.name() != null
                        && (sub.name().equals(td.name()) || sub.name().endsWith(suffix))
                        && !sub.name().startsWith("ClassVal_")) {
                    printSubType(sb, module, sub);
                    sb.append('\n');
                }
            }
            if (!sb.isEmpty()) {
                return dedent(sb.toString());
            }
            throw new IllegalArgumentException("No WAT type matching: " + td.format());
        }
        return print(module).strip();
    }
}
