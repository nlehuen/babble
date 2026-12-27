package org.babblelang.analysis.interop;

import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_String;
import static java.lang.constant.ConstantDescs.CD_double;
import static java.lang.constant.ConstantDescs.CD_int;
import static java.lang.constant.ConstantDescs.CD_long;
import static java.lang.constant.ConstantDescs.CD_void;
import static org.junit.jupiter.api.Assertions.*;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.ConvertInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.OperatorInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** Unit tests for {@link BytecodeDataflowAnalyzer} and {@link JvmDescriptors}. */
class BytecodeDataflowAnalyzerTestCase {

    private record SlotVal(int size, String tag) {
        static final SlotVal EMPTY = new SlotVal(1, "empty");
        static final SlotVal S1 = new SlotVal(1, "s1");
        static final SlotVal S2 = new SlotVal(2, "s2");
    }

    private static final BytecodeDataflowAnalyzer.ValueLattice<SlotVal> SIMPLE_LATTICE =
            new BytecodeDataflowAnalyzer.ValueLattice<>() {
                @Override
                public int sizeOf(SlotVal value) {
                    return value.size();
                }

                @Override
                public SlotVal newParameterValue(
                        boolean isInstanceMethod, int local, ClassDesc type) {
                    return new SlotVal(JvmDescriptors.slotSize(type), "p" + local);
                }

                @Override
                public SlotVal newEmptyValue(int local) {
                    return SlotVal.EMPTY;
                }

                @Override
                public SlotVal newValue(ClassDesc type) {
                    return type == null
                            ? SlotVal.EMPTY
                            : new SlotVal(Math.max(1, JvmDescriptors.slotSize(type)), "v");
                }

                @Override
                public SlotVal newOperation(Instruction insn) {
                    if (insn instanceof ConstantInstruction ci) {
                        int sz =
                                (ci.typeKind() == java.lang.classfile.TypeKind.LONG
                                                || ci.typeKind()
                                                        == java.lang.classfile.TypeKind.DOUBLE)
                                        ? 2
                                        : 1;
                        return new SlotVal(sz, "c:" + ci.constantValue());
                    }
                    if (insn instanceof FieldInstruction fi) {
                        return new SlotVal(JvmDescriptors.slotSize(fi.typeSymbol()), "f");
                    }
                    return SlotVal.S1;
                }

                @Override
                public SlotVal copyOperation(Instruction insn, SlotVal value) {
                    return value;
                }

                @Override
                public SlotVal unaryOperation(Instruction insn, SlotVal value) {
                    if (insn instanceof ConvertInstruction ci) {
                        int sz =
                                (ci.toType() == java.lang.classfile.TypeKind.LONG
                                                || ci.toType()
                                                        == java.lang.classfile.TypeKind.DOUBLE)
                                        ? 2
                                        : 1;
                        return sz == 2 ? SlotVal.S2 : SlotVal.S1;
                    }
                    if (insn instanceof OperatorInstruction oi
                            && (oi.opcode() == Opcode.LNEG || oi.opcode() == Opcode.DNEG)) {
                        return SlotVal.S2;
                    }
                    return SlotVal.S1;
                }

                @Override
                public SlotVal binaryOperation(Instruction insn, SlotVal value1, SlotVal value2) {
                    if (insn instanceof OperatorInstruction oi
                            && (oi.opcode() == Opcode.LADD || oi.opcode() == Opcode.DADD)) {
                        return SlotVal.S2;
                    }
                    return SlotVal.S1;
                }

                @Override
                public SlotVal ternaryOperation(
                        Instruction insn, SlotVal value1, SlotVal value2, SlotVal value3) {
                    return null;
                }

                @Override
                public SlotVal naryOperation(Instruction insn, List<SlotVal> values) {
                    if (insn instanceof InvokeInstruction ii) {
                        ClassDesc ret = ii.typeSymbol().returnType();
                        if (CD_void.equals(ret)) return null;
                        return JvmDescriptors.slotSize(ret) == 2 ? SlotVal.S2 : SlotVal.S1;
                    }
                    return SlotVal.S1;
                }

                @Override
                public SlotVal merge(SlotVal v1, SlotVal v2) {
                    if (v1.equals(v2)) return v1;
                    return new SlotVal(v1.size() == v2.size() ? v1.size() : 1, "merged");
                }
            };

