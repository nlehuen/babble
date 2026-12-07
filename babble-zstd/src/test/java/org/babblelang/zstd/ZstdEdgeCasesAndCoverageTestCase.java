package org.babblelang.zstd;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdDictDecompress;
import com.github.luben.zstd.ZstdDictTrainer;
import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;
import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Launcher;
import org.babblelang.runtime.jvm.Members;
import org.babblelang.runtime.jvm.Module;
import org.babblelang.runtime.jvm.ScriptRuntime;
import org.junit.jupiter.api.Test;

/**
 * Targeted RFC 8878 edge-case and coverage tests for {@code babble-zstd}: sliding-window history
 * compaction, Huffman depth clamping / Kraft rebalancing, RLE/treeless/5-byte literal headers,
 * 3-byte sequence counts, 1-byte/2-byte dictionary IDs, crafted block corruption diagnostics, and
 * one-shot XXH64 verification.
 */
public class ZstdEdgeCasesAndCoverageTestCase {

    @Test
    public void largeInputExercisesSlidingWindowCompactionAcrossStrategies() {
        // Exceed doubled histBuf capacities to actually trigger MatchFinder.compactHistory():
        // - Level 1 (FAST, wLog=19, 512 KiB): histBuf doubles to 1 MiB -> 1.2 MiB triggers shift
        // - Level 3 (DFAST, wLog=20, 1 MiB): histBuf doubles to 2 MiB -> 2.25 MiB shifts longHash
        // - Level 5 (GREEDY, wLog=21, 2 MiB): histBuf doubles to 4 MiB -> 4.35 MiB shifts chain
        byte[] fastData = buildStructuredPayload(1_200_000, 0x51A1DE);
        byte[] dfastData = buildStructuredPayload(2_250_000, 0x51A1DF);
        byte[] greedyData = buildStructuredPayload(4_350_000, 0x51A1E0);

        int[] levels = {1, 3, 5};
        byte[][] payloads = {fastData, dfastData, greedyData};
        for (int i = 0; i < levels.length; i++) {
            int level = levels[i];
            byte[] src = payloads[i];
            byte[] compressed = BabbleZstd.compress(src, level, true, null);
            assertArrayEquals(
                    src,
                    Zstd.decompress(compressed, src.length),
                    "libzstd decode mismatch after history compaction at level " + level);
            assertArrayEquals(
                    src,
                    BabbleZstd.decompress(compressed),
                    "BabbleZstd decode mismatch after history compaction at level " + level);
        }

        // Large raw dictionary seeding:
        // - > 64 KiB at level 1 (FAST) hits step = 2 in MatchFinder.seedDictionary (lz77.ba:383)
        // - > windowSize (600 KiB > 512 KiB at level 1) hits dLen > maxSeed truncation
        // (lz77.ba:374)
        byte[] hugeDictBytes = buildStructuredPayload(600_000, 0xD1C700);
        ZstdDictionary hugeDict = BabbleZstd.rawDictionary(hugeDictBytes);
        byte[] sample = buildStructuredPayload(32_000, 0xD1C701);
        byte[] compWithHugeDict = BabbleZstd.compress(sample, 1, true, hugeDict);
        assertArrayEquals(sample, BabbleZstd.decompress(compWithHugeDict, hugeDict));

        // Level 19 (LAZY2) + RingWindow shrink when reusing decoder from large frame to tiny frame
        byte[] lazy2Data = buildStructuredPayload(20_000, 0x1A2919);
        byte[] compLazy2 = BabbleZstd.compress(lazy2Data, 19, true, null);
        assertArrayEquals(lazy2Data, Zstd.decompress(compLazy2, lazy2Data.length));
        ZstdDecoder reusable = BabbleZstd.newDecoder();
        reusable.feed(BabbleZstd.compress(fastData, 1, false, null));
        reusable.finish();
        reusable.reset();
        byte[] tiny = "tiny window reset!".getBytes(StandardCharsets.UTF_8);
        byte[] tinyComp = BabbleZstd.compress(tiny, 1, false, null);
        ByteArrayOutputStream tinyOut = new ByteArrayOutputStream();
        tinyOut.writeBytes(reusable.feed(tinyComp));
        tinyOut.writeBytes(reusable.finish());
        assertArrayEquals(tiny, tinyOut.toByteArray());
    }

