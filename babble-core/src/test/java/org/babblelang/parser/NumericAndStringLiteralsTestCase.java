package org.babblelang.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import org.antlr.v4.runtime.CommonToken;
import org.junit.jupiter.api.Test;

/** Direct Java-value unit tests for {@link NumericLiterals} and {@link StringLiterals} cores. */
public class NumericAndStringLiteralsTestCase {

    @Test
    public void testNumericLiteralRadicesUnderscoresAndBoundaries() {
        assertNull(NumericLiterals.leadingZeroError("0"));
        assertNull(NumericLiterals.leadingZeroError("0L"));
        assertNull(NumericLiterals.leadingZeroError("0x00"));
        assertNull(NumericLiterals.leadingZeroError("0b00"));
        assertNull(NumericLiterals.leadingZeroError("0o00"));
        assertTrue(NumericLiterals.leadingZeroError("00").contains("use 0o0 for octal"));
        assertTrue(NumericLiterals.leadingZeroError("0_0L").contains("use 0o0L for octal"));
        assertTrue(NumericLiterals.leadingZeroError("0755").contains("use 0o755 for octal"));
        assertTrue(NumericLiterals.leadingZeroError("0755L").contains("use 0o755L for octal"));

        assertTrue(NumericLiterals.isNonDecimal("0xFF"));
        assertTrue(NumericLiterals.isNonDecimal("0XFFL"));
        assertTrue(NumericLiterals.isNonDecimal("0b1010"));
        assertTrue(NumericLiterals.isNonDecimal("0B1010L"));
        assertTrue(NumericLiterals.isNonDecimal("0o77"));
        assertTrue(NumericLiterals.isNonDecimal("0O77L"));
        assertFalse(NumericLiterals.isNonDecimal("42"));
        assertFalse(NumericLiterals.isNonDecimal("0"));

        assertTrue(NumericLiterals.isHexFloat("0x1.0p0"));
        assertTrue(NumericLiterals.isHexFloat("0X1.8P-2f"));
        assertFalse(NumericLiterals.isHexFloat("1.5"));
        assertFalse(NumericLiterals.isHexFloat("0"));

        assertTrue(NumericLiterals.isZeroInteger("0"));
        assertTrue(NumericLiterals.isZeroInteger("0x0_0"));
        assertTrue(NumericLiterals.isZeroInteger("0b0_0L"));
        assertTrue(NumericLiterals.isZeroInteger("0o0l"));
        assertFalse(NumericLiterals.isZeroInteger("0x10"));
        assertFalse(NumericLiterals.isZeroInteger("0x"));

        assertEquals((byte) -1, NumericLiterals.parseByte("0xFF", false));
        assertEquals((byte) -128, NumericLiterals.parseByte("0x80", true));
        assertEquals((byte) -128, NumericLiterals.parseByte("128", true));
        assertThrows(NumberFormatException.class, () -> NumericLiterals.parseByte("0x100", false));
        assertThrows(NumberFormatException.class, () -> NumericLiterals.parseByte("0x81", true));

        assertEquals((short) -1, NumericLiterals.parseShort("0xFFFF", false));
        assertEquals((short) -32768, NumericLiterals.parseShort("0x8000", true));
        assertEquals((short) -32768, NumericLiterals.parseShort("32_768", true));
        assertThrows(
                NumberFormatException.class, () -> NumericLiterals.parseShort("0x1_0000", false));
        assertThrows(NumberFormatException.class, () -> NumericLiterals.parseShort("0x8001", true));

        assertEquals(0xFFFF_FFFFL, NumericLiterals.parseUnsignedIntMagnitude("0xFFFF_FFFF"));
        assertEquals(42L, NumericLiterals.parseUnsignedIntMagnitude("42"));
        assertEquals(Integer.MIN_VALUE, NumericLiterals.parseInt("0x8000_0000", false));
        assertEquals(Integer.MIN_VALUE, NumericLiterals.parseInt("0x8000_0000", true));
        assertEquals(Integer.MIN_VALUE, NumericLiterals.parseInt("2_147_483_648", true));
        assertEquals(-1L, NumericLiterals.parseLong("0xFFFF_FFFF_FFFF_FFFFL", false));
        assertEquals(1L, NumericLiterals.parseLong("0xFFFF_FFFF_FFFF_FFFFL", true));

        assertTrue(NumericLiterals.fitsInLong("0x1_0000_0000", false));
        assertFalse(NumericLiterals.fitsInLong("0x1_0000_0000_0000_0000", false));

        assertEquals(
                BigInteger.valueOf(-1),
                NumericLiterals.parseExactInteger("0xFFFF_FFFF", false, false));
        assertEquals(
                new BigInteger("10000000000000000", 16),
                NumericLiterals.parseExactInteger("0x1_0000_0000_0000_0000L", true, false));
        assertEquals(
                new BigInteger("-10000000000000000", 16),
                NumericLiterals.parseExactInteger("0x1_0000_0000_0000_0000", false, true));

        assertEquals(3.0f, NumericLiterals.parseFloat("0x1.8p1F", false));
        assertEquals(-1.5f, NumericLiterals.parseFloat("1_5.0e-1f", true));
        assertEquals(0.5d, NumericLiterals.parseDouble("0x1.0p-1D", false));
        assertEquals(-0.5d, NumericLiterals.parseDouble("0.5_0d", true));
    }