    private static BytecodeDataflowAnalyzer.AnalyzedCode<SlotVal> analyzeBody(
            String desc, Consumer<CodeBuilder> body) throws Exception {
        byte[] bytes =
                ClassFile.of()
                        .build(
                                ClassDesc.of("test", "Synthetic"),
                                cb ->
                                        cb.withMethodBody(
                                                "m",
                                                MethodTypeDesc.ofDescriptor(desc),
                                                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                                body));
        ClassModel cm = ClassFile.of().parse(bytes);
        MethodModel mm = cm.methods().getFirst();
        CodeModel code = mm.code().orElseThrow();
        return new BytecodeDataflowAnalyzer<>(SIMPLE_LATTICE).analyze("test/Synthetic", mm, code);
    }

    @Test
    void stackOpsAndCategory2DupVariants() throws Exception {
        // Exercises POP, POP2 (cat1 & cat2), DUP, DUP_X1, DUP_X2 (forms 1 & 2),
        // DUP2 (forms 1 & 2), DUP2_X1 (forms 1 & 2), DUP2_X2 (forms 1-4), SWAP.
        var res =
                analyzeBody(
                        "(IJ)V",
                        cb -> {
                            // POP, DUP, SWAP, DUP_X1
                            cb.iload(0).dup().swap().dup_x1().pop().pop().pop();
                            // POP2 on cat1 pair and cat2
                            cb.iload(0).iload(0).pop2();
                            cb.lload(1).pop2();
                            // DUP_X2 form 1 (cat1, cat1, cat1) and form 2 (cat2, cat1)
                            cb.iload(0).iload(0).iload(0).dup_x2().pop2().pop2();
                            cb.lload(1).iload(0).dup_x2().pop().pop2().pop();
                            // DUP2 form 1 (cat1, cat1) and form 2 (cat2)
                            cb.iload(0).iload(0).dup2().pop2().pop2();
                            cb.lload(1).dup2().pop2().pop2();
                            // DUP2_X1 form 1 (cat1, cat1, cat1) and form 2 (cat1, cat2)
                            cb.iload(0).iload(0).iload(0).dup2_x1().pop2().pop().pop2();
                            cb.iload(0).lload(1).dup2_x1().pop2().pop().pop2();
                            // DUP2_X2 form 1 (c1,c1,c1,c1), form 2 (c1,c1,c2), form 3 (c2,c1,c1),
                            // form 4 (c2,c2)
                            cb.iload(0).iload(0).iload(0).iload(0).dup2_x2().pop2().pop2().pop2();
                            cb.iload(0).iload(0).lload(1).dup2_x2().pop2().pop2().pop2();
                            cb.lload(1).iload(0).iload(0).dup2_x2().pop2().pop2().pop2();
                            cb.lload(1).lload(1).dup2_x2().pop2().pop2().pop2();
                            cb.return_();
                        });
        assertNotNull(res.frames()[0]);
    }

    @Test
    void switchesExceptionHandlersAndCategory2LocalClobbering() throws Exception {
        var res =
                analyzeBody(
                        "(IJD)I",
                        cb -> {
                            Label tryStart = cb.newLabel();
                            Label tryEnd = cb.newLabel();
                            Label handler = cb.newLabel();
                            Label l1 = cb.newLabel();
                            Label l2 = cb.newLabel();
                            Label def = cb.newLabel();
                            cb.exceptionCatch(
                                    tryStart, tryEnd, handler, ClassDesc.of("java.lang.Exception"));
                            cb.labelBinding(tryStart);
                            // Store cat-2 into slot 5, then overwrite slot 6 to clobber half-slot 5
                            cb.lload(1).lstore(5);
                            cb.iload(0).istore(6);
                            cb.dload(3).dstore(5);
                            cb.iload(0)
                                    .tableswitch(
                                            0,
                                            1,
                                            def,
                                            List.of(SwitchCase.of(0, l1), SwitchCase.of(1, l2)));
                            cb.labelBinding(l1);
                            cb.iload(0).lookupswitch(def, List.of(SwitchCase.of(10, l2)));
                            cb.labelBinding(l2);
                            cb.iinc(0, 1);
                            cb.labelBinding(def);
                            cb.labelBinding(tryEnd);
                            cb.iload(0).ireturn();
                            cb.labelBinding(handler);
                            cb.pop().iconst_0().ireturn();
                        });
        assertTrue(res.elements().length > 0);
        // Verify handler frame received a non-null frame
        boolean sawNonNull = false;
        for (var f : res.frames()) {
            if (f != null) sawNonNull = true;
        }
        assertTrue(sawNonNull);
    }