    private static byte[] buildStructuredPayload(int size, long seed) {
        byte[] out = new byte[size];
        Random rng = new Random(seed);
        byte[] phrase =
                "sliding-window-compaction-phrase-0123456789-abcdefghijklmnop\n"
                        .getBytes(StandardCharsets.UTF_8);
        int pos = 0;
        int blockIdx = 0;
        while (pos < size) {
            if ((blockIdx & 7) != 0) {
                int len = Math.min(phrase.length, size - pos);
                System.arraycopy(phrase, 0, out, pos, len);
                pos += len;
            } else {
                int run = Math.min(16, size - pos);
                for (int k = 0; k < run; k++) {
                    out[pos++] = (byte) ('a' + rng.nextInt(10));
                }
            }
            blockIdx++;
        }
        return out;
    }

    @Test
    public void skewedLiteralsExerciseHuffmanDepthClampingAndRebalancing() {
        // Exponentially decaying counts across 20 distinct byte symbols produce an unconstrained
        // Huffman tree deeper than 11 bits, exercising depth clamping & Kraft-sum rebalancing.
        int[] fib = {
            1, 1, 2, 3, 5, 8, 13, 21, 34, 55, 89, 144, 233, 377, 610, 987, 1597, 2584, 4181, 6765
        };
        int total = 0;
        for (int f : fib) {
            total += f;
        }
        byte[] data = new byte[total];
        int[] remaining = fib.clone();
        // Deterministic pseudo-random permutation so bytes remain literals rather than RLE/LZ77.
        Random rng = new Random(0x70FF11);
        int[] bag = new int[total];
        int p = 0;
        for (int sym = 0; sym < remaining.length; sym++) {
            for (int k = 0; k < remaining[sym]; k++) {
                bag[p++] = 32 + sym;
            }
        }
        for (int i = bag.length - 1; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            int tmp = bag[i];
            bag[i] = bag[j];
            bag[j] = tmp;
        }
        for (int i = 0; i < total; i++) {
            data[i] = (byte) bag[i];
        }

        byte[] compressed = BabbleZstd.compress(data, 1, true, null);
        assertArrayEquals(data, Zstd.decompress(compressed, data.length));
        assertArrayEquals(data, BabbleZstd.decompress(compressed));
    }

    @Test
    public void rleLiteralsTreelessReuseAndLarge4StreamCompressedLiterals() {
        // 1. RLE literals inside a compressed block: repeated 12-byte matches interspersed with
        // single 'Z' literal bytes so the extracted literals stream is pure 'Z's.
        ByteArrayOutputStream rleLitInput = new ByteArrayOutputStream();
        byte[] token = "MATCH_TOKEN!".getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < 400; i++) {
            rleLitInput.write(token, 0, token.length);
            rleLitInput.write('Z');
        }
        byte[] rleLitBytes = rleLitInput.toByteArray();
        byte[] rleLitComp = BabbleZstd.compress(rleLitBytes, 3, true, null);
        assertArrayEquals(rleLitBytes, Zstd.decompress(rleLitComp, rleLitBytes.length));
        assertArrayEquals(rleLitBytes, BabbleZstd.decompress(rleLitComp));

