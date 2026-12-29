package org.babblelang.backend.jvm;

import static org.babblelang.backend.jvm.JvmPrimitives.*;

import java.lang.classfile.Opcode;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.ir.hir.CoerceOp;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFlagSetMeta;
import org.babblelang.ir.hir.HirIntrinsic;

/**
 * JVM bytecode emission for unboxed {@code flagset of E} operations, boxing/unboxing coercions, and
 * zero-allocation bit-scan {@code for} loops ({@code BIP082-D2}, {@code BIP082-D3}).
 */
final class JvmFlagSetEmitter {
    static final String BABBLE_FLAG_SET = RUNTIME + "BabbleFlagSet";
    private static final String BOX32_DESC =
            "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;ZI)L" + BABBLE_FLAG_SET + ";";
    private static final String BOX64_DESC =
            "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;ZJ)L" + BABBLE_FLAG_SET + ";";
    private static final String UNBOX32_DESC =
            "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)I";
    private static final String UNBOX64_DESC =
            "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)J";
    private static final String FORMAT32_DESC =
            "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;ZI)Ljava/lang/String;";
    private static final String FORMAT64_DESC =
            "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;ZJ)Ljava/lang/String;";
    private static final String BIT_TABLE_DESC =
            "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;ZZ)[Ljava/lang/Object;";

    private JvmFlagSetEmitter() {}

    /** Pushes the 4 constant schema arguments {@code (Class, enumTypeId, enumName, sparse)}. */
    static void pushSchemaArgs(JvmCodeWriter mv, String enumJvm, HirFlagSetMeta fs) {
        mv.ldc(JvmClassHierarchy.classDescOf(enumJvm));
        mv.ldc(fs.enumTypeId());
        mv.ldc(fs.enumName());
        mv.insn(fs.isSparse() ? Opcode.ICONST_1 : Opcode.ICONST_0);
    }

    /**
     * Boxes an unboxed {@code int}/{@code long} flagset already on top of the JVM operand stack.
     */
    static void emitBoxOnStack(HirEmitter emitter, HirFlagSetMeta fs) {
        MethodEmitContext ctx = emitter.ctx;
        JvmCodeWriter mv = ctx.mv;
        PrimitiveKind sk = fs.storageKind();
        int tmp = ctx.newLocal(sk);
        storeKindOn(mv, sk, tmp);
        String enumJvm = emitter.resolveEnumJvmName(fs.enumTypeId());
        pushSchemaArgs(mv, enumJvm, fs);
        loadKindOn(mv, sk, tmp);
        mv.invokestatic(
                BABBLE_FLAG_SET,
                fs.isWide() ? "box64" : "box32",
                fs.isWide() ? BOX64_DESC : BOX32_DESC);
        ctx.stackKind = PrimitiveKind.NONE;
        ctx.stackFlagSet = null;
    }

    /**
     * Boxes an unboxed {@code int}/{@code long} flagset on top of the stack using an explicit local
     * slot (for synthetic class hooks without a {@link MethodEmitContext}).
     */
    static void emitBoxOnStackRaw(
            JvmCodeWriter mv, String enumJvm, HirFlagSetMeta fs, int scratchSlot) {
        PrimitiveKind sk = fs.storageKind();
        storeKindOn(mv, sk, scratchSlot);
        pushSchemaArgs(mv, enumJvm, fs);
        loadKindOn(mv, sk, scratchSlot);
        mv.invokestatic(
                BABBLE_FLAG_SET,
                fs.isWide() ? "box64" : "box32",
                fs.isWide() ? BOX64_DESC : BOX32_DESC);
    }

    /** Boxes the raw bits of a flagset on top of the stack, without a scratch local slot. */
    static void emitBoxBits(JvmCodeWriter mv, String enumJvm, HirFlagSetMeta fs) {
        pushSchemaArgs(mv, enumJvm, fs);
        mv.invokestatic(
                BABBLE_FLAG_SET,
                "boxBits",
                "("
                        + (fs.isWide() ? "J" : "I")
                        + "Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;Z)L"
                        + BABBLE_FLAG_SET
                        + ";");
    }

    /** Unboxes a {@code BabbleFlagSet} {@code Object} already on top of the JVM operand stack. */
    static void emitUnboxOnStack(JvmCodeWriter mv, HirFlagSetMeta fs) {
        mv.ldc(fs.enumTypeId());
        mv.ldc(fs.display());
        mv.invokestatic(
                BABBLE_FLAG_SET,
                fs.isWide() ? "unbox64" : "unbox32",
                fs.isWide() ? UNBOX64_DESC : UNBOX32_DESC);
    }

