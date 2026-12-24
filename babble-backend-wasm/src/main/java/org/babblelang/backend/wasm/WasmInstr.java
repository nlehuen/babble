package org.babblelang.backend.wasm;

import java.util.List;
import java.util.Objects;

/**
 * Compact WebAssembly 3.0 instruction IR shared by {@link WasmWriter}, {@link WatPrinter}, and
 * {@link WasmVerifier} ({@code BIP025-I0}, {@code BIP025-D2}).
 */
public sealed interface WasmInstr
        permits WasmInstr.Simple,
                WasmInstr.I32Const,
                WasmInstr.I64Const,
                WasmInstr.F32Const,
                WasmInstr.F64Const,
                WasmInstr.Idx,
                WasmInstr.Idx2,
                WasmInstr.Block,
                WasmInstr.TryTable,
                WasmInstr.BrTable,
                WasmInstr.RefNull,
                WasmInstr.RefTypeOp,
                WasmInstr.BrOnCast,
                WasmInstr.SelectTyped,
                WasmInstr.MemOp,
                WasmInstr.V128Const,
                WasmInstr.V128Shuffle,
                WasmInstr.SimdLane,
                WasmInstr.AtomicFence {

    /**
     * Block result signature: empty ({@code 0x40}), single value type, or concrete func type index.
     */
    sealed interface BlockType permits BlockType.Empty, BlockType.Val, BlockType.TypeIdx {
        record Empty() implements BlockType {}

        record Val(WasmValType type) implements BlockType {
            public Val {
                Objects.requireNonNull(type, "type");
            }
        }

        record TypeIdx(int typeIndex) implements BlockType {
            public TypeIdx {
                if (typeIndex < 0) {
                    throw new IllegalArgumentException("Negative block type index: " + typeIndex);
                }
            }
        }

        Empty EMPTY = new Empty();

        static BlockType of(WasmValType type) {
            return type == null ? EMPTY : new Val(type);
        }
    }

    enum BlockKind {
        BLOCK(0x02, "block"),
        LOOP(0x03, "loop"),
        IF(0x04, "if");

        private final int opcode;
        private final String wat;

        BlockKind(int opcode, String wat) {
            this.opcode = opcode;
            this.wat = wat;
        }

        public int opcode() {
            return opcode;
        }

        public String wat() {
            return wat;
        }
    }

    enum CatchKind {
        CATCH(0x00, "catch"),
        CATCH_REF(0x01, "catch_ref"),
        CATCH_ALL(0x02, "catch_all"),
        CATCH_ALL_REF(0x03, "catch_all_ref");

        private final int opcode;
        private final String wat;

        CatchKind(int opcode, String wat) {
            this.opcode = opcode;
            this.wat = wat;
        }

        public int opcode() {
            return opcode;
        }

        public String wat() {
            return wat;
        }

        public boolean hasTag() {
            return this == CATCH || this == CATCH_REF;
        }
    }

    record CatchClause(CatchKind kind, int tagIndex, int labelIndex) {
        public CatchClause {
            Objects.requireNonNull(kind, "kind");
        }

        public static CatchClause catchTag(int tagIndex, int labelIndex) {
            return new CatchClause(CatchKind.CATCH, tagIndex, labelIndex);
        }

        public static CatchClause catchRefTag(int tagIndex, int labelIndex) {
            return new CatchClause(CatchKind.CATCH_REF, tagIndex, labelIndex);
        }

        public static CatchClause catchAllRef(int labelIndex) {
            return new CatchClause(CatchKind.CATCH_ALL_REF, 0, labelIndex);
        }
    }

    /** Zero-immediate opcodes (standard, 0xFB GC, and 0xFC saturating conversions). */
    enum SimpleOp {
        UNREACHABLE(0, 0x00, "unreachable"),
        NOP(0, 0x01, "nop"),
        ELSE(0, 0x05, "else"),
        END(0, 0x0B, "end"),
        THROW_REF(0, 0x0A, "throw_ref"),
        RETURN(0, 0x0F, "return"),
        DROP(0, 0x1A, "drop"),
        SELECT(0, 0x1B, "select"),
        // i32 comparisons
        I32_EQZ(0, 0x45, "i32.eqz"),
        I32_EQ(0, 0x46, "i32.eq"),
        I32_NE(0, 0x47, "i32.ne"),
        I32_LT_S(0, 0x48, "i32.lt_s"),
        I32_LT_U(0, 0x49, "i32.lt_u"),
        I32_GT_S(0, 0x4A, "i32.gt_s"),
        I32_GT_U(0, 0x4B, "i32.gt_u"),
        I32_LE_S(0, 0x4C, "i32.le_s"),
        I32_LE_U(0, 0x4D, "i32.le_u"),
        I32_GE_S(0, 0x4E, "i32.ge_s"),
        I32_GE_U(0, 0x4F, "i32.ge_u"),
        // i64 comparisons
        I64_EQZ(0, 0x50, "i64.eqz"),
        I64_EQ(0, 0x51, "i64.eq"),
        I64_NE(0, 0x52, "i64.ne"),
        I64_LT_S(0, 0x53, "i64.lt_s"),
        I64_LT_U(0, 0x54, "i64.lt_u"),
        I64_GT_S(0, 0x55, "i64.gt_s"),
        I64_GT_U(0, 0x56, "i64.gt_u"),
        I64_LE_S(0, 0x57, "i64.le_s"),
        I64_LE_U(0, 0x58, "i64.le_u"),
        I64_GE_S(0, 0x59, "i64.ge_s"),
        I64_GE_U(0, 0x5A, "i64.ge_u"),
        // f32 comparisons
        F32_EQ(0, 0x5B, "f32.eq"),
        F32_NE(0, 0x5C, "f32.ne"),
        F32_LT(0, 0x5D, "f32.lt"),
        F32_GT(0, 0x5E, "f32.gt"),
        F32_LE(0, 0x5F, "f32.le"),
        F32_GE(0, 0x60, "f32.ge"),
        // f64 comparisons
        F64_EQ(0, 0x61, "f64.eq"),
        F64_NE(0, 0x62, "f64.ne"),
        F64_LT(0, 0x63, "f64.lt"),
        F64_GT(0, 0x64, "f64.gt"),
        F64_LE(0, 0x65, "f64.le"),
        F64_GE(0, 0x66, "f64.ge"),
        // i32 arithmetic & bitwise
        I32_CLZ(0, 0x67, "i32.clz"),
        I32_CTZ(0, 0x68, "i32.ctz"),
        I32_POPCNT(0, 0x69, "i32.popcnt"),
        I32_ADD(0, 0x6A, "i32.add"),
        I32_SUB(0, 0x6B, "i32.sub"),
        I32_MUL(0, 0x6C, "i32.mul"),
        I32_DIV_S(0, 0x6D, "i32.div_s"),
        I32_DIV_U(0, 0x6E, "i32.div_u"),
        I32_REM_S(0, 0x6F, "i32.rem_s"),
        I32_REM_U(0, 0x70, "i32.rem_u"),
        I32_AND(0, 0x71, "i32.and"),
        I32_OR(0, 0x72, "i32.or"),
        I32_XOR(0, 0x73, "i32.xor"),
        I32_SHL(0, 0x74, "i32.shl"),
        I32_SHR_S(0, 0x75, "i32.shr_s"),
        I32_SHR_U(0, 0x76, "i32.shr_u"),
        I32_ROTL(0, 0x77, "i32.rotl"),
        I32_ROTR(0, 0x78, "i32.rotr"),
        // i64 arithmetic & bitwise
        I64_CLZ(0, 0x79, "i64.clz"),
        I64_CTZ(0, 0x7A, "i64.ctz"),
        I64_POPCNT(0, 0x7B, "i64.popcnt"),
        I64_ADD(0, 0x7C, "i64.add"),
        I64_SUB(0, 0x7D, "i64.sub"),
        I64_MUL(0, 0x7E, "i64.mul"),
        I64_DIV_S(0, 0x7F, "i64.div_s"),
        I64_DIV_U(0, 0x80, "i64.div_u"),
        I64_REM_S(0, 0x81, "i64.rem_s"),
        I64_REM_U(0, 0x82, "i64.rem_u"),
        I64_AND(0, 0x83, "i64.and"),
        I64_OR(0, 0x84, "i64.or"),
        I64_XOR(0, 0x85, "i64.xor"),
        I64_SHL(0, 0x86, "i64.shl"),
        I64_SHR_S(0, 0x87, "i64.shr_s"),
        I64_SHR_U(0, 0x88, "i64.shr_u"),
        I64_ROTL(0, 0x89, "i64.rotl"),
        I64_ROTR(0, 0x8A, "i64.rotr"),
        // f32 arithmetic
        F32_ABS(0, 0x8B, "f32.abs"),
        F32_NEG(0, 0x8C, "f32.neg"),
        F32_CEIL(0, 0x8D, "f32.ceil"),
        F32_FLOOR(0, 0x8E, "f32.floor"),
        F32_TRUNC(0, 0x8F, "f32.trunc"),
        F32_NEAREST(0, 0x90, "f32.nearest"),
        F32_SQRT(0, 0x91, "f32.sqrt"),
        F32_ADD(0, 0x92, "f32.add"),
        F32_SUB(0, 0x93, "f32.sub"),
        F32_MUL(0, 0x94, "f32.mul"),
        F32_DIV(0, 0x95, "f32.div"),
        F32_MIN(0, 0x96, "f32.min"),
        F32_MAX(0, 0x97, "f32.max"),
        F32_COPYSIGN(0, 0x98, "f32.copysign"),
        // f64 arithmetic
        F64_ABS(0, 0x99, "f64.abs"),
        F64_NEG(0, 0x9A, "f64.neg"),
        F64_CEIL(0, 0x9B, "f64.ceil"),
        F64_FLOOR(0, 0x9C, "f64.floor"),
        F64_TRUNC(0, 0x9D, "f64.trunc"),
        F64_NEAREST(0, 0x9E, "f64.nearest"),
        F64_SQRT(0, 0x9F, "f64.sqrt"),
        F64_ADD(0, 0xA0, "f64.add"),
        F64_SUB(0, 0xA1, "f64.sub"),
        F64_MUL(0, 0xA2, "f64.mul"),
        F64_DIV(0, 0xA3, "f64.div"),
        F64_MIN(0, 0xA4, "f64.min"),
        F64_MAX(0, 0xA5, "f64.max"),
        F64_COPYSIGN(0, 0xA6, "f64.copysign"),
        // Conversions & reinterpretations
        I32_WRAP_I64(0, 0xA7, "i32.wrap_i64"),
        I64_EXTEND_I32_S(0, 0xAC, "i64.extend_i32_s"),
        I64_EXTEND_I32_U(0, 0xAD, "i64.extend_i32_u"),
        F32_CONVERT_I32_S(0, 0xB2, "f32.convert_i32_s"),
        F32_CONVERT_I64_S(0, 0xB4, "f32.convert_i64_s"),
        F32_DEMOTE_F64(0, 0xB6, "f32.demote_f64"),
        F64_CONVERT_I32_S(0, 0xB7, "f64.convert_i32_s"),
        F64_CONVERT_I64_S(0, 0xB9, "f64.convert_i64_s"),
        F64_PROMOTE_F32(0, 0xBB, "f64.promote_f32"),
        I32_REINTERPRET_F32(0, 0xBC, "i32.reinterpret_f32"),
        I64_REINTERPRET_F64(0, 0xBD, "i64.reinterpret_f64"),
        F32_REINTERPRET_I32(0, 0xBE, "f32.reinterpret_i32"),
        F64_REINTERPRET_I64(0, 0xBF, "f64.reinterpret_i64"),
        I32_EXTEND8_S(0, 0xC0, "i32.extend8_s"),
        I32_EXTEND16_S(0, 0xC1, "i32.extend16_s"),
        // Reference ops
        REF_IS_NULL(0, 0xD1, "ref.is_null"),
        REF_EQ(0, 0xD3, "ref.eq"),
        REF_AS_NON_NULL(0, 0xD4, "ref.as_non_null"),
        // GC zero-immediate ops (0xFB prefix)
        ARRAY_LEN(0xFB, 0x0F, "array.len"),
        ANY_CONVERT_EXTERN(0xFB, 0x1A, "any.convert_extern"),
        EXTERN_CONVERT_ANY(0xFB, 0x1B, "extern.convert_any"),
        REF_I31(0xFB, 0x1C, "ref.i31"),
        I31_GET_S(0xFB, 0x1D, "i31.get_s"),
        I31_GET_U(0xFB, 0x1E, "i31.get_u"),
        // Saturating float-to-int truncations (0xFC prefix; match Java (int)/(long) casts!)
        I32_TRUNC_SAT_F32_S(0xFC, 0x00, "i32.trunc_sat_f32_s"),
        I32_TRUNC_SAT_F64_S(0xFC, 0x02, "i32.trunc_sat_f64_s"),
        I64_TRUNC_SAT_F32_S(0xFC, 0x04, "i64.trunc_sat_f32_s"),
        I64_TRUNC_SAT_F64_S(0xFC, 0x06, "i64.trunc_sat_f64_s"),
        // Fixed-Width 128-bit SIMD zero-immediate ops (0xFD prefix; BIP089-D3)
        I8X16_SWIZZLE(0xFD, 0x0E, "i8x16.swizzle"),
        I8X16_SPLAT(0xFD, 0x0F, "i8x16.splat"),
        I16X8_SPLAT(0xFD, 0x10, "i16x8.splat"),
        I32X4_SPLAT(0xFD, 0x11, "i32x4.splat"),
        I64X2_SPLAT(0xFD, 0x12, "i64x2.splat"),
        F32X4_SPLAT(0xFD, 0x13, "f32x4.splat"),
        F64X2_SPLAT(0xFD, 0x14, "f64x2.splat"),
        I8X16_EQ(0xFD, 0x23, "i8x16.eq"),
        I8X16_NE(0xFD, 0x24, "i8x16.ne"),
        I8X16_LT_S(0xFD, 0x25, "i8x16.lt_s"),
        I8X16_LT_U(0xFD, 0x26, "i8x16.lt_u"),
        I8X16_GT_S(0xFD, 0x27, "i8x16.gt_s"),
        I8X16_GT_U(0xFD, 0x28, "i8x16.gt_u"),
        I8X16_LE_S(0xFD, 0x29, "i8x16.le_s"),
        I8X16_LE_U(0xFD, 0x2A, "i8x16.le_u"),
        I8X16_GE_S(0xFD, 0x2B, "i8x16.ge_s"),
        I8X16_GE_U(0xFD, 0x2C, "i8x16.ge_u"),
        I16X8_EQ(0xFD, 0x2D, "i16x8.eq"),
        I16X8_NE(0xFD, 0x2E, "i16x8.ne"),
        I32X4_EQ(0xFD, 0x37, "i32x4.eq"),
        I32X4_NE(0xFD, 0x38, "i32x4.ne"),
        F32X4_EQ(0xFD, 0x41, "f32x4.eq"),
        F32X4_NE(0xFD, 0x42, "f32x4.ne"),
        F32X4_LT(0xFD, 0x43, "f32x4.lt"),
        F32X4_GT(0xFD, 0x44, "f32x4.gt"),
        F32X4_LE(0xFD, 0x45, "f32x4.le"),
        F32X4_GE(0xFD, 0x46, "f32x4.ge"),
        F64X2_EQ(0xFD, 0x47, "f64x2.eq"),
        F64X2_NE(0xFD, 0x48, "f64x2.ne"),
        F64X2_LT(0xFD, 0x49, "f64x2.lt"),
        F64X2_GT(0xFD, 0x4A, "f64x2.gt"),
        F64X2_LE(0xFD, 0x4B, "f64x2.le"),
        F64X2_GE(0xFD, 0x4C, "f64x2.ge"),
        V128_NOT(0xFD, 0x4D, "v128.not"),
        V128_AND(0xFD, 0x4E, "v128.and"),
        V128_ANDNOT(0xFD, 0x4F, "v128.andnot"),
        V128_OR(0xFD, 0x50, "v128.or"),
        V128_XOR(0xFD, 0x51, "v128.xor"),
        V128_BITSELECT(0xFD, 0x52, "v128.bitselect"),
        V128_ANY_TRUE(0xFD, 0x53, "v128.any_true"),
        F32X4_DEMOTE_F64X2_ZERO(0xFD, 0x5E, "f32x4.demote_f64x2_zero"),
        F64X2_PROMOTE_LOW_F32X4(0xFD, 0x5F, "f64x2.promote_low_f32x4"),
        I8X16_ABS(0xFD, 0x60, "i8x16.abs"),
        I8X16_NEG(0xFD, 0x61, "i8x16.neg"),
        I8X16_ALL_TRUE(0xFD, 0x63, "i8x16.all_true"),
        I8X16_BITMASK(0xFD, 0x64, "i8x16.bitmask"),
        F32X4_CEIL(0xFD, 0x67, "f32x4.ceil"),
        F32X4_FLOOR(0xFD, 0x68, "f32x4.floor"),
        F32X4_TRUNC(0xFD, 0x69, "f32x4.trunc"),
        F32X4_NEAREST(0xFD, 0x6A, "f32x4.nearest"),
        I8X16_SHL(0xFD, 0x6B, "i8x16.shl"),
        I8X16_SHR_S(0xFD, 0x6C, "i8x16.shr_s"),
        I8X16_SHR_U(0xFD, 0x6D, "i8x16.shr_u"),
        I8X16_ADD(0xFD, 0x6E, "i8x16.add"),
        I8X16_SUB(0xFD, 0x71, "i8x16.sub"),
        F64X2_CEIL(0xFD, 0x74, "f64x2.ceil"),
        F64X2_FLOOR(0xFD, 0x75, "f64x2.floor"),
        I8X16_MIN_S(0xFD, 0x76, "i8x16.min_s"),
        I8X16_MIN_U(0xFD, 0x77, "i8x16.min_u"),
        I8X16_MAX_S(0xFD, 0x78, "i8x16.max_s"),
        I8X16_MAX_U(0xFD, 0x79, "i8x16.max_u"),
        F64X2_TRUNC(0xFD, 0x7A, "f64x2.trunc"),
        I16X8_EXTADD_PAIRWISE_I8X16_S(0xFD, 0x7C, "i16x8.extadd_pairwise_i8x16_s"),
        I16X8_EXTADD_PAIRWISE_I8X16_U(0xFD, 0x7D, "i16x8.extadd_pairwise_i8x16_u"),
        I32X4_EXTADD_PAIRWISE_I16X8_S(0xFD, 0x7E, "i32x4.extadd_pairwise_i16x8_s"),
        I32X4_EXTADD_PAIRWISE_I16X8_U(0xFD, 0x7F, "i32x4.extadd_pairwise_i16x8_u"),
        I16X8_ABS(0xFD, 0x80, "i16x8.abs"),
        I16X8_NEG(0xFD, 0x81, "i16x8.neg"),
        I16X8_ALL_TRUE(0xFD, 0x83, "i16x8.all_true"),
        I16X8_BITMASK(0xFD, 0x84, "i16x8.bitmask"),
        I16X8_EXTEND_LOW_I8X16_S(0xFD, 0x87, "i16x8.extend_low_i8x16_s"),
        I16X8_EXTEND_HIGH_I8X16_S(0xFD, 0x88, "i16x8.extend_high_i8x16_s"),
        I16X8_EXTEND_LOW_I8X16_U(0xFD, 0x89, "i16x8.extend_low_i8x16_u"),
        I16X8_EXTEND_HIGH_I8X16_U(0xFD, 0x8A, "i16x8.extend_high_i8x16_u"),
        I16X8_SHL(0xFD, 0x8B, "i16x8.shl"),
        I16X8_SHR_S(0xFD, 0x8C, "i16x8.shr_s"),
        I16X8_SHR_U(0xFD, 0x8D, "i16x8.shr_u"),
        I16X8_ADD(0xFD, 0x8E, "i16x8.add"),
        I16X8_SUB(0xFD, 0x91, "i16x8.sub"),
        F64X2_NEAREST(0xFD, 0x94, "f64x2.nearest"),
        I16X8_MUL(0xFD, 0x95, "i16x8.mul"),
        I16X8_EXTMUL_LOW_I8X16_S(0xFD, 0x9C, "i16x8.extmul_low_i8x16_s"),
        I16X8_EXTMUL_HIGH_I8X16_S(0xFD, 0x9D, "i16x8.extmul_high_i8x16_s"),
        I16X8_EXTMUL_LOW_I8X16_U(0xFD, 0x9E, "i16x8.extmul_low_i8x16_u"),
        I16X8_EXTMUL_HIGH_I8X16_U(0xFD, 0x9F, "i16x8.extmul_high_i8x16_u"),
        I32X4_ABS(0xFD, 0xA0, "i32x4.abs"),
        I32X4_NEG(0xFD, 0xA1, "i32x4.neg"),
        I32X4_ALL_TRUE(0xFD, 0xA3, "i32x4.all_true"),
        I32X4_BITMASK(0xFD, 0xA4, "i32x4.bitmask"),
        I32X4_EXTEND_LOW_I16X8_S(0xFD, 0xA7, "i32x4.extend_low_i16x8_s"),
        I32X4_EXTEND_HIGH_I16X8_S(0xFD, 0xA8, "i32x4.extend_high_i16x8_s"),
        I32X4_EXTEND_LOW_I16X8_U(0xFD, 0xA9, "i32x4.extend_low_i16x8_u"),
        I32X4_EXTEND_HIGH_I16X8_U(0xFD, 0xAA, "i32x4.extend_high_i16x8_u"),
        I32X4_SHL(0xFD, 0xAB, "i32x4.shl"),
        I32X4_SHR_S(0xFD, 0xAC, "i32x4.shr_s"),
        I32X4_SHR_U(0xFD, 0xAD, "i32x4.shr_u"),
        I32X4_ADD(0xFD, 0xAE, "i32x4.add"),
        I32X4_SUB(0xFD, 0xB1, "i32x4.sub"),
        I32X4_MUL(0xFD, 0xB5, "i32x4.mul"),
        I32X4_DOT_I16X8_S(0xFD, 0xBA, "i32x4.dot_i16x8_s"),
        I32X4_EXTMUL_LOW_I16X8_S(0xFD, 0xBC, "i32x4.extmul_low_i16x8_s"),
        I32X4_EXTMUL_HIGH_I16X8_S(0xFD, 0xBD, "i32x4.extmul_high_i16x8_s"),
        I32X4_EXTMUL_LOW_I16X8_U(0xFD, 0xBE, "i32x4.extmul_low_i16x8_u"),
        I32X4_EXTMUL_HIGH_I16X8_U(0xFD, 0xBF, "i32x4.extmul_high_i16x8_u"),
        I64X2_ABS(0xFD, 0xC0, "i64x2.abs"),
        I64X2_NEG(0xFD, 0xC1, "i64x2.neg"),
        I64X2_ALL_TRUE(0xFD, 0xC3, "i64x2.all_true"),
        I64X2_BITMASK(0xFD, 0xC4, "i64x2.bitmask"),
        I64X2_EXTEND_LOW_I32X4_S(0xFD, 0xC7, "i64x2.extend_low_i32x4_s"),
        I64X2_EXTEND_HIGH_I32X4_S(0xFD, 0xC8, "i64x2.extend_high_i32x4_s"),
        I64X2_EXTEND_LOW_I32X4_U(0xFD, 0xC9, "i64x2.extend_low_i32x4_u"),
        I64X2_EXTEND_HIGH_I32X4_U(0xFD, 0xCA, "i64x2.extend_high_i32x4_u"),
        I64X2_SHL(0xFD, 0xCB, "i64x2.shl"),
        I64X2_SHR_S(0xFD, 0xCC, "i64x2.shr_s"),
        I64X2_SHR_U(0xFD, 0xCD, "i64x2.shr_u"),
        I64X2_ADD(0xFD, 0xCE, "i64x2.add"),
        I64X2_SUB(0xFD, 0xD1, "i64x2.sub"),
        I64X2_MUL(0xFD, 0xD5, "i64x2.mul"),
        F32X4_ABS(0xFD, 0xE0, "f32x4.abs"),
        F32X4_NEG(0xFD, 0xE1, "f32x4.neg"),
        F32X4_SQRT(0xFD, 0xE3, "f32x4.sqrt"),
        F32X4_ADD(0xFD, 0xE4, "f32x4.add"),
        F32X4_SUB(0xFD, 0xE5, "f32x4.sub"),
        F32X4_MUL(0xFD, 0xE6, "f32x4.mul"),
        F32X4_DIV(0xFD, 0xE7, "f32x4.div"),
        F32X4_MIN(0xFD, 0xE8, "f32x4.min"),
        F32X4_MAX(0xFD, 0xE9, "f32x4.max"),
        F64X2_ABS(0xFD, 0xEC, "f64x2.abs"),
        F64X2_NEG(0xFD, 0xED, "f64x2.neg"),
        F64X2_SQRT(0xFD, 0xEF, "f64x2.sqrt"),
        F64X2_ADD(0xFD, 0xF0, "f64x2.add"),
        F64X2_SUB(0xFD, 0xF1, "f64x2.sub"),
        F64X2_MUL(0xFD, 0xF2, "f64x2.mul"),
        F64X2_DIV(0xFD, 0xF3, "f64x2.div"),
        F64X2_MIN(0xFD, 0xF4, "f64x2.min"),
        F64X2_MAX(0xFD, 0xF5, "f64x2.max"),
        I32X4_TRUNC_SAT_F32X4_S(0xFD, 0xF8, "i32x4.trunc_sat_f32x4_s"),
        I32X4_TRUNC_SAT_F32X4_U(0xFD, 0xF9, "i32x4.trunc_sat_f32x4_u"),
        F32X4_CONVERT_I32X4_S(0xFD, 0xFA, "f32x4.convert_i32x4_s"),
        F32X4_CONVERT_I32X4_U(0xFD, 0xFB, "f32x4.convert_i32x4_u"),
        F64X2_CONVERT_LOW_I32X4_S(0xFD, 0xFE, "f64x2.convert_low_i32x4_s"),
        F64X2_CONVERT_LOW_I32X4_U(0xFD, 0xFF, "f64x2.convert_low_i32x4_u");

        private final int prefix;
        private final int opcode;
        private final String wat;

        SimpleOp(int prefix, int opcode, String wat) {
            this.prefix = prefix;
            this.opcode = opcode;
            this.wat = wat;
        }

        public int prefix() {
            return prefix;
        }

        public int opcode() {
            return opcode;
        }

        public String wat() {
            return wat;
        }
    }

    /** Single-index opcodes. */
    enum IdxOp {
        THROW(0, 0x08, "throw", IdxKind.TAG),
        BR(0, 0x0C, "br", IdxKind.LABEL),
        BR_IF(0, 0x0D, "br_if", IdxKind.LABEL),
        CALL(0, 0x10, "call", IdxKind.FUNC),
        RETURN_CALL(0, 0x12, "return_call", IdxKind.FUNC),
        CALL_REF(0, 0x14, "call_ref", IdxKind.TYPE),
        RETURN_CALL_REF(0, 0x15, "return_call_ref", IdxKind.TYPE),
        LOCAL_GET(0, 0x20, "local.get", IdxKind.LOCAL),
        LOCAL_SET(0, 0x21, "local.set", IdxKind.LOCAL),
        LOCAL_TEE(0, 0x22, "local.tee", IdxKind.LOCAL),
        GLOBAL_GET(0, 0x23, "global.get", IdxKind.GLOBAL),
        GLOBAL_SET(0, 0x24, "global.set", IdxKind.GLOBAL),
        REF_FUNC(0, 0xD2, "ref.func", IdxKind.FUNC),
        BR_ON_NULL(0, 0xD5, "br_on_null", IdxKind.LABEL),
        BR_ON_NON_NULL(0, 0xD6, "br_on_non_null", IdxKind.LABEL),
        // WasmGC 0xFB single-index ops
        STRUCT_NEW(0xFB, 0x00, "struct.new", IdxKind.TYPE),
        STRUCT_NEW_DEFAULT(0xFB, 0x01, "struct.new_default", IdxKind.TYPE),
        ARRAY_NEW(0xFB, 0x06, "array.new", IdxKind.TYPE),
        ARRAY_NEW_DEFAULT(0xFB, 0x07, "array.new_default", IdxKind.TYPE),
        ARRAY_GET(0xFB, 0x0B, "array.get", IdxKind.TYPE),
        ARRAY_GET_S(0xFB, 0x0C, "array.get_s", IdxKind.TYPE),
        ARRAY_GET_U(0xFB, 0x0D, "array.get_u", IdxKind.TYPE),
        ARRAY_SET(0xFB, 0x0E, "array.set", IdxKind.TYPE),
        ARRAY_FILL(0xFB, 0x10, "array.fill", IdxKind.TYPE),
        // Linear memory single-index ops (BIP089-D3)
        MEMORY_SIZE(0, 0x3F, "memory.size", IdxKind.MEMORY),
        MEMORY_GROW(0, 0x40, "memory.grow", IdxKind.MEMORY),
        DATA_DROP(0xFC, 0x09, "data.drop", IdxKind.DATA),
        MEMORY_FILL(0xFC, 0x0B, "memory.fill", IdxKind.MEMORY);

        public enum IdxKind {
            FUNC,
            TYPE,
            LOCAL,
            GLOBAL,
            TAG,
            LABEL,
            MEMORY,
            DATA
        }

        private final int prefix;
        private final int opcode;
        private final String wat;
        private final IdxKind idxKind;

        IdxOp(int prefix, int opcode, String wat, IdxKind idxKind) {
            this.prefix = prefix;
            this.opcode = opcode;
            this.wat = wat;
            this.idxKind = idxKind;
        }

        public int prefix() {
            return prefix;
        }

        public int opcode() {
            return opcode;
        }

        public String wat() {
            return wat;
        }

        public IdxKind idxKind() {
            return idxKind;
        }
    }

    /** Two-index WasmGC (0xFB) opcodes. */
    enum Idx2Op {
        STRUCT_GET(0xFB, 0x02, "struct.get"),
        STRUCT_GET_S(0xFB, 0x03, "struct.get_s"),
        STRUCT_GET_U(0xFB, 0x04, "struct.get_u"),
        STRUCT_SET(0xFB, 0x05, "struct.set"),
        ARRAY_NEW_FIXED(0xFB, 0x08, "array.new_fixed"),
        ARRAY_NEW_DATA(0xFB, 0x09, "array.new_data"),
        ARRAY_COPY(0xFB, 0x11, "array.copy"),
        // Bulk linear memory two-index ops (0xFC prefix; BIP089-D3)
        MEMORY_INIT(0xFC, 0x08, "memory.init"),
        MEMORY_COPY(0xFC, 0x0A, "memory.copy");

        private final int prefix;
        private final int opcode;
        private final String wat;

        Idx2Op(int prefix, int opcode, String wat) {
            this.prefix = prefix;
            this.opcode = opcode;
            this.wat = wat;
        }

        public int prefix() {
            return prefix;
        }

        public int opcode() {
            return opcode;
        }

        public String wat() {
            return wat;
        }
    }

    /** WasmGC reference test/cast ops (0xFB prefix + heaptype). */
    enum RefTypeOpKind {
        REF_TEST(0x14, "ref.test", false),
        REF_TEST_NULL(0x15, "ref.test", true),
        REF_CAST(0x16, "ref.cast", false),
        REF_CAST_NULL(0x17, "ref.cast", true);

        private final int subOpcode;
        private final String wat;
        private final boolean nullable;

        RefTypeOpKind(int subOpcode, String wat, boolean nullable) {
            this.subOpcode = subOpcode;
            this.wat = wat;
            this.nullable = nullable;
        }

        public int subOpcode() {
            return subOpcode;
        }

        public String wat() {
            return wat;
        }

        public boolean nullable() {
            return nullable;
        }
    }

    record Simple(SimpleOp op) implements WasmInstr {}

    record I32Const(int value) implements WasmInstr {}

    record I64Const(long value) implements WasmInstr {}

    record F32Const(float value) implements WasmInstr {}

    record F64Const(double value) implements WasmInstr {}

    record Idx(IdxOp op, int index) implements WasmInstr {}

    record Idx2(Idx2Op op, int index1, int index2) implements WasmInstr {}

    record Block(BlockKind kind, BlockType blockType) implements WasmInstr {}

    record TryTable(BlockType blockType, List<CatchClause> catches) implements WasmInstr {
        public TryTable {
            catches = List.copyOf(catches);
        }
    }

    record BrTable(List<Integer> labels, int defaultLabel) implements WasmInstr {
        public BrTable {
            labels = List.copyOf(labels);
        }
    }

    record RefNull(WasmValType.HeapType heapType) implements WasmInstr {}

    record RefTypeOp(RefTypeOpKind kind, WasmValType.HeapType heapType) implements WasmInstr {}

    record BrOnCast(
            boolean fail,
            int labelIndex,
            boolean srcNullable,
            boolean dstNullable,
            WasmValType.HeapType srcType,
            WasmValType.HeapType dstType)
            implements WasmInstr {}

    /** Memory immediate argument ({@code align}, {@code offset}, and multi-memory index). */
    record MemArg(int alignLog2, int offset, int memoryIndex) {
        public MemArg {
            if (alignLog2 < 0 || alignLog2 > 6) {
                throw new IllegalArgumentException("Invalid alignLog2: " + alignLog2);
            }
            if (offset < 0) {
                throw new IllegalArgumentException("Negative memarg offset: " + offset);
            }
            if (memoryIndex < 0) {
                throw new IllegalArgumentException("Negative memory index: " + memoryIndex);
            }
        }

        public static MemArg of(int alignLog2, int offset) {
            return new MemArg(alignLog2, offset, 0);
        }

        public static MemArg of(int alignLog2, int offset, int memoryIndex) {
            return new MemArg(alignLog2, offset, memoryIndex);
        }
    }

    /**
     * Memory-argument opcodes: scalar loads/stores, {@code 0xFD} SIMD loads/stores, and {@code
     * 0xFE} atomic memory ops ({@code BIP089-D3}).
     */
    enum MemOpKind {
        // Scalar loads
        I32_LOAD(0, 0x28, "i32.load", 2, false),
        I64_LOAD(0, 0x29, "i64.load", 3, false),
        F32_LOAD(0, 0x2A, "f32.load", 2, false),
        F64_LOAD(0, 0x2B, "f64.load", 3, false),
        I32_LOAD8_S(0, 0x2C, "i32.load8_s", 0, false),
        I32_LOAD8_U(0, 0x2D, "i32.load8_u", 0, false),
        I32_LOAD16_S(0, 0x2E, "i32.load16_s", 1, false),
        I32_LOAD16_U(0, 0x2F, "i32.load16_u", 1, false),
        I64_LOAD8_S(0, 0x30, "i64.load8_s", 0, false),
        I64_LOAD8_U(0, 0x31, "i64.load8_u", 0, false),
        I64_LOAD16_S(0, 0x32, "i64.load16_s", 1, false),
        I64_LOAD16_U(0, 0x33, "i64.load16_u", 1, false),
        I64_LOAD32_S(0, 0x34, "i64.load32_s", 2, false),
        I64_LOAD32_U(0, 0x35, "i64.load32_u", 2, false),
        // Scalar stores
        I32_STORE(0, 0x36, "i32.store", 2, false),
        I64_STORE(0, 0x37, "i64.store", 3, false),
        F32_STORE(0, 0x38, "f32.store", 2, false),
        F64_STORE(0, 0x39, "f64.store", 3, false),
        I32_STORE8(0, 0x3A, "i32.store8", 0, false),
        I32_STORE16(0, 0x3B, "i32.store16", 1, false),
        I64_STORE8(0, 0x3C, "i64.store8", 0, false),
        I64_STORE16(0, 0x3D, "i64.store16", 1, false),
        I64_STORE32(0, 0x3E, "i64.store32", 2, false),
        // 0xFD Fixed-Width SIMD loads/stores
        V128_LOAD(0xFD, 0x00, "v128.load", 4, false),
        V128_LOAD8X8_S(0xFD, 0x01, "v128.load8x8_s", 3, false),
        V128_LOAD8X8_U(0xFD, 0x02, "v128.load8x8_u", 3, false),
        V128_LOAD16X4_S(0xFD, 0x03, "v128.load16x4_s", 3, false),
        V128_LOAD16X4_U(0xFD, 0x04, "v128.load16x4_u", 3, false),
        V128_LOAD32X2_S(0xFD, 0x05, "v128.load32x2_s", 3, false),
        V128_LOAD32X2_U(0xFD, 0x06, "v128.load32x2_u", 3, false),
        V128_LOAD8_SPLAT(0xFD, 0x07, "v128.load8_splat", 0, false),
        V128_LOAD16_SPLAT(0xFD, 0x08, "v128.load16_splat", 1, false),
        V128_LOAD32_SPLAT(0xFD, 0x09, "v128.load32_splat", 2, false),
        V128_LOAD64_SPLAT(0xFD, 0x0A, "v128.load64_splat", 3, false),
        V128_STORE(0xFD, 0x0B, "v128.store", 4, false),
        V128_LOAD32_ZERO(0xFD, 0x5C, "v128.load32_zero", 2, false),
        V128_LOAD64_ZERO(0xFD, 0x5D, "v128.load64_zero", 3, false),
        // 0xFE Threads / Atomics memory ops (natural alignment required by spec)
        MEMORY_ATOMIC_NOTIFY(0xFE, 0x00, "memory.atomic.notify", 2, true),
        MEMORY_ATOMIC_WAIT32(0xFE, 0x01, "memory.atomic.wait32", 2, true),
        MEMORY_ATOMIC_WAIT64(0xFE, 0x02, "memory.atomic.wait64", 3, true),
        I32_ATOMIC_LOAD(0xFE, 0x10, "i32.atomic.load", 2, true),
        I64_ATOMIC_LOAD(0xFE, 0x11, "i64.atomic.load", 3, true),
        I32_ATOMIC_LOAD8_U(0xFE, 0x12, "i32.atomic.load8_u", 0, true),
        I32_ATOMIC_LOAD16_U(0xFE, 0x13, "i32.atomic.load16_u", 1, true),
        I32_ATOMIC_STORE(0xFE, 0x17, "i32.atomic.store", 2, true),
        I64_ATOMIC_STORE(0xFE, 0x18, "i64.atomic.store", 3, true),
        I32_ATOMIC_STORE8(0xFE, 0x19, "i32.atomic.store8", 0, true),
        I32_ATOMIC_STORE16(0xFE, 0x1A, "i32.atomic.store16", 1, true),
        I32_ATOMIC_RMW_ADD(0xFE, 0x1E, "i32.atomic.rmw.add", 2, true),
        I64_ATOMIC_RMW_ADD(0xFE, 0x1F, "i64.atomic.rmw.add", 3, true),
        I32_ATOMIC_RMW_SUB(0xFE, 0x25, "i32.atomic.rmw.sub", 2, true),
        I32_ATOMIC_RMW_AND(0xFE, 0x2C, "i32.atomic.rmw.and", 2, true),
        I32_ATOMIC_RMW_OR(0xFE, 0x33, "i32.atomic.rmw.or", 2, true),
        I32_ATOMIC_RMW_XOR(0xFE, 0x3A, "i32.atomic.rmw.xor", 2, true),
        I32_ATOMIC_RMW_XCHG(0xFE, 0x41, "i32.atomic.rmw.xchg", 2, true),
        I32_ATOMIC_RMW_CMPXCHG(0xFE, 0x48, "i32.atomic.rmw.cmpxchg", 2, true),
        I64_ATOMIC_RMW_CMPXCHG(0xFE, 0x49, "i64.atomic.rmw.cmpxchg", 3, true);

        private final int prefix;
        private final int opcode;
        private final String wat;
        private final int naturalAlignLog2;
        private final boolean requireNaturalAlign;

        MemOpKind(
                int prefix,
                int opcode,
                String wat,
                int naturalAlignLog2,
                boolean requireNaturalAlign) {
            this.prefix = prefix;
            this.opcode = opcode;
            this.wat = wat;
            this.naturalAlignLog2 = naturalAlignLog2;
            this.requireNaturalAlign = requireNaturalAlign;
        }

        public int prefix() {
            return prefix;
        }

        public int opcode() {
            return opcode;
        }

        public String wat() {
            return wat;
        }

        public int naturalAlignLog2() {
            return naturalAlignLog2;
        }

        public boolean requireNaturalAlign() {
            return requireNaturalAlign;
        }
    }

    /** 0xFD SIMD lane extract/replace opcodes ({@code BIP089-D3}). */
    enum SimdLaneOp {
        I8X16_EXTRACT_LANE_S(0x15, "i8x16.extract_lane_s", 16),
        I8X16_EXTRACT_LANE_U(0x16, "i8x16.extract_lane_u", 16),
        I8X16_REPLACE_LANE(0x17, "i8x16.replace_lane", 16),
        I16X8_EXTRACT_LANE_S(0x18, "i16x8.extract_lane_s", 8),
        I16X8_EXTRACT_LANE_U(0x19, "i16x8.extract_lane_u", 8),
        I16X8_REPLACE_LANE(0x1A, "i16x8.replace_lane", 8),
        I32X4_EXTRACT_LANE(0x1B, "i32x4.extract_lane", 4),
        I32X4_REPLACE_LANE(0x1C, "i32x4.replace_lane", 4),
        I64X2_EXTRACT_LANE(0x1D, "i64x2.extract_lane", 2),
        I64X2_REPLACE_LANE(0x1E, "i64x2.replace_lane", 2),
        F32X4_EXTRACT_LANE(0x1F, "f32x4.extract_lane", 4),
        F32X4_REPLACE_LANE(0x20, "f32x4.replace_lane", 4),
        F64X2_EXTRACT_LANE(0x21, "f64x2.extract_lane", 2),
        F64X2_REPLACE_LANE(0x22, "f64x2.replace_lane", 2);

        private final int subOpcode;
        private final String wat;
        private final int laneCount;

        SimdLaneOp(int subOpcode, String wat, int laneCount) {
            this.subOpcode = subOpcode;
            this.wat = wat;
            this.laneCount = laneCount;
        }

        public int subOpcode() {
            return subOpcode;
        }

        public String wat() {
            return wat;
        }

        public int laneCount() {
            return laneCount;
        }
    }

    record SelectTyped(WasmValType type) implements WasmInstr {}

    record MemOp(MemOpKind op, MemArg memArg) implements WasmInstr {
        public MemOp {
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(memArg, "memArg");
        }
    }

    record V128Const(byte[] bytes) implements WasmInstr {
        public V128Const {
            Objects.requireNonNull(bytes, "bytes");
            if (bytes.length != 16) {
                throw new IllegalArgumentException(
                        "v128.const requires 16 bytes, got: " + bytes.length);
            }
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }

    record V128Shuffle(byte[] lanes) implements WasmInstr {
        public V128Shuffle {
            Objects.requireNonNull(lanes, "lanes");
            if (lanes.length != 16) {
                throw new IllegalArgumentException(
                        "i8x16.shuffle requires 16 lanes, got: " + lanes.length);
            }
            lanes = lanes.clone();
        }

        @Override
        public byte[] lanes() {
            return lanes.clone();
        }
    }

    record SimdLane(SimdLaneOp op, int lane) implements WasmInstr {
        public SimdLane {
            Objects.requireNonNull(op, "op");
        }
    }

    record AtomicFence() implements WasmInstr {}
}