    @Test
    void descriptorsHelpersCoverPrimitivesArraysAndMethods() throws Exception {
        assertEquals("java/lang/String", JvmDescriptors.internalName(String.class));
        assertEquals("[I", JvmDescriptors.internalName(int[].class));
        assertEquals("I", JvmDescriptors.descriptor(int.class));
        assertEquals("V", JvmDescriptors.descriptor(void.class));
        assertEquals("Z", JvmDescriptors.descriptor(boolean.class));
        assertEquals("J", JvmDescriptors.descriptor(long.class));
        assertEquals("D", JvmDescriptors.descriptor(double.class));
        assertEquals("B", JvmDescriptors.descriptor(byte.class));
        assertEquals("C", JvmDescriptors.descriptor(char.class));
        assertEquals("S", JvmDescriptors.descriptor(short.class));
        assertEquals("F", JvmDescriptors.descriptor(float.class));
        assertEquals("[[I", JvmDescriptors.descriptor(int[][].class));
        assertEquals("[Ljava/lang/String;", JvmDescriptors.descriptor(String[].class));
        assertEquals("Ljava/lang/String;", JvmDescriptors.descriptor(String.class));
        assertEquals(
                "(II)Ljava/lang/String;",
                JvmDescriptors.methodDescriptor(
                        String.class.getMethod("substring", int.class, int.class)));
        assertEquals(
                "(Ljava/lang/String;)V",
                JvmDescriptors.constructorDescriptor(String.class.getConstructor(String.class)));
        assertEquals(0, JvmDescriptors.parameterCount("()V"));
        assertEquals(1, JvmDescriptors.parameterCount("(I)V"));
        assertEquals(
                5, JvmDescriptors.parameterCount("(I[Ljava/lang/String;[[DJZ)Ljava/lang/Object;"));
        assertEquals(0, JvmDescriptors.slotSize(CD_void));
        assertEquals(1, JvmDescriptors.slotSize(CD_int));
        assertEquals(2, JvmDescriptors.slotSize(CD_long));
        assertEquals(2, JvmDescriptors.slotSize(CD_double));
        assertNull(JvmDescriptors.internalNameOf(CD_int));
        assertNull(JvmDescriptors.internalNameOf(null));
        assertEquals("java/lang/Object", JvmDescriptors.internalNameOf(CD_Object));
        assertEquals("java/lang/String", JvmDescriptors.internalNameOf(CD_String));
        assertEquals("[I", JvmDescriptors.internalNameOf(CD_int.arrayType()));
        assertNotNull(
                BytecodeEffectAnalyzer.findReflectedMethod(
                        String.class, "substring", "(II)Ljava/lang/String;"));
        assertNull(
                BytecodeEffectAnalyzer.findReflectedMethod(
                        String.class, "substring", "(III)Ljava/lang/String;"));
        assertNotNull(
                BytecodeEffectAnalyzer.findReflectedConstructor(
                        String.class, "(Ljava/lang/String;)V"));
        assertNull(
                BytecodeEffectAnalyzer.findReflectedConstructor(
                        String.class, "(Ljava/lang/String;II)V"));
    }

    @Test
    void concurrentLoadClassModelReadsUtf8Safely() throws Exception {
        // Guard against JDK 25 ClassReaderImpl/Utf8EntryImpl non-volatile lazy-decoding races
        // when multiple threads inspect the same class simultaneously.
        List<String> targets =
                List.of(
                        "java/net/Socket",
                        "java/net/ServerSocket",
                        "java/io/InputStream",
                        "java/io/OutputStream",
                        "java/lang/String");
        int threads = 16;
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(threads)) {
            var latch = new java.util.concurrent.CountDownLatch(1);
            List<java.util.concurrent.Future<Integer>> futures = new java.util.ArrayList<>();
            for (int t = 0; t < threads; t++) {
                futures.add(
                        pool.submit(() -> {
                            latch.await();
                            int count = 0;
                            for (int round = 0; round < 5; round++) {
                                for (String target : targets) {
                                    ClassModel cm =
                                            BytecodeEffectAnalyzer.loadClassModel(target, null);
                                    assertNotNull(cm);
                                    for (MethodModel mm : cm.methods()) {
                                        assertNotNull(mm.methodName().stringValue());
                                        assertNotNull(mm.methodType().stringValue());
                                        count++;
                                    }
                                }
                            }
                            return count;
                        }));
            }
            latch.countDown();
            for (var f : futures) {
                assertTrue(f.get() > 0);
            }
        }
    }
}