    /** Emits {@link CoerceOp.BoxFlagSet}. */
    static void emitBoxFlagSet(HirEmitter emitter, HirExpr.Coerce c, CoerceOp.BoxFlagSet op) {
        MethodEmitContext ctx = emitter.ctx;
        JvmCodeWriter mv = ctx.mv;
        HirFlagSetMeta fs = op.flagSet();
        String enumJvm = emitter.resolveEnumJvmName(fs.enumTypeId());
        pushSchemaArgs(mv, enumJvm, fs);
        emitter.emitAs(c.operand(), fs.storageKind());
        mv.invokestatic(
                BABBLE_FLAG_SET,
                fs.isWide() ? "box64" : "box32",
                fs.isWide() ? BOX64_DESC : BOX32_DESC);
        ctx.stackKind = PrimitiveKind.NONE;
        ctx.stackFlagSet = null;
    }

    /** Emits {@link CoerceOp.UnboxFlagSet}. */
    static void emitUnboxFlagSet(HirEmitter emitter, HirExpr.Coerce c, CoerceOp.UnboxFlagSet op) {
        MethodEmitContext ctx = emitter.ctx;
        JvmCodeWriter mv = ctx.mv;
        HirFlagSetMeta fs = op.flagSet();
        emitter.emitBoxed(c.operand());
        ctx.line(c.meta().line());
        emitUnboxOnStack(mv, fs);
        ctx.stackKind = fs.storageKind();
        ctx.stackFlagSet = fs;
    }

    /** Emits {@link HirIntrinsic.FlagSetOp}. */
    static void emitFlagSetOp(HirEmitter emitter, HirExpr.Intrinsic in, HirIntrinsic.FlagSetOp fo) {
        MethodEmitContext ctx = emitter.ctx;
        JvmCodeWriter mv = ctx.mv;
        HirFlagSetMeta fs = fo.flagSet();
        boolean wide = fs.isWide();
        PrimitiveKind sk = fs.storageKind();
        String enumJvm = emitter.resolveEnumJvmName(fs.enumTypeId());

        switch (fo.kind()) {
            case ENUM_BIT -> {
                emitter.emitBoxed(in.receiver());
                if (fs.isSparse()) {
                    mv.checkcast(enumJvm);
                    mv.getfield(enumJvm, "f$value", wide ? "J" : "I");
                } else {
                    mv.checkcast("java/lang/Enum");
                    mv.invokevirtual("java/lang/Enum", "ordinal", "()I");
                    if (wide) {
                        int ordSlot = ctx.newLocal(PrimitiveKind.INT);
                        mv.istore(ordSlot);
                        mv.lconst_1();
                        mv.iload(ordSlot);
                        mv.insn(Opcode.LSHL);
                    } else {
                        mv.iconst_1();
                        mv.insn(Opcode.SWAP);
                        mv.insn(Opcode.ISHL);
                    }
                }
                ctx.stackKind = sk;
                ctx.stackFlagSet = fs;
            }
            case BITS -> {
                emitter.emitAs(in.receiver(), sk);
                ctx.stackKind = sk;
                ctx.stackFlagSet = null;
            }
            case SIZE -> {
                emitter.emitAs(in.receiver(), sk);
                mv.invokestatic(
                        wide ? "java/lang/Long" : "java/lang/Integer",
                        "bitCount",
                        wide ? "(J)I" : "(I)I");
                ctx.stackKind = PrimitiveKind.INT;
                ctx.stackFlagSet = null;
            }
            case FROM_BITS_TRUNCATING -> {
                emitter.emitAs(in.args().get(0), sk);
                if (wide) {
                    if (fs.allMask() != -1L) {
                        ConstantPool.pushLong(mv, fs.allMask());
                        mv.insn(Opcode.LAND);
                    }
                } else {
                    if (fs.intAllMask() != -1) {
                        ConstantPool.pushInt(mv, fs.intAllMask());
                        mv.insn(Opcode.IAND);
                    }
                }
                ctx.stackKind = sk;
                ctx.stackFlagSet = fs;
            }
            case FROM_BITS -> {
                emitter.emitAs(in.args().get(0), sk);
                int rawSlot = ctx.newLocal(sk);
                storeKindOn(mv, sk, rawSlot);
                boolean needsMaskCheck = wide ? (fs.allMask() != -1L) : (fs.intAllMask() != -1);
                if (!needsMaskCheck) {
                    pushSchemaArgs(mv, enumJvm, fs);
                    loadKindOn(mv, sk, rawSlot);
                    mv.invokestatic(
                            BABBLE_FLAG_SET,
                            wide ? "box64" : "box32",
                            wide ? BOX64_DESC : BOX32_DESC);
                } else {
                    JvmLabel invalid = new JvmLabel();
                    JvmLabel done = new JvmLabel();
                    loadKindOn(mv, sk, rawSlot);
                    if (wide) {
                        ConstantPool.pushLong(mv, ~fs.allMask());
                        mv.insn(Opcode.LAND);
                        mv.lconst_0();
                        mv.insn(Opcode.LCMP);
                        mv.ifne(invalid);
                    } else {
                        ConstantPool.pushInt(mv, ~fs.intAllMask());
                        mv.insn(Opcode.IAND);
                        mv.ifne(invalid);
                    }
                    pushSchemaArgs(mv, enumJvm, fs);
                    loadKindOn(mv, sk, rawSlot);
                    mv.invokestatic(
                            BABBLE_FLAG_SET,
                            wide ? "box64" : "box32",
                            wide ? BOX64_DESC : BOX32_DESC);
                    mv.goto_(done);
                    mv.labelBinding(invalid);
                    mv.aconst_null();
                    mv.labelBinding(done);
                }
                ctx.stackKind = PrimitiveKind.NONE;
                ctx.stackFlagSet = null;
            }
            case TO_STRING -> {
                pushSchemaArgs(mv, enumJvm, fs);
                emitter.emitAs(in.receiver(), sk);
                mv.invokestatic(
                        BABBLE_FLAG_SET,
                        wide ? "format64" : "format32",
                        wide ? FORMAT64_DESC : FORMAT32_DESC);
                ctx.stackKind = PrimitiveKind.NONE;
                ctx.stackFlagSet = null;
            }
            case HASH_CODE -> {
                emitter.emitAs(in.receiver(), sk);
                if (wide) {
                    mv.invokestatic("java/lang/Long", "hashCode", "(J)I");
                }
                ctx.stackKind = PrimitiveKind.INT;
                ctx.stackFlagSet = null;
            }
        }
    }

