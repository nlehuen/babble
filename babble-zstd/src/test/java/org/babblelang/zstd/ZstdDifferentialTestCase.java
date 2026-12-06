package org.babblelang.zstd;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdCompressCtx;
import com.github.luben.zstd.ZstdDecompressCtx;
import com.github.luben.zstd.ZstdDictCompress;
import com.github.luben.zstd.ZstdDictDecompress;
import com.github.luben.zstd.ZstdDictTrainer;
import com.github.luben.zstd.ZstdInputStream;
import com.github.luben.zstd.ZstdOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Bidirectional differential fuzzing and RFC 8878 conformance suite comparing pure-Babble {@link
 * BabbleZstd} against Meta's reference C {@code libzstd} via test-only {@code zstd-jni} ({@code
 * BIP060-D10}, {@code BIP060-I7}).
 */
public class ZstdDifferentialTestCase {

    private static List<byte[]> corpus() {
        List<byte[]> samples = new ArrayList<>();
        samples.add(new byte[0]);
        samples.add(new byte[] {0});
        samples.add(new byte[] {42});
        samples.add(new byte[] {1, 2, 3});
        samples.add("Hello, Zstandard in pure Babble!".getBytes(StandardCharsets.UTF_8));

        // Pure RLE
        byte[] rle = new byte[5000];
        Arrays.fill(rle, (byte) 0xAB);
        samples.add(rle);

        // Structured repetitive text/JSON
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 400; i++) {
            sb.append("{\"id\":")
                    .append(i)
                    .append(",\"user\":\"alice_")
                    .append(i % 17)
                    .append("\",\"active\":")
                    .append(i % 2 == 0)
                    .append(",\"payload\":\"repeat_block_0123456789_abcdef\"}\n");
        }
        samples.add(sb.toString().getBytes(StandardCharsets.UTF_8));

        // All 256 byte values repeated
        byte[] allBytes = new byte[4096];
        for (int i = 0; i < allBytes.length; i++) {
            allBytes[i] = (byte) (i ^ ((i >>> 8) * 13));
        }
        samples.add(allBytes);

        // High-entropy incompressible random data (exercises RAW block fallback)
        Random rng = new Random(0xC0FFEE1234L);
        byte[] rndSmall = new byte[333];
        rng.nextBytes(rndSmall);
        samples.add(rndSmall);
        byte[] rndLarge = new byte[65537];
        rng.nextBytes(rndLarge);
        samples.add(rndLarge);