    @Test
    public void testStringLiteralsHexAndBracedUnicodeValidationAndUnescaping() {
        assertEquals(
                "A\u00ff\u03bb\uD83D\uDE80",
                StringLiterals.unescape("\"\\x41\\xff\\u{3bb}\\u{1F680}\""));
        assertEquals('\u00ff', StringLiterals.decodeChar("'\\xFF'"));
        assertEquals('\u03bb', StringLiterals.decodeChar("'\\u{03BB}'"));
        assertThrows(
                IllegalArgumentException.class, () -> StringLiterals.decodeChar("'\\u{1F680}'"));
        assertThrows(
                IllegalArgumentException.class,
                () -> StringLiterals.decode(new CommonToken(BabbleLexer.INT, "42")));

        // Single-line validation: valid vs invalid code points & char 16-bit width
        assertNull(
                StringLiterals.validateSingleLine(
                        new CommonToken(BabbleLexer.STRING, "\"\\x41\\u{10FFFF}\""), false));
        assertNull(
                StringLiterals.validateSingleLine(
                        new CommonToken(BabbleLexer.CHAR_LIT, "'\\u{FFFF}'"), true));

        for (String badStr :
                new String[] {
                    "\"\\u{}\"",
                    "\"\\u{110000}\"",
                    "\"\\u{D800}\"",
                    "\"\\u{DFFF}\"",
                    "\"\\u{1234567}\""
                }) {
            StringLiterals.LexicalError err =
                    StringLiterals.validateSingleLine(
                            new CommonToken(BabbleLexer.STRING, badStr), false);
            assertNotNull(err, badStr);
            assertTrue(err.invalidCodePoint(), badStr);
        }

        StringLiterals.LexicalError astralChar =
                StringLiterals.validateSingleLine(
                        new CommonToken(BabbleLexer.CHAR_LIT, "'\\u{10000}'"), true);
        assertNotNull(astralChar);
        assertTrue(astralChar.invalidCodePoint());
        assertTrue(astralChar.message().contains("exceeds 16-bit char range"));

        // Unterminated multiline incomplete \\x and \\u{ prefixes are classified atEnd = true
        StringLiterals.LexicalError incompleteHex =
                StringLiterals.validateUnterminated(
                        new CommonToken(
                                BabbleLexer.UNTERMINATED_MULTILINE_STRING, "\"\"\"\n  \\x4"),
                        false);
        assertTrue(incompleteHex.atEnd());

        StringLiterals.LexicalError incompleteBrace =
                StringLiterals.validateUnterminated(
                        new CommonToken(
                                BabbleLexer.UNTERMINATED_MULTILINE_STRING, "\"\"\"\n  \\u{1F6"),
                        false);
        assertTrue(incompleteBrace.atEnd());

        StringLiterals.LexicalError badHexInUnterm =
                StringLiterals.validateUnterminated(
                        new CommonToken(
                                BabbleLexer.UNTERMINATED_MULTILINE_STRING, "\"\"\"\n  \\x4G"),
                        false);
        assertFalse(badHexInUnterm.atEnd());

        StringLiterals.LexicalError badBraceInUnterm =
                StringLiterals.validateUnterminated(
                        new CommonToken(
                                BabbleLexer.UNTERMINATED_MULTILINE_STRING, "\"\"\"\n  \\u{12G"),
                        false);
        assertFalse(badBraceInUnterm.atEnd());
    }
}