    /**
     * Emits a zero-allocation {@code for e in fs} bit-scan loop using {@code numberOfTrailingZeros}
     * and {@code m &= m - 1} ({@code BIP082-D3}).
     */
    static void emitForLoop(
            HirEmitter emitter,
            LoopEmitter loops,
            HirExpr.For f,
            int result,
            JvmLabel head,
            JvmLabel end) {
        MethodEmitContext c = emitter.ctx;
        JvmCodeWriter mv = c.mv;
        HirFlagSetMeta fs = f.iterable().meta().flagSet();
        boolean wide = fs.isWide();
        PrimitiveKind sk = fs.storageKind();
        String enumJvm = emitter.resolveEnumJvmName(fs.enumTypeId());

        int maskLocal = c.newLocal(sk);
        emitter.emitAs(f.iterable(), sk);
        storeKindOn(mv, sk, maskLocal);

        int tableLocal = c.newLocal();
        mv.ldc(JvmClassHierarchy.classDescOf(enumJvm));
        mv.ldc(fs.enumTypeId());
        mv.ldc(fs.enumName());
        mv.insn(wide ? Opcode.ICONST_1 : Opcode.ICONST_0);
        mv.insn(fs.isSparse() ? Opcode.ICONST_1 : Opcode.ICONST_0);
        mv.invokestatic(BABBLE_FLAG_SET, "bitTable", BIT_TABLE_DESC);
        mv.astore(tableLocal);

        mv.labelBinding(head);
        c.line(f.meta().line());
        if (wide) {
            mv.lload(maskLocal);
            mv.lconst_0();
            mv.insn(Opcode.LCMP);
            mv.ifeq(end);
        } else {
            mv.iload(maskLocal);
            mv.ifeq(end);
        }

        // tz = numberOfTrailingZeros(mask); elem = table[tz]; mask &= mask - 1
        mv.aload(tableLocal);
        if (wide) {
            mv.lload(maskLocal);
            mv.invokestatic("java/lang/Long", "numberOfTrailingZeros", "(J)I");
        } else {
            mv.iload(maskLocal);
            mv.invokestatic("java/lang/Integer", "numberOfTrailingZeros", "(I)I");
        }
        mv.aaload();

        // Advance mask BEFORE running body so `continue` jumps straight to `head`.
        if (wide) {
            mv.lload(maskLocal);
            mv.lload(maskLocal);
            mv.lconst_1();
            mv.insn(Opcode.LSUB);
            mv.insn(Opcode.LAND);
            mv.lstore(maskLocal);
        } else {
            mv.iload(maskLocal);
            mv.iload(maskLocal);
            mv.iconst_1();
            mv.insn(Opcode.ISUB);
            mv.insn(Opcode.IAND);
            mv.istore(maskLocal);
        }

        loops.emitForIterationBody(f, result, end, head, PrimitiveKind.NONE);
        mv.goto_(head);

        mv.labelBinding(end);
        c.line(f.meta().line());
        if (result >= 0) {
            mv.aload(result);
        }
        c.stackKind = PrimitiveKind.NONE;
        c.stackFlagSet = null;
    }
}