        // Multi-block (> 128 KiB) mixed compressible + RLE + random
        byte[] multi = new byte[300_000];
        for (int i = 0; i < 140_000; i++) {
            multi[i] =
                    (byte)
                            ("the quick brown fox jumps over the lazy dog 0123456789\n"
                                    .charAt(i % 55));
        }
        Arrays.fill(multi, 140_000, 210_000, (byte) 0x55);
        byte[] midRand = new byte[40_000];
        rng.nextBytes(midRand);
        System.arraycopy(midRand, 0, multi, 210_000, midRand.length);
        for (int i = 250_000; i < multi.length; i++) {
            multi[i] = multi[i - 250_000];
        }
        samples.add(multi);
        return samples;
    }

    private static byte[] zstdJniDecompressStream(byte[] compressed) throws IOException {
        try (ZstdInputStream zin = new ZstdInputStream(new ByteArrayInputStream(compressed))) {
            return zin.readAllBytes();
        }
    }

    private static byte[] zstdJniCompressWithChecksum(byte[] src, int level, boolean checksum) {
        try (ZstdCompressCtx ctx = new ZstdCompressCtx()) {
            ctx.setLevel(level);
            ctx.setChecksum(checksum);
            return ctx.compress(src);
        }
    }

    @Test
    public void libzstdCompressToBabbleDecompressAcrossLevels1To22() throws Exception {
        int[] levels = {1, 2, 3, 5, 7, 10, 13, 16, 19, 20, 22};
        for (byte[] sample : corpus()) {
            for (int level : levels) {
                boolean checksum = (level % 2 == 1);
                byte[] compressed = zstdJniCompressWithChecksum(sample, level, checksum);
                byte[] decoded = BabbleZstd.decompress(compressed);
                assertArrayEquals(
                        sample,
                        decoded,
                        "Mismatch decoding libzstd level "
                                + level
                                + " checksum="
                                + checksum
                                + " size="
                                + sample.length);

                ZstdFrameInfo info = BabbleZstd.inspectFrame(compressed);
                assertTrue(info.isStandard());
                assertEquals(checksum, info.hasChecksum());
                assertEquals((long) sample.length, info.contentSize());
            }
        }
    }

    @Test
    public void libzstdStreamingNoContentSizeToBabbleDecompress() throws Exception {
        for (byte[] sample : corpus()) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (ZstdOutputStream zos = new ZstdOutputStream(baos, 5)) {
                zos.setChecksum(true);
                zos.write(sample);
            }
            byte[] compressed = baos.toByteArray();
            ZstdFrameInfo info = BabbleZstd.inspectFrame(compressed);
            assertTrue(info.isStandard());
            if (sample.length > 0) {
                assertNull(info.contentSize());
            }
            assertTrue(info.hasChecksum());
            assertArrayEquals(sample, BabbleZstd.decompress(compressed));
        }
    }

    @Test
    public void babbleCompressToLibzstdDecompressAcrossAllLevels1To19() throws Exception {
        List<byte[]> samples = corpus();
        // Test every single level 1..19 on medium structured + random + RLE + empty,
        // and representative levels across all 5 strategies on the 300 KiB multi-block sample.
        for (int level = BabbleZstd.MIN_LEVEL; level <= BabbleZstd.MAX_LEVEL; level++) {
            boolean checksum = (level % 2 == 0);
            String strat = BabbleZstd.strategyForLevel(level);
            assertTrue(
                    List.of("FAST", "DFAST", "GREEDY", "LAZY", "LAZY2").contains(strat),
                    "Unexpected strategy: " + strat);
            for (int si = 0; si < samples.size(); si++) {
                byte[] sample = samples.get(si);
                if (sample.length > 100_000
                        && level != 1
                        && level != 3
                        && level != 6
                        && level != 10
                        && level != 15
                        && level != 19) {
                    continue;
                }
                byte[] compressed = BabbleZstd.compress(sample, level, checksum, null);
                assertTrue(
                        compressed.length <= BabbleZstd.compressBound(sample.length),
                        "compressBound exceeded at level " + level + " len=" + sample.length);
                byte[] jniDecoded = zstdJniDecompressStream(compressed);
                assertArrayEquals(
                        sample,
                        jniDecoded,
                        "libzstd mismatch for Babble level=" + level + " sample=" + si);
                byte[] babbleDecoded = BabbleZstd.decompress(compressed);
                assertArrayEquals(
                        sample,
                        babbleDecoded,
                        "Babble self-decode mismatch for level=" + level + " sample=" + si);
            }
        }
    }

    @Test
    public void rawAndFormattedDictionariesBidirectionalWithLibzstd() throws Exception {
        // Train a real formatted RFC 8878 §5 (0xEC30A437) dictionary with libzstd's
        // ZstdDictTrainer.
        ZstdDictTrainer trainer = new ZstdDictTrainer(256 * 1024, 16 * 1024);
        List<byte[]> records = new ArrayList<>();
        for (int i = 0; i < 80; i++) {
            String rec =
                    "{\"event\":\"order_created\",\"region\":\"eu-west-"
                            + (i % 4)
                            + "\",\"customer_id\":"
                            + (10000 + i)
                            + ",\"currency\":\"EUR\",\"items\":[{\"sku\":\"BABBLE-ZSTD-"
                            + (i % 9)
                            + "\",\"qty\":"
                            + (1 + (i % 5))
                            + "}]}";
            byte[] b = rec.getBytes(StandardCharsets.UTF_8);
            records.add(b);
            trainer.addSample(b);
        }
        byte[] formattedDictBytes = trainer.trainSamples();
        ZstdDictionary formattedDict = BabbleZstd.dictionary(formattedDictBytes);
        assertTrue(formattedDict.isFormatted());
        assertNotEquals(0, formattedDict.id());
        assertTrue(formattedDict.contentSize() > 0);

        // Also force rawDictionary on bytes starting with 0xEC30A437 (BIP060-D6)
        ZstdDictionary forcedRaw = BabbleZstd.rawDictionary(formattedDictBytes);
        assertFalse(forcedRaw.isFormatted());
        assertEquals(0, forcedRaw.id());
        assertEquals(formattedDictBytes.length, forcedRaw.contentSize());

        byte[] rawDictBytes =
                "{\"event\":\"order_created\",\"region\":\"eu-west-0\",\"currency\":\"EUR\",\"items\":[{\"sku\":\"BABBLE-ZSTD-0\"}]}"
                        .repeat(40)
                        .getBytes(StandardCharsets.UTF_8);
        ZstdDictionary rawDict = BabbleZstd.dictionary(rawDictBytes);
        assertFalse(rawDict.isFormatted());
        assertEquals(0, rawDict.id());

        try (ZstdDictCompress jniFmtC = new ZstdDictCompress(formattedDictBytes, 5);
                ZstdDictDecompress jniFmtD = new ZstdDictDecompress(formattedDictBytes);
                ZstdDictCompress jniRawC = new ZstdDictCompress(rawDictBytes, 5);
                ZstdDictDecompress jniRawD = new ZstdDictDecompress(rawDictBytes)) {
            for (int i = 0; i < 10; i++) {
                byte[] sample = records.get(i);

                // 1. libzstd formatted dict -> Babble decompress
                byte[] cJniFmt = Zstd.compress(sample, jniFmtC);
                assertEquals(formattedDict.id(), BabbleZstd.inspectFrame(cJniFmt).dictId());
                assertArrayEquals(sample, BabbleZstd.decompress(cJniFmt, formattedDict));

                // Missing dict -> DICTIONARY_MISMATCH
                ZstdException missingEx =
                        assertThrows(ZstdException.class, () -> BabbleZstd.decompress(cJniFmt));
                assertEquals("DICTIONARY_MISMATCH", missingEx.kind());

                // 2. Babble formatted dict -> libzstd decompress + Babble decompress
                byte[] cBabFmt = BabbleZstd.compress(sample, 5, true, formattedDict);
                assertEquals(formattedDict.id(), BabbleZstd.inspectFrame(cBabFmt).dictId());
                try (ZstdDecompressCtx dctx = new ZstdDecompressCtx()) {
                    dctx.loadDict(jniFmtD);
                    assertArrayEquals(sample, dctx.decompress(cBabFmt, sample.length));
                }
                assertArrayEquals(sample, BabbleZstd.decompress(cBabFmt, formattedDict));

                // 3. libzstd raw dict -> Babble decompress
                byte[] cJniRaw = Zstd.compress(sample, jniRawC);
                assertArrayEquals(sample, BabbleZstd.decompress(cJniRaw, rawDict));

                // 4. Babble raw dict -> libzstd decompress + Babble decompress
                byte[] cBabRaw = BabbleZstd.compress(sample, 4, true, rawDict);
                try (ZstdDecompressCtx dctx = new ZstdDecompressCtx()) {
                    dctx.loadDict(jniRawD);
                    assertArrayEquals(sample, dctx.decompress(cBabRaw, sample.length));
                }
                assertArrayEquals(sample, BabbleZstd.decompress(cBabRaw, rawDict));
            }
        }
    }

    @Test
    public void concatenatedAndSkippableFrames() throws Exception {
        byte[] a =
                "first frame content repeated repeated repeated!".getBytes(StandardCharsets.UTF_8);
        byte[] b = new byte[2000];
        Arrays.fill(b, (byte) 'Z');
        byte[] c = "third frame after skippable".getBytes(StandardCharsets.UTF_8);

        byte[] fa = BabbleZstd.compress(a, 3, true, null);
        byte[] skip0 = BabbleZstd.writeSkippableFrame(new byte[0], 0);
        byte[] skip15 =
                BabbleZstd.writeSkippableFrame("metadata-tag".getBytes(StandardCharsets.UTF_8), 15);
        byte[] fb = zstdJniCompressWithChecksum(b, 6, true);
        byte[] fc = BabbleZstd.compress(c, 9, false, null);

        ZstdFrameInfo skipInfo = BabbleZstd.inspectFrame(skip15);
        assertTrue(skipInfo.isSkippable());
        assertEquals(12L, skipInfo.skippableSize());
        assertEquals(8, skipInfo.headerSize());

        ByteArrayOutputStream concat = new ByteArrayOutputStream();
        concat.write(fa);
        concat.write(skip0);
        concat.write(fb);
        concat.write(skip15);
        concat.write(fc);
        byte[] all = concat.toByteArray();

        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        expected.write(a);
        expected.write(b);
        expected.write(c);

        assertArrayEquals(expected.toByteArray(), BabbleZstd.decompress(all));
        assertArrayEquals(expected.toByteArray(), zstdJniDecompressStream(all));
    }

    @Test
    public void streamingStepBackpressureTinyBuffersAndReset() throws Exception {
        // Include a 128 KiB RLE block that expands massively into a 17-byte dst buffer!
        byte[] payload = new byte[150_000];
        Arrays.fill(payload, 0, 131_072, (byte) 0x77);
        for (int i = 131_072; i < payload.length; i++) {
            payload[i] = (byte) ((i * 31) & 0x7F);
        }

        // Streaming Encoder with tiny 19-byte dst buffer and explicit flushStep/finishStep
        ZstdEncoder enc = BabbleZstd.newEncoder(3, true, null, payload.length);
        ByteArrayOutputStream compOut = new ByteArrayOutputStream();
        byte[] tinyDst = new byte[19];
        int inPos = 0;
        Random rng = new Random(42);
        while (inPos < payload.length || enc.hasPendingOutput()) {
            int chunk = Math.min(payload.length - inPos, 1 + rng.nextInt(4096));
            ZstdStepResult r = enc.step(payload, inPos, chunk, tinyDst, 0, tinyDst.length);
            if (r.produced() > 0) {
                compOut.write(tinyDst, 0, r.produced());
            }
            inPos += r.consumed();
            if (inPos == 50_000) {
                while (true) {
                    ZstdStepResult fr = enc.flushStep(tinyDst, 0, tinyDst.length);
                    if (fr.produced() > 0) {
                        compOut.write(tinyDst, 0, fr.produced());
                    }
                    if (fr.done()) {
                        break;
                    }
                }
            }
        }
        while (true) {
            ZstdStepResult r = enc.finishStep(tinyDst, 0, tinyDst.length);
            if (r.produced() > 0) {
                compOut.write(tinyDst, 0, r.produced());
            }
            if (r.done()) {
                break;
            }
        }
        assertEquals(payload.length, enc.bytesRead());
        byte[] compressed = compOut.toByteArray();
        assertArrayEquals(payload, zstdJniDecompressStream(compressed));

        // Streaming Decoder with 1-byte src chunks and 17-byte dst buffer
        ZstdDecoder dec = BabbleZstd.newDecoder();
        ByteArrayOutputStream decOut = new ByteArrayOutputStream();
        byte[] tinyOut = new byte[17];
        int pos = 0;
        while (pos < compressed.length || dec.hasPendingOutput()) {
            int chunk = pos < compressed.length ? 1 : 0;
            ZstdStepResult r = dec.step(compressed, pos, chunk, tinyOut, 0, tinyOut.length);
            if (r.produced() > 0) {
                decOut.write(tinyOut, 0, r.produced());
            }
            pos += r.consumed();
        }
        assertTrue(dec.isAtFrameBoundary());
        assertEquals(payload.length, dec.bytesWritten());
        assertArrayEquals(payload, decOut.toByteArray());

        // Allocating wrappers + reset() reuse
        enc.reset(null, -1L);
        byte[] msg2 = "reset reuse test payload ".repeat(100).getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream c2 = new ByteArrayOutputStream();
        c2.write(enc.write(msg2, 0, 100));
        c2.write(enc.flush());
        c2.write(enc.write(msg2, 100, msg2.length - 100));
        c2.write(enc.finish());

        dec.reset();
        ByteArrayOutputStream d2 = new ByteArrayOutputStream();
        byte[] c2Bytes = c2.toByteArray();
        d2.write(dec.feed(c2Bytes, 0, c2Bytes.length / 2));
        d2.write(dec.feed(c2Bytes, c2Bytes.length / 2, c2Bytes.length - c2Bytes.length / 2));
        d2.write(dec.finish());
        assertArrayEquals(msg2, d2.toByteArray());
    }

    @Test
    public void errorKindsAndAdversarialFuzzingNeverCrash() {
        // 1. Empty input: decompress -> empty; inspectFrame -> TRUNCATED
        assertArrayEquals(new byte[0], BabbleZstd.decompress(new byte[0]));
        assertEquals(
                "TRUNCATED",
                assertThrows(ZstdException.class, () -> BabbleZstd.inspectFrame(new byte[0]))
                        .kind());

        // 2. INVALID_ARGUMENT checks
        assertEquals(
                "INVALID_ARGUMENT",
                assertThrows(ZstdException.class, () -> BabbleZstd.compress(new byte[4], 0))
                        .kind());
        assertEquals(
                "INVALID_ARGUMENT",
                assertThrows(ZstdException.class, () -> BabbleZstd.compress(new byte[4], 20))
                        .kind());
        assertEquals(
                "INVALID_ARGUMENT",
                assertThrows(
                                ZstdException.class,
                                () -> BabbleZstd.writeSkippableFrame(new byte[0], 16))
                        .kind());
        assertEquals(
                "INVALID_ARGUMENT",
                assertThrows(ZstdException.class, () -> BabbleZstd.compressBound(-1)).kind());

        // 3. CHECKSUM_MISMATCH
        byte[] valid =
                BabbleZstd.compress(
                        "checksum test data".repeat(20).getBytes(StandardCharsets.UTF_8),
                        3,
                        true,
                        null);
        byte[] badCsum = valid.clone();
        badCsum[badCsum.length - 1] ^= 1;
        assertEquals(
                "CHECKSUM_MISMATCH",
                assertThrows(ZstdException.class, () -> BabbleZstd.decompress(badCsum)).kind());

        // 4. CONTENT_SIZE_MISMATCH on streaming Encoder
        ZstdEncoder enc = BabbleZstd.newEncoder(3, false, null, 10L);
        assertEquals(
                "CONTENT_SIZE_MISMATCH",
                assertThrows(ZstdException.class, () -> enc.write(new byte[11])).kind());
        ZstdEncoder encShort = BabbleZstd.newEncoder(3, false, null, 10L);
        encShort.write(new byte[5]);
        assertEquals(
                "CONTENT_SIZE_MISMATCH",
                assertThrows(ZstdException.class, encShort::finish).kind());

        // 5. LIMIT_EXCEEDED
        byte[] bigRle = new byte[4096];
        Arrays.fill(bigRle, (byte) 7);
        byte[] compRle = BabbleZstd.compress(bigRle, 3, false, null);
        assertEquals(
                "LIMIT_EXCEEDED",
                assertThrows(
                                ZstdException.class,
                                () ->
                                        BabbleZstd.decompress(
                                                compRle,
                                                null,
                                                100,
                                                BabbleZstd.DEFAULT_MAX_WINDOW_SIZE))
                        .kind());

        // 6. DICTIONARY_CORRUPT (formatted magic followed by garbage)
        byte[] badDict =
                new byte[] {0x37, (byte) 0xA4, 0x30, (byte) 0xEC, 1, 2, 3, 4, (byte) 0xFF, 0};
        assertEquals(
                "DICTIONARY_CORRUPT",
                assertThrows(ZstdException.class, () -> BabbleZstd.dictionary(badDict)).kind());

        // 7. Continuous deterministic bit-flip / truncation / garbage fuzzing (300 trials)
        Random rng = new Random(0xBEEF2026L);
        byte[] seedPayload =
                "The quick brown fox jumps over the lazy dog. 0123456789! "
                        .repeat(40)
                        .getBytes(StandardCharsets.UTF_8);
        byte[] baseFrame = BabbleZstd.compress(seedPayload, 5, true, null);
        for (int trial = 0; trial < 300; trial++) {
            byte[] mutated;
            int mode = trial % 3;
            if (mode == 0) {
                // Truncation
                int cut = rng.nextInt(baseFrame.length);
                mutated = Arrays.copyOf(baseFrame, cut);
            } else if (mode == 1) {
                // 1..3 bit flips
                mutated = baseFrame.clone();
                int flips = 1 + rng.nextInt(3);
                for (int f = 0; f < flips; f++) {
                    int idx = rng.nextInt(mutated.length);
                    mutated[idx] ^= (byte) (1 << rng.nextInt(8));
                }
            } else {
                // Random garbage starting with valid Zstd magic
                mutated = new byte[4 + rng.nextInt(64)];
                rng.nextBytes(mutated);
                mutated[0] = 0x28;
                mutated[1] = (byte) 0xB5;
                mutated[2] = 0x2F;
                mutated[3] = (byte) 0xFD;
            }
            try {
                BabbleZstd.decompress(mutated, null, 1024 * 1024, 1024 * 1024);
            } catch (ZstdException expected) {
                // Expected: every corrupted input throws ZstdException, never uncaught JVM error.
                assertTrue(expected.kind() != null && !expected.kind().isEmpty());
            }
        }
    }
}
