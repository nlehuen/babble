package org.babblelang.zstd;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdDictTrainer;
import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Launcher;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.Module;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.babblelang.runtime.jvm.ThrownException;
import org.junit.jupiter.api.Test;

/**
 * Deep branch-coverage tests for {@code babble-zstd}: decoder state machine transitions, {@code
 * inspectFrame} validation, encoder streaming edge cases, dictionary repeat-offset bounds, and
 * direct verification of internal {@code common.ba}, {@code fse.ba}, and {@code huff.ba} invariants
 * and error diagnostics.
 */
public class ZstdInternalAndBranchCoverageTestCase {

    private static final ScriptRuntime RT = new ScriptRuntime(null, null, null);

    @Test
    public void decoderStateMachineIsAtFrameBoundaryAndStreamingTransitions() {
        // Build a concatenated stream: skippable frame + standard frame with checksum.
        byte[] skipFrame = BabbleZstd.writeSkippableFrame(new byte[] {10, 20, 30, 40, 50}, 3);
        byte[] payload =
                "State-machine streaming test payload! "
                        .repeat(20)
                        .getBytes(StandardCharsets.UTF_8);
        byte[] stdFrame = BabbleZstd.compress(payload, 3, true, null);
        ByteArrayOutputStream combined = new ByteArrayOutputStream();
        combined.writeBytes(skipFrame);
        combined.writeBytes(stdFrame);
        byte[] stream = combined.toByteArray();

        // Feed 1 byte at a time and check isAtFrameBoundary() in every state:
        // FRAME_HEADER (hdrLen==0 and hdrLen>0), SKIPPABLE_PAYLOAD, BLOCK_HEADER,
        // BLOCK_PAYLOAD, CHECKSUM, and FRAME_DONE.
        ZstdDecoder dec = BabbleZstd.newDecoder();
        assertTrue(dec.isAtFrameBoundary());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] dst = new byte[4];
        int boundaryTrueCount = 0;
        int boundaryFalseCount = 0;
        for (int i = 0; i < stream.length; i++) {
            byte[] one = new byte[] {stream[i]};
            int pos = 0;
            while (pos < 1 || dec.hasPendingOutput()) {
                ZstdStepResult r = dec.step(one, pos, 1 - pos, dst, 0, dst.length);
                if (r.produced() > 0) {
                    out.write(dst, 0, r.produced());
                }
                pos += r.consumed();
                if (dec.isAtFrameBoundary()) {
                    boundaryTrueCount++;
                } else {
                    boundaryFalseCount++;
                }
                if (r.consumed() == 0 && r.produced() == 0) {
                    break;
                }
            }
        }
        assertTrue(boundaryTrueCount > 0);
        assertTrue(boundaryFalseCount > 0);
        out.writeBytes(dec.finish());
        assertTrue(dec.isAtFrameBoundary());
        assertArrayEquals(payload, out.toByteArray());
    }

    @Test
    public void inspectFrameAndDecoderValidationErrorPaths() {
        // inspectFrame truncation & corruption branches (decode.ba:18, 24, 27, 31, 42)
        assertEquals(
                "TRUNCATED",
                assertThrows(ZstdException.class, () -> BabbleZstd.inspectFrame(new byte[3]))
                        .kind());
        // Skippable magic with < 8 bytes
        assertEquals(
                "TRUNCATED",
                assertThrows(
                                ZstdException.class,
                                () ->
                                        BabbleZstd.inspectFrame(
                                                new byte[] {0x50, 0x2A, 0x4D, 0x18, 0, 0}))
                        .kind());
        // Bad magic
        assertEquals(
                "CORRUPTION",
                assertThrows(ZstdException.class, () -> BabbleZstd.inspectFrame(new byte[8]))
                        .kind());
        // Standard magic only (< 5 bytes)
        assertEquals(
                "TRUNCATED",
                assertThrows(
                                ZstdException.class,
                                () ->
                                        BabbleZstd.inspectFrame(
                                                new byte[] {0x28, (byte) 0xB5, 0x2F, (byte) 0xFD}))
                        .kind());
        // Reserved bit 3 (0x08) and unused bit 4 (0x10) set in FHD
        assertEquals(
                "CORRUPTION",
                assertThrows(
                                ZstdException.class,
                                () ->
                                        BabbleZstd.inspectFrame(
                                                new byte[] {
                                                    0x28, (byte) 0xB5, 0x2F, (byte) 0xFD, 0x08, 0x00
                                                }))
                        .kind());
        assertEquals(
                "CORRUPTION",
                assertThrows(
                                ZstdException.class,
                                () ->
                                        BabbleZstd.inspectFrame(
                                                new byte[] {
                                                    0x28, (byte) 0xB5, 0x2F, (byte) 0xFD, 0x10, 0x00
                                                }))
                        .kind());
        // Truncated standard header (< headerSize: singleSegment=0 needs window descriptor)
        assertEquals(
                "TRUNCATED",
                assertThrows(
                                ZstdException.class,
                                () ->
                                        BabbleZstd.inspectFrame(
                                                new byte[] {
                                                    0x28, (byte) 0xB5, 0x2F, (byte) 0xFD, 0x00
                                                }))
                        .kind());

        // Decoder constructor limit validation (decode.ba:138, 141)
        assertEquals(
                "INVALID_ARGUMENT",
                assertThrows(ZstdException.class, () -> BabbleZstd.newDecoder(null, -1L, 512))
                        .kind());
        assertEquals(
                "INVALID_ARGUMENT",
                assertThrows(ZstdException.class, () -> BabbleZstd.newDecoder(null, -2L, 4096))
                        .kind());

        // RESERVED block type (blockType == 3) -> CORRUPTION (decode.ba:475)
        byte[] reservedBlockFrame =
                new byte[] {
                    0x28,
                    (byte) 0xB5,
                    0x2F,
                    (byte) 0xFD,
                    0x00,
                    0x00, // FHD=0, windowDesc=0 (1 KiB)
                    (byte) (1 | (3 << 1)),
                    0x00,
                    0x00 // last=1, type=RESERVED(3), size=0
                };
        assertEquals(
                "CORRUPTION",
                assertThrows(ZstdException.class, () -> BabbleZstd.decompress(reservedBlockFrame))
                        .kind());

        // Valid empty RAW block (blockType=0, size=0, last=1 -> decodedLen == 0)
        byte[] emptyRawBlock =
                new byte[] {0x28, (byte) 0xB5, 0x2F, (byte) 0xFD, 0x00, 0x00, 0x01, 0x00, 0x00};
        assertArrayEquals(new byte[0], BabbleZstd.decompress(emptyRawBlock));

        // RAW block size > blockMaxSize (windowSize=1024, bSize=2048) -> CORRUPTION (decode.ba:460)
        int bigRawBh = 1 | (0 << 1) | (2048 << 3);
        byte[] oversizedRaw =
                new byte[] {
                    0x28,
                    (byte) 0xB5,
                    0x2F,
                    (byte) 0xFD,
                    0x00,
                    0x00,
                    (byte) (bigRawBh & 0xFF),
                    (byte) ((bigRawBh >>> 8) & 0xFF),
                    (byte) ((bigRawBh >>> 16) & 0xFF)
                };
        assertEquals(
                "CORRUPTION",
                assertThrows(ZstdException.class, () -> BabbleZstd.decompress(oversizedRaw))
                        .kind());

        // Frame output exceeds declared contentSize (decode.ba:307)
        byte[] contentSizeExceeded =
                new byte[] {
                    0x28,
                    (byte) 0xB5,
                    0x2F,
                    (byte) 0xFD,
                    0x20,
                    0x02, // singleSegment=1, contentSize=2 (windowSize=2, blockMax=2)
                    (byte) (1 | (1 << 1) | (5 << 3)),
                    0x00,
                    0x00, // RLE block regenSize=5 > 2
                    'A'
                };
        assertThrows(ZstdException.class, () -> BabbleZstd.decompress(contentSizeExceeded));

        // Frame output exceeds maxOutputSize without declared contentSize (decode.ba:303)
        byte[] streamFrame =
                BabbleZstd.newEncoder().write("0123456789abcdef".getBytes(StandardCharsets.UTF_8));
        ZstdEncoder encTmp = BabbleZstd.newEncoder();
        ByteArrayOutputStream noCsFrame = new ByteArrayOutputStream();
        noCsFrame.writeBytes(encTmp.write("0123456789abcdef".getBytes(StandardCharsets.UTF_8)));
        noCsFrame.writeBytes(encTmp.finish());
        assertEquals(
                "LIMIT_EXCEEDED",
                assertThrows(
                                ZstdException.class,
                                () ->
                                        BabbleZstd.decompress(
                                                noCsFrame.toByteArray(), null, 8, 65536))
                        .kind());

        // Window size exceeds maxWindowSize (decode.ba:232)
        byte[] hugeWin =
                new byte[] {
                    0x28,
                    (byte) 0xB5,
                    0x2F,
                    (byte) 0xFD,
                    0x00,
                    (byte) (10 << 3), // windowLog = 20 (1 MiB)
                    0x01,
                    0x00,
                    0x00
                };
        assertEquals(
                "LIMIT_EXCEEDED",
                assertThrows(
                                ZstdException.class,
                                () -> BabbleZstd.decompress(hugeWin, null, 65536, 4096))
                        .kind());

        // Declared contentSize > maxOutputSize (decode.ba:240)
        byte[] validSmall =
                BabbleZstd.compress("hello world 123456".getBytes(StandardCharsets.UTF_8));
        assertEquals(
                "LIMIT_EXCEEDED",
                assertThrows(
                                ZstdException.class,
                                () -> BabbleZstd.decompress(validSmall, null, 4, 65536))
                        .kind());

        // Dictionary ID mismatch (decode.ba:226)
        ZstdDictTrainer trainer = new ZstdDictTrainer(32 * 1024, 2048);
        for (int i = 0; i < 30; i++) {
            trainer.addSample(
                    ("sample record " + i + " common content").getBytes(StandardCharsets.UTF_8));
        }
        byte[] dictA = trainer.trainSamples();
        byte[] dictB = dictA.clone();
        dictB[4] ^= 1;
        ZstdDictionary dA = BabbleZstd.dictionary(dictA);
        ZstdDictionary dB = BabbleZstd.dictionary(dictB);
        byte[] withDictA =
                BabbleZstd.compress(
                        "sample record 1 common content".getBytes(StandardCharsets.UTF_8),
                        3,
                        false,
                        dA);
        assertEquals(
                "DICTIONARY_MISMATCH",
                assertThrows(ZstdException.class, () -> BabbleZstd.decompress(withDictA, dB))
                        .kind());
    }

    @Test
    public void encoderStreamingEdgeCasesAndDirectHuffmanWeightHeaders() {
        // 1. reset with invalid contentSize < -1 (encode.ba:293)
        ZstdEncoder enc = BabbleZstd.newEncoder();
        assertEquals(
                "INVALID_ARGUMENT",
                assertThrows(ZstdException.class, () -> enc.reset(null, -2L)).kind());

        // 2. flush() on empty input writes an empty RAW block (encode.ba:344) + flushStep when idle
        byte[] flushedEmpty = enc.flush();
        byte[] dst = new byte[1];
        ZstdStepResult idleFlush = enc.flushStep(dst, 0, 1);
        assertTrue(idleFlush.done());
        assertEquals(0, idleFlush.produced());

        // 3. step() with dstLen == 0 (encode.ba:319) + tiny 1-byte finishStep loop (encode.ba:474)
        byte[] msg = "Streaming encoder edge cases! ".repeat(10).getBytes(StandardCharsets.UTF_8);
        ZstdStepResult zeroDst = enc.step(msg, 0, msg.length, dst, 0, 0);
        assertEquals(0, zeroDst.produced());
        ByteArrayOutputStream framed = new ByteArrayOutputStream();
        framed.writeBytes(flushedEmpty);
        int pos = zeroDst.consumed();
        while (pos < msg.length) {
            ZstdStepResult r = enc.step(msg, pos, msg.length - pos, dst, 0, 1);
            if (r.produced() > 0) {
                framed.write(dst, 0, r.produced());
            }
            pos += r.consumed();
        }
        boolean sawNotDone = false;
        while (true) {
            ZstdStepResult r = enc.finishStep(dst, 0, 1);
            if (r.produced() > 0) {
                framed.write(dst, 0, r.produced());
            }
            if (!r.done()) {
                sawNotDone = true;
            } else {
                break;
            }
        }
        assertTrue(sawNotDone);
        assertArrayEquals(msg, BabbleZstd.decompress(framed.toByteArray()));

        // 4. step() and flushStep() after finish() throw INVALID_ARGUMENT (encode.ba:412, 450)
        assertEquals(
                "INVALID_ARGUMENT",
                assertThrows(ZstdException.class, () -> enc.step(msg, 0, 1, dst, 0, 1)).kind());
        assertEquals(
                "INVALID_ARGUMENT",
                assertThrows(ZstdException.class, () -> enc.flushStep(dst, 0, 1)).kind());

        // 5. Large declared contentSize > 4 GiB -> 8-byte FCS header (encode.ba:46-48, 73-74)
        ZstdEncoder bigCsEnc = BabbleZstd.newEncoder(1, false, null, 5_000_000_000L);
        ByteArrayOutputStream bigHdr = new ByteArrayOutputStream();
        bigHdr.writeBytes(bigCsEnc.write(new byte[] {'x'}));
        bigHdr.writeBytes(bigCsEnc.flush());
        ZstdFrameInfo bigInfo = BabbleZstd.inspectFrame(bigHdr.toByteArray());
        assertEquals(5_000_000_000L, bigInfo.contentSize());

        // 6. Negative (high-bit-set) 32-bit dictId -> 4-byte dictIdFlag=3 (encode.ba:24-30)
        ZstdDictTrainer trainer = new ZstdDictTrainer(32 * 1024, 2048);
        for (int i = 0; i < 30; i++) {
            trainer.addSample(
                    ("neg-id dict sample " + i + " payload").getBytes(StandardCharsets.UTF_8));
        }
        byte[] negIdBytes = trainer.trainSamples();
        negIdBytes[4] = 0x34;
        negIdBytes[5] = 0x12;
        negIdBytes[6] = 0x00;
        negIdBytes[7] = (byte) 0x80; // 0x80001234 (negative signed int)
        ZstdDictionary negDict = BabbleZstd.dictionary(negIdBytes);
        byte[] negPayload =
                "neg-id dict sample 3 payload".repeat(5).getBytes(StandardCharsets.UTF_8);
        byte[] negComp = BabbleZstd.compress(negPayload, 3, true, negDict);
        assertEquals(0x80001234, BabbleZstd.inspectFrame(negComp).dictId());
        assertArrayEquals(negPayload, BabbleZstd.decompress(negComp, negDict));

        // 7. Small-alphabet literals (3 distinct byte values: 0, 1, 2) -> direct 4-bit nibble
        // Huffman weight header (headerByte >= 128) in BOTH encoder and decoder (huff.ba:141-153)!
        byte[] directHuffData = new byte[1200];
        long state = 0x123456789L;
        for (int i = 0; i < directHuffData.length; i++) {
            state = state * 6364136223846793005L + 1442695040888963407L;
            int r = (int) ((state >>> 33) % 10);
            directHuffData[i] = (byte) (r < 7 ? 0 : (r < 9 ? 1 : 2));
        }
        byte[] directComp = BabbleZstd.compress(directHuffData, 1, true, null);
        assertArrayEquals(directHuffData, Zstd.decompress(directComp, directHuffData.length));
        assertArrayEquals(directHuffData, BabbleZstd.decompress(directComp));
    }

    @Test
    public void dictionaryRepeatOffsetBoundsAndRawShortDictionary() {
        // Short raw dictionary (< 8 bytes -> dict.ba:34 size < 8 branch)
        ZstdDictionary shortRaw = BabbleZstd.dictionary(new byte[] {1, 2, 3});
        assertFalse(shortRaw.isFormatted());
        assertEquals(3, shortRaw.contentSize());

        // Formatted dictionary: exercise ALL 6 out-of-range repeat-offset checks in dict.ba:56
        ZstdDictTrainer trainer = new ZstdDictTrainer(32 * 1024, 2048);
        for (int i = 0; i < 30; i++) {
            trainer.addSample(
                    ("repeat offset test entry " + i + " common").getBytes(StandardCharsets.UTF_8));
        }
        byte[] baseDict = trainer.trainSamples();
        int contentLen = BabbleZstd.dictionary(baseDict).contentSize();
        int repOff = baseDict.length - contentLen - 12;

        int[][] badTriples = {
            {0, 1, 1},
            {contentLen + 1, 1, 1},
            {1, 0, 1},
            {1, contentLen + 1, 1},
            {1, 1, 0},
            {1, 1, contentLen + 1}
        };
        for (int[] triple : badTriples) {
            byte[] mutated = baseDict.clone();
            writeI32LE(mutated, repOff, triple[0]);
            writeI32LE(mutated, repOff + 4, triple[1]);
            writeI32LE(mutated, repOff + 8, triple[2]);
            ZstdException ex =
                    assertThrows(ZstdException.class, () -> BabbleZstd.dictionary(mutated));
            assertEquals("DICTIONARY_CORRUPT", ex.kind());
        }
    }

    @Test
    public void internalCommonFseAndHuffEdgeCases() throws Exception {
        Launcher launcher =
                Launcher.open(BabbleZstd.class.getClassLoader(), new StringWriter(), List.of());
        Module commonMod = launcher.loadModule("zstd/common.ba");
        Module binMod = launcher.loadModule("std/binary");
        Module fseMod = launcher.loadModule("zstd/fse.ba");
        Module huffMod = launcher.loadModule("zstd/huff.ba");

        // --- common.ba ---
        // compressBound upper limit + writeSkippableFrame invalid variants
        assertThrows(ZstdException.class, () -> BabbleZstd.compressBound(2_140_000_000));
        assertThrows(ZstdException.class, () -> BabbleZstd.writeSkippableFrame(new byte[1], -1));
        assertThrows(ZstdException.class, () -> BabbleZstd.writeSkippableFrame(new byte[1], 16));

        // validateSlice all error branches
        Callable validateSlice = fn(commonMod, "validateSlice");
        assertThrows(ThrownException.class, () -> call(validateSlice, 10, -1, 2, "x"));
        assertThrows(ThrownException.class, () -> call(validateSlice, 10, 12, -1, "x"));
        assertThrows(ThrownException.class, () -> call(validateSlice, 10, 11, 0, "x"));
        assertThrows(ThrownException.class, () -> call(validateSlice, 10, 8, 5, "x"));

        // BackBitReader error branches (empty length, zero sentinel, readBits(0), skipBits(0),
        // read/skip past start, verifyConsumed when non-empty)
        Object emptyReader = call(fn(commonMod, "BackBitReader"), 0, 0);
        assertThrows(ThrownException.class, () -> call(method(emptyReader, "open"), new byte[0]));
        Object zeroSentReader = call(fn(commonMod, "BackBitReader"), 0, 1);
        assertThrows(
                ThrownException.class, () -> call(method(zeroSentReader, "open"), new byte[] {0}));

        Object okReader = call(fn(commonMod, "BackBitReader"), 0, 1);
        byte[] oneByte = new byte[] {(byte) 0x80}; // sentinel at bit 7 -> 7 payload bits (all 0)
        call(method(okReader, "open"), oneByte);
        assertEquals(0, ((Number) call(method(okReader, "readBits"), oneByte, 0)).intValue());
        call(method(okReader, "consumeBits"), oneByte, 0);
        assertFalse((Boolean) call(method(okReader, "isEmpty")));
        assertThrows(ThrownException.class, () -> call(method(okReader, "verifyConsumed")));
        assertThrows(
                ThrownException.class, () -> call(method(okReader, "consumeBits"), oneByte, 20));
        // Drain remaining 7 bits so bitsCount == 0, then peekBitsZeroPadded hits bitsCount == 0
        call(method(okReader, "consumeBits"), oneByte, 7);
        assertTrue((Boolean) call(method(okReader, "isEmpty")));
        assertEquals(
                0, ((Number) call(method(okReader, "peekBitsZeroPadded"), oneByte, 4)).intValue());

        // BackBitWriter flushing > 56 bits (31 + 26 = 57 > 56) + finishToBytes + reset
        Object bw = call(fn(commonMod, "BackBitWriter"), 8);
        Callable writeBits = method(bw, "writeBits");
        call(writeBits, 0, 0);
        call(writeBits, 0x1234567, 31);
        call(writeBits, 0x2345678, 26);
        byte[] bwBytes = (byte[]) call(method(bw, "finishToBytes"));
        assertTrue(bwBytes.length >= 8);
        call(method(bw, "reset"));

        // Full RFC 8878 LL (0..35) and ML (0..52) baseline/bits tables (common.ba:482-576)
        Callable llBase = fn(commonMod, "llBaseline");
        Callable llBits = fn(commonMod, "llBits");
        Callable mlBase = fn(commonMod, "mlBaseline");
        Callable mlBits = fn(commonMod, "mlBits");
        for (int c = 0; c <= 35; c++) {
            assertTrue(((Number) call(llBase, c)).intValue() >= 0);
            assertTrue(((Number) call(llBits, c)).intValue() >= 0);
        }
        assertEquals(0, ((Number) call(llBase, 99)).intValue());
        assertEquals(0, ((Number) call(llBits, 99)).intValue());
        for (int c = 0; c <= 52; c++) {
            assertTrue(((Number) call(mlBase, c)).intValue() >= 3);
            assertTrue(((Number) call(mlBits, c)).intValue() >= 0);
        }
        assertEquals(3, ((Number) call(mlBase, 99)).intValue());
        assertEquals(0, ((Number) call(mlBits, 99)).intValue());

        // --- fse.ba ---
        Callable buildFseDec = fn(fseMod, "buildDecodeTable");
        assertThrows(ThrownException.class, () -> call(buildFseDec, new int[] {1}, 1, -1));
        assertThrows(ThrownException.class, () -> call(buildFseDec, new int[] {1}, 1, 16));
        assertThrows(ThrownException.class, () -> call(buildFseDec, new int[] {-2, 34}, 2, 5));
        assertThrows(ThrownException.class, () -> call(buildFseDec, new int[] {10, 10}, 2, 5));
        // Too many -1 symbols -> highThreshold < 0
        int[] tooManyNeg = new int[40];
        Arrays.fill(tooManyNeg, -1);
        assertThrows(ThrownException.class, () -> call(buildFseDec, tooManyNeg, 40, 5));

        Callable readFse = fn(fseMod, "readFseTable");
        assertThrows(ThrownException.class, () -> call(readFse, new byte[0], 0, 0, 12, 6));
        // Truncated FSE header with valid accLog=5 (byte 0 = 0 -> accLog=5) but no remaining data
        assertThrows(ThrownException.class, () -> call(readFse, new byte[] {0x00}, 0, 1, 12, 6));

        Callable normCounts = fn(fseMod, "normalizeCounts");
        // total <= 1 & accLog < 5
        assertNotNull(call(normCounts, new int[] {1}, 1, 0, 6));
        assertNotNull(call(normCounts, new int[] {2, 2}, 4, 1, 6));
        // cur == -1 with diff > 0 (maxIdx has scaled == 0)
        assertNotNull(call(normCounts, new int[] {1, 1}, 100, 1, 5));
        // (1 << accLog) < nonZero -> bumps accLog
        int[] many34 = new int[34];
        Arrays.fill(many34, 1);
        assertNotNull(call(normCounts, many34, 32, 33, 6));
        // diff < 0 with toRemove > curMax - 1 -> enters while (toRemove > 0) scan (fse.ba:459-473)
        int[] overshoot = new int[30];
        overshoot[0] = 10;
        overshoot[1] = 10;
        overshoot[2] = 10;
        overshoot[3] = 10;
        for (int s = 4; s < 30; s++) {
            overshoot[s] = 1;
        }
        assertNotNull(call(normCounts, overshoot, 66, 29, 5));

        // encodeHuffWeightsFse(count < 2) -> null (fse.ba:572)
        Callable encHuffFse = fn(fseMod, "encodeHuffWeightsFse");
        assertNull(call(encHuffFse, new int[] {1}, 1));

        // decodeHuffWeightsFse empty stream after table (fse.ba:525)
        Callable decHuffFse = fn(fseMod, "decodeHuffWeightsFse");
        Object fseOutBuf = call(fn(binMod, "ByteBuf"), 32);
        call(fn(fseMod, "writeFseHeader"), new int[] {16, 16}, 2, 5, fseOutBuf);
        byte[] fseHdrOnly = (byte[]) call(method(fseOutBuf, "toBytes"));
        assertThrows(
                ThrownException.class,
                () -> call(decHuffFse, fseHdrOnly, 0, fseHdrOnly.length, new int[256]));

        // --- huff.ba ---
        Callable readHuff = fn(huffMod, "readHuffTable");
        // Empty / compSize==0 / compSize overflow / truncated direct header
        assertThrows(ThrownException.class, () -> call(readHuff, new byte[0], 0, 0));
        assertThrows(ThrownException.class, () -> call(readHuff, new byte[] {0}, 0, 1));
        assertThrows(ThrownException.class, () -> call(readHuff, new byte[] {10, 1, 2}, 0, 3));
        assertThrows(
                ThrownException.class, () -> call(readHuff, new byte[] {(byte) 135, 0x11}, 0, 2));
        // Direct weights with invalid weight > 11 (nibble 0xF)
        assertThrows(
                ThrownException.class,
                () -> call(readHuff, new byte[] {(byte) 128, (byte) 0xF0}, 0, 2));
        // Direct weights with all zeros (weightSum == 0)
        assertThrows(
                ThrownException.class, () -> call(readHuff, new byte[] {(byte) 129, 0x00}, 0, 2));
        // Direct weights with non-power-of-2 leftover (3 symbols with weights 1,1,1 -> sum=3,
        // maxBits=2, total=4, leftover=1 -> valid! Instead weights 2,1,1 -> sum=4, maxBits=3,
        // total=8, leftover=4 valid; weights 2,2,1 -> sum=5, maxBits=3, total=8, leftover=3 ->
        // bad!)
        assertThrows(
                ThrownException.class,
                () -> call(readHuff, new byte[] {(byte) 130, 0x22, 0x10}, 0, 3));

        // decode4Stream error checks (huff.ba:196, 203, 207)
        // Build a valid 2-symbol direct table (headerByte=128 -> 1 weight=1 -> 2 symbols)
        Object validHuffRes = call(readHuff, new byte[] {(byte) 128, 0x10}, 0, 2);
        Object validDecTable = Members.select(validHuffRes, "table", "HuffReadResult");
        Object validEncTable = Members.select(validHuffRes, "encodeTable", "HuffReadResult");
        Callable dec4 = fn(huffMod, "decode4Stream");
        byte[] litDst = new byte[64];
        assertThrows(
                ThrownException.class,
                () -> call(dec4, validDecTable, new byte[4], 0, 4, litDst, 0, 16));
        assertThrows(
                ThrownException.class,
                () ->
                        call(
                                dec4,
                                validDecTable,
                                new byte[] {0, 0, 1, 0, 1, 0, 1, 1},
                                0,
                                8,
                                litDst,
                                0,
                                16));
        assertThrows(
                ThrownException.class,
                () ->
                        call(
                                dec4,
                                validDecTable,
                                new byte[] {1, 0, 0, 0, 1, 0, 1, 1},
                                0,
                                8,
                                litDst,
                                0,
                                16));
        assertThrows(
                ThrownException.class,
                () ->
                        call(
                                dec4,
                                validDecTable,
                                new byte[] {1, 0, 1, 0, 0, 0, 1, 1},
                                0,
                                8,
                                litDst,
                                0,
                                16));
        assertThrows(
                ThrownException.class,
                () ->
                        call(
                                dec4,
                                validDecTable,
                                new byte[] {5, 0, 5, 0, 5, 0, 1, 1},
                                0,
                                8,
                                litDst,
                                0,
                                16));
        // regenSize=2 -> segSize=(2+3)>>>2 = 1 -> 3*segSize = 3 > regenSize=2 (huff.ba:207)
        assertThrows(
                ThrownException.class,
                () ->
                        call(
                                dec4,
                                validDecTable,
                                new byte[] {1, 0, 1, 0, 1, 0, 1, 1, 1, 1},
                                0,
                                10,
                                litDst,
                                0,
                                2));

        // buildEncodeTable(numActive < 2) -> null (huff.ba:233)
        Callable buildHuffEnc = fn(huffMod, "buildEncodeTable");
        int[] singleSym = new int[256];
        singleSym[65] = 100;
        assertNull(call(buildHuffEnc, singleSym, 11));

        // Trigger kraft < target rebalancing in buildEncodeTable (huff.ba:331-355):
        // With small maxTableLog=4 and skewed 9 symbols, clamping overshoots kraft > target,
        // and lengthening a short code can drop kraft < target, invoking the upward rebalance loop!
        int[] skewCounts = new int[256];
        int[] smallFib = {1, 1, 2, 3, 5, 8, 13, 21, 100};
        for (int s = 0; s < smallFib.length; s++) {
            skewCounts[s] = smallFib[s];
        }
        assertNotNull(call(buildHuffEnc, skewCounts, 4));
        int[] skewCounts2 = new int[256];
        for (int s = 0; s < 15; s++) {
            skewCounts2[s] = (s == 14) ? 10000 : (1 << (s / 2));
        }
        assertNotNull(call(buildHuffEnc, skewCounts2, 5));

        // encode1Stream / encode4Stream null paths (missing symbol nb == 0, 3*segSize >= len)
        Callable enc1 = fn(huffMod, "encode1Stream");
        Callable enc4 = fn(huffMod, "encode4Stream");
        assertNull(call(enc1, validEncTable, new byte[] {5}, 0, 1)); // symbol 5 not in table
        assertNull(call(enc4, validEncTable, new byte[] {0, 1}, 0, 2)); // 3*segSize >= len
        // Missing symbol in each of the 4 segments of encode4Stream (huff.ba:441, 443, 445, 447)
        for (int badSeg = 0; badSeg < 4; badSeg++) {
            byte[] buf = new byte[16];
            buf[badSeg * 4] = 9; // symbol 9 not in {0, 1}
            assertNull(call(enc4, validEncTable, buf, 0, 16));
        }
    }

    @Test
    public void frameHeaderFlagEnumAndReservedBits() throws Exception {
        Launcher launcher =
                Launcher.open(BabbleZstd.class.getClassLoader(), new StringWriter(), List.of());
        Module commonMod = launcher.loadModule("zstd/common.ba");
        Object fhf = Members.select(commonMod, "FrameHeaderFlag", "common");
        List<?> vals = (List<?>) call(method(fhf, "values"));
        assertEquals(2, vals.size());
        assertNotNull(call(method(fhf, "valueOf"), "CONTENT_CHECKSUM"));
        assertNotNull(call(method(fhf, "valueOf"), "SINGLE_SEGMENT"));
        assertNull(call(method(fhf, "valueOf"), "NOPE"));
        assertNotNull(call(method(fhf, "fromValue"), 0x04));
        assertNotNull(call(method(fhf, "fromValue"), 0x20));
        assertNull(call(method(fhf, "fromValue"), 0x08));

        // Reserved bit 0x08 set in FHD -> rejected by both inspectFrame and streaming Decoder.step
        byte[] badFhd = new byte[8];
        writeI32LE(badFhd, 0, 0xFD2FB528);
        badFhd[4] = 0x08;
        assertThrows(ZstdException.class, () -> BabbleZstd.inspectFrame(badFhd));
        ZstdDecoder dec = BabbleZstd.newDecoder();
        assertThrows(
                ZstdException.class, () -> dec.step(badFhd, 0, badFhd.length, new byte[8], 0, 8));
    }

    private static Callable fn(Module mod, String name) {
        return (Callable) Members.select(mod, name, "zstd");
    }

    private static Callable method(Object receiver, String name) {
        return (Callable) Members.select(receiver, name, "zstd");
    }

    private static Object call(Callable fn, Object... args) {
        return fn.call(RT, args, null, null);
    }

    private static void writeI32LE(byte[] dst, int off, int v) {
        dst[off] = (byte) (v & 0xFF);
        dst[off + 1] = (byte) ((v >>> 8) & 0xFF);
        dst[off + 2] = (byte) ((v >>> 16) & 0xFF);
        dst[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }
}