        // 2. Multi-block low-entropy random text (16-symbol alphabet, 300 KiB):
        // Each 128 KiB block produces > 16 KiB Huffman-compressed literals (exercising 5-byte
        // compressed literal headers) and subsequent blocks reuse the prior table (TREELESS).
        Random rng = new Random(0x7BEE1E55);
        byte[] lowEntropy = new byte[300_000];
        byte[] alphabet = "eeeeeettttaaaaoooiiinnnssshhhrrr".getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < lowEntropy.length; i++) {
            lowEntropy[i] = alphabet[rng.nextInt(alphabet.length)];
        }
        byte[] lowComp = BabbleZstd.compress(lowEntropy, 1, true, null);
        assertArrayEquals(lowEntropy, Zstd.decompress(lowComp, lowEntropy.length));
        assertArrayEquals(lowEntropy, BabbleZstd.decompress(lowComp));
    }

    @Test
    public void highSequenceCountBlockExercisesThreeByteSequenceHeader() {
        // Construct a 128 KiB block with >= 32,512 short 3-byte matches:
        // alternating 1 varying literal byte + 3-byte match "XYZ" yields ~32,700 sequences,
        // exercising the 3-byte sequence count header (b0 == 255) in both encoder and decoder.
        byte[] block = new byte[131_072];
        for (int i = 0; i < block.length; i += 4) {
            int seqIdx = i / 4;
            block[i] = (byte) ((seqIdx * 73 + (seqIdx >>> 5)) & 0xFF);
            if (i + 1 < block.length) {
                block[i + 1] = 'X';
            }
            if (i + 2 < block.length) {
                block[i + 2] = 'Y';
            }
            if (i + 3 < block.length) {
                block[i + 3] = 'Z';
            }
        }
        byte[] compressed = BabbleZstd.compress(block, 6, true, null);
        assertArrayEquals(block, Zstd.decompress(compressed, block.length));
        assertArrayEquals(block, BabbleZstd.decompress(compressed));
    }

    @Test
    public void formattedDictionariesWithOneAndTwoByteIdsAndErrorCases() {
        ZstdDictTrainer trainer = new ZstdDictTrainer(64 * 1024, 4096);
        for (int i = 0; i < 40; i++) {
            trainer.addSample(
                    ("{\"user\":\"alice_" + i + "\",\"role\":\"engineer\",\"region\":\"eu\"}\n")
                            .getBytes(StandardCharsets.UTF_8));
        }
        byte[] baseDict = trainer.trainSamples();

        // Patch dictId at bytes 4..7 to exercise 1-byte (dictIdFlag=1) and 2-byte (dictIdFlag=2)
        // frame header dictionary ID encodings.
        byte[] payload =
                "{\"user\":\"alice_7\",\"role\":\"engineer\",\"region\":\"eu\"}\n"
                        .repeat(10)
                        .getBytes(StandardCharsets.UTF_8);

        for (int customId : new int[] {42, 1000}) {
            byte[] patched = baseDict.clone();
            patched[4] = (byte) (customId & 0xFF);
            patched[5] = (byte) ((customId >>> 8) & 0xFF);
            patched[6] = (byte) ((customId >>> 16) & 0xFF);
            patched[7] = (byte) ((customId >>> 24) & 0xFF);

            ZstdDictionary dict = BabbleZstd.dictionary(patched);
            assertEquals(customId, dict.id());
            assertTrue(dict.isFormatted());

            byte[] comp = BabbleZstd.compress(payload, 5, true, dict);
            ZstdFrameInfo info = BabbleZstd.inspectFrame(comp);
            assertEquals(customId, info.dictId());
            assertArrayEquals(payload, BabbleZstd.decompress(comp, dict));

            try (ZstdDictDecompress jniDict = new ZstdDictDecompress(patched)) {
                assertArrayEquals(payload, Zstd.decompress(comp, jniDict, payload.length));
            }
        }

        // Corrupt formatted dictionary cases (dict.ba:49, 57, 74):
        // 1. Truncated repeat offsets (tables intact, cut mid-repeat-offsets)
        int contentLen = BabbleZstd.dictionary(baseDict).contentSize();
        byte[] truncRepDict = new byte[baseDict.length - contentLen - 6];
        System.arraycopy(baseDict, 0, truncRepDict, 0, truncRepDict.length);
        ZstdException exTruncRep =
                assertThrows(ZstdException.class, () -> BabbleZstd.dictionary(truncRepDict));
        assertEquals("DICTIONARY_CORRUPT", exTruncRep.kind());

        // 2. Out-of-range repeat offset (r1 = 0)
        byte[] badRepDict = baseDict.clone();
        int repOff = baseDict.length - contentLen - 12;
        badRepDict[repOff] = 0;
        badRepDict[repOff + 1] = 0;
        badRepDict[repOff + 2] = 0;
        badRepDict[repOff + 3] = 0;
        ZstdException exBadRep =
                assertThrows(ZstdException.class, () -> BabbleZstd.dictionary(badRepDict));
        assertEquals("DICTIONARY_CORRUPT", exBadRep.kind());

        // 3. Truncated formatted dictionary (magic + dictId only, missing entropy tables)
        byte[] truncDict = new byte[8];
        System.arraycopy(baseDict, 0, truncDict, 0, 8);
        ZstdException exTruncTables =
                assertThrows(ZstdException.class, () -> BabbleZstd.dictionary(truncDict));
        assertEquals("DICTIONARY_CORRUPT", exTruncTables.kind());
    }

    @Test
    public void craftedRfc8878EdgeBlocksAndCorruptionDiagnostics() {
        // Helper builds a Zstd frame with windowSize=1024 and one last compressed block.
        // 1. Valid 0-sequence compressed block with 3-byte RAW literals ("ABC")
        byte[] zeroSeqValid =
                singleCompressedBlockFrame(new byte[] {(byte) (3 << 3), 'A', 'B', 'C', 0x00});
        assertArrayEquals(
                "ABC".getBytes(StandardCharsets.UTF_8), BabbleZstd.decompress(zeroSeqValid));
        assertArrayEquals("ABC".getBytes(StandardCharsets.UTF_8), Zstd.decompress(zeroSeqValid, 3));

        // 2. Trailing byte after 0-sequence compressed block -> CORRUPTION
        byte[] zeroSeqTrailing =
                singleCompressedBlockFrame(new byte[] {(byte) (3 << 3), 'A', 'B', 'C', 0x00, 0x7F});
        assertCorruption(zeroSeqTrailing);

        // 3. Empty compressed block -> CORRUPTION
        assertCorruption(singleCompressedBlockFrame(new byte[0]));

        // 4. Truncated 2-byte and 3-byte RAW literal headers
        assertCorruption(singleCompressedBlockFrame(new byte[] {(byte) 0x04}));
        assertCorruption(singleCompressedBlockFrame(new byte[] {(byte) 0x0C, 0x01}));

        // 5. RLE literals missing literal byte
        assertCorruption(singleCompressedBlockFrame(new byte[] {(byte) ((5 << 3) | 1)}));

        // 6. Valid RLE literals + 0 sequences ("ZZZZZ")
        byte[] rleZeroSeq =
                singleCompressedBlockFrame(new byte[] {(byte) ((5 << 3) | 1), 'Z', 0x00});
        assertArrayEquals(
                "ZZZZZ".getBytes(StandardCharsets.UTF_8), BabbleZstd.decompress(rleZeroSeq));

        // 7. Truncated 3-byte, 4-byte, and 5-byte compressed literal headers
        assertCorruption(singleCompressedBlockFrame(new byte[] {0x02, 0x00}));
        assertCorruption(singleCompressedBlockFrame(new byte[] {0x0A, 0x00, 0x00}));
        assertCorruption(singleCompressedBlockFrame(new byte[] {0x0E, 0x00, 0x00, 0x00}));

        // 8. Treeless literals without prior Huffman table
        // litType=3 (TREELESS), sizeFormat=0 (3-byte header), regenSize=4, compSize=2 + 2 dummy
        // bytes
        int treelessHdr = 3 | (4 << 4) | (2 << 14);
        assertCorruption(
                singleCompressedBlockFrame(
                        new byte[] {
                            (byte) (treelessHdr & 0xFF),
                            (byte) ((treelessHdr >>> 8) & 0xFF),
                            (byte) ((treelessHdr >>> 16) & 0xFF),
                            0x01,
                            0x02,
                            0x00
                        }));

        // 9. Missing sequences header after literals
        assertCorruption(singleCompressedBlockFrame(new byte[] {(byte) (1 << 3), 'A'}));

        // 10. Truncated 2-byte and 3-byte sequence counts
        assertCorruption(singleCompressedBlockFrame(new byte[] {0x00, (byte) 0x80}));
        assertCorruption(singleCompressedBlockFrame(new byte[] {0x00, (byte) 0xFF, 0x01}));

        // 11. Missing sequence modes byte
        assertCorruption(singleCompressedBlockFrame(new byte[] {0x00, 0x01}));

        // 12. Reserved bits set in sequence modes byte
        assertCorruption(singleCompressedBlockFrame(new byte[] {0x00, 0x01, 0x01}));

        // 13. Truncated RLE sequence symbol (llMode=RLE=1 -> modesByte=0x40)
        assertCorruption(singleCompressedBlockFrame(new byte[] {0x00, 0x01, 0x40}));

        // 14. Invalid arguments (contentSize < -1, maxOutputSize < 0, bad slices)
        ZstdException badCs =
                assertThrows(ZstdException.class, () -> BabbleZstd.newEncoder(3, false, null, -2L));
        assertEquals("INVALID_ARGUMENT", badCs.kind());

        ZstdException badMaxOut =
                assertThrows(
                        ZstdException.class,
                        () -> BabbleZstd.decompress(zeroSeqValid, null, -1, 1024));
        assertEquals("INVALID_ARGUMENT", badMaxOut.kind());

        assertThrows(
                ZstdException.class,
                () -> BabbleZstd.compressSlice(new byte[4], -1, 2, 3, false, null));
        assertThrows(
                ZstdException.class,
                () -> BabbleZstd.compressSlice(new byte[4], 3, 5, 3, false, null));

        // 15. Streaming Decoder.finish(): draining buffered pending output + truncated EOF error
        byte[] sample =
                "Drain pending output on finish! ".repeat(50).getBytes(StandardCharsets.UTF_8);
        byte[] framed = BabbleZstd.compress(sample, 3, false, null);
        ZstdDecoder dec = BabbleZstd.newDecoder();
        byte[] tinyOut = new byte[1];
        ByteArrayOutputStream acc = new ByteArrayOutputStream();
        int inPos = 0;
        while (inPos < framed.length) {
            ZstdStepResult r = dec.step(framed, inPos, framed.length - inPos, tinyOut, 0, 1);
            if (r.produced() > 0) {
                acc.write(tinyOut, 0, r.produced());
            }
            inPos += r.consumed();
            if (dec.hasPendingOutput() && inPos == framed.length) {
                break;
            }
        }
        assertTrue(dec.hasPendingOutput(), "Expected pending output before finish()");
        acc.writeBytes(dec.finish());
        assertArrayEquals(sample, acc.toByteArray());

        // Truncated EOF throws TRUNCATED
        ZstdDecoder truncDec = BabbleZstd.newDecoder();
        truncDec.feed(framed, 0, framed.length - 2);
        ZstdException truncEx = assertThrows(ZstdException.class, truncDec::finish);
        assertEquals("TRUNCATED", truncEx.kind());
    }

    @Test
    public void xxhashOneShotMatchesReferenceVectors() throws Exception {
        Launcher launcher =
                Launcher.open(BabbleZstd.class.getClassLoader(), new StringWriter(), List.of());
        Module xxhashMod = launcher.loadModule("zstd/xxhash.ba");
        Callable xxh64 = (Callable) Members.select(xxhashMod, "xxh64", "xxhash");
        Callable xxh64Low32 = (Callable) Members.select(xxhashMod, "xxh64Low32", "xxhash");
        Callable stateCtor = (Callable) Members.select(xxhashMod, "Xxh64State", "xxhash");
        ScriptRuntime rt = new ScriptRuntime(null, null, null);

        // Official XXH64 test vectors:
        // empty, seed 0 -> 0xEF46DB3751D8E999L
        long hEmpty =
                ((Number) xxh64.call(rt, new Object[] {new byte[0], 0, -1, 0L}, null, null))
                        .longValue();
        assertEquals(0xEF46DB3751D8E999L, hEmpty);

        // empty, seed PRIME32_1 (0x9E3779B1L) -> 0xAC75FDA2929B17EFL
        long hEmptySeed =
                ((Number)
                                xxh64.call(
                                        rt,
                                        new Object[] {new byte[0], 0, -1, 0x9E3779B1L},
                                        null,
                                        null))
                        .longValue();
        assertEquals(0xAC75FDA2929B17EFL, hEmptySeed);

        // Short (< 32 bytes) and long (>= 64 bytes) inputs with explicit slice offset/len
        byte[] shortBuf = "hello world 12345".getBytes(StandardCharsets.UTF_8);
        int lowShort =
                ((Number)
                                xxh64Low32.call(
                                        rt,
                                        new Object[] {shortBuf, 0, shortBuf.length},
                                        null,
                                        null))
                        .intValue();
        long fullShort =
                ((Number)
                                xxh64.call(
                                        rt,
                                        new Object[] {shortBuf, 0, shortBuf.length, 0L},
                                        null,
                                        null))
                        .longValue();
        assertEquals((int) fullShort, lowShort);

        // Long input (>= 64 bytes) hitting the 32-byte 4-lane stripe loop + tail, matching
        // streaming
        byte[] longBuf = new byte[101];
        for (int i = 0; i < longBuf.length; i++) {
            longBuf[i] = (byte) ((i * 2654435761L) >>> 24);
        }
        long fullLong =
                ((Number) xxh64.call(rt, new Object[] {longBuf, 0, longBuf.length, 0L}, null, null))
                        .longValue();
        int lowLong =
                ((Number) xxh64Low32.call(rt, new Object[] {longBuf, 0, -1}, null, null))
                        .intValue();
        assertEquals((int) fullLong, lowLong);

        Object state = stateCtor.call(rt, new Object[] {0L}, null, null);
        ((Callable) Members.select(state, "update", "Xxh64State"))
                .call(rt, new Object[] {longBuf, 0, longBuf.length}, null, null);
        long streamLong =
                ((Number)
                                ((Callable) Members.select(state, "digest", "Xxh64State"))
                                        .call(rt, new Object[0], null, null))
                        .longValue();
        assertEquals(streamLong, fullLong);

        // Verify slice offset matches standalone copy
        byte[] sliceCopy = new byte[45];
        System.arraycopy(longBuf, 7, sliceCopy, 0, 45);
        long hSlice =
                ((Number) xxh64.call(rt, new Object[] {longBuf, 7, 45, 12345L}, null, null))
                        .longValue();
        long hCopy =
                ((Number) xxh64.call(rt, new Object[] {sliceCopy, 0, 45, 12345L}, null, null))
                        .longValue();
        assertEquals(hCopy, hSlice);
    }

    private static byte[] singleCompressedBlockFrame(byte[] blockPayload) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // ZSTD magic 0xFD2FB528 LE
        out.write(0x28);
        out.write(0xB5);
        out.write(0x2F);
        out.write(0xFD);
        // FHD: singleSegment=0, fcsFlag=0, checksum=0, dictIdFlag=0
        out.write(0x00);
        // Window descriptor: 0x00 -> windowSize = 1024 (maxBlockSize = 1024)
        out.write(0x00);
        // 3-byte block header: lastBlock=1, blockType=COMPRESSED(2), blockSize=blockPayload.length
        int bh = 1 | (2 << 1) | (blockPayload.length << 3);
        out.write(bh & 0xFF);
        out.write((bh >>> 8) & 0xFF);
        out.write((bh >>> 16) & 0xFF);
        out.write(blockPayload, 0, blockPayload.length);
        return out.toByteArray();
    }

    private static void assertCorruption(byte[] frame) {
        ZstdException ex = assertThrows(ZstdException.class, () -> BabbleZstd.decompress(frame));
        assertTrue(
                ex.kind().equals("CORRUPTION") || ex.kind().equals("TRUNCATED"),
                "Expected CORRUPTION or TRUNCATED, got: "
                        + ex.kind()
                        + " ("
                        + ex.getMessage()
                        + ")");
    }
}
