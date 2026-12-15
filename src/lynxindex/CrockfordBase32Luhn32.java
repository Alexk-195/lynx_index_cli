// @file_purpose Crockford Base32 encoding of a byte array with one trailing Luhn mod 32 check character, and verified decoding
// @keywords Crockford Base32 Luhn mod 32 check digit checksum encodeWithCheck decodeAndVerify BigInteger alphabet
package lynxindex;

import java.math.BigInteger;
import java.util.Arrays;

public final class CrockfordBase32Luhn32 {

    // 32-character Crockford alphabet omitting I, L, O, and U to avoid visual confusion.
    private static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final int BASE = 32;
    private static final BigInteger MASK_5_BITS = BigInteger.valueOf(0x1F);

    // Lookup table mapping ASCII codes (0..127) to 5-bit values (0..31), or -1 if invalid.
    private static final int[] ASCII_TO_VAL = new int[128];

    static {
        Arrays.fill(ASCII_TO_VAL, -1);

        // Map the 32 canonical symbols (both uppercase and lowercase).
        for (int i = 0; i < ALPHABET.length(); i++) {
            char c = ALPHABET.charAt(i);
            ASCII_TO_VAL[c] = i;
            if (c >= 'A' && c <= 'Z') {
                ASCII_TO_VAL[Character.toLowerCase(c)] = i;
            }
        }

        // Normalize visual lookalikes on decode as specified by Crockford Base32.
        ASCII_TO_VAL['I'] = 1;
        ASCII_TO_VAL['i'] = 1;
        ASCII_TO_VAL['L'] = 1;
        ASCII_TO_VAL['l'] = 1;
        ASCII_TO_VAL['O'] = 0;
        ASCII_TO_VAL['o'] = 0;
    }

    private CrockfordBase32Luhn32() {
        // Utility class; prevent instantiation.
    }

    /**
     * Computes the Luhn mod 32 check digit (0..31) for a sequence of payload symbol values.
     */
    private static int computeLuhnMod32Check(int[] payloadValues) {
        int sum = 0;
        // Rightmost payload symbol sits immediately left of the check symbol (weight 1), so start at 2.
        int factor = 2;

        for (int i = payloadValues.length - 1; i >= 0; i--) {
            int product = payloadValues[i] * factor;
            // Fold carry across base 32 (since product < 64, quotient is at most 1).
            int addend = (product / BASE) + (product % BASE);
            sum += addend;
            factor = (factor == 2) ? 1 : 2;
        }

        return (BASE - (sum % BASE)) % BASE;
    }

    /**
     * Verifies that the full symbol sequence (payload + trailing check symbol) satisfies Luhn mod 32.
     */
    private static boolean verifyLuhnMod32(int[] fullValues) {
        int sum = 0;
        // Start at weight 1 on the trailing check character, then alternate 2, 1, 2... moving left.
        int factor = 1;

        for (int i = fullValues.length - 1; i >= 0; i--) {
            int product = fullValues[i] * factor;
            int addend = (product / BASE) + (product % BASE);
            sum += addend;
            factor = (factor == 1) ? 2 : 1;
        }

        return (sum % BASE) == 0;
    }

    /**
     * Encodes a non-empty byte array into Crockford Base32 plus one Luhn mod 32 check character.
     */
    public static String encodeWithCheck(byte[] data) {
        if (data == null || data.length == 0) {
            throw new IllegalArgumentException("Input data must not be null or empty");
        }

        BigInteger value = new BigInteger(1, data);
        int[] payloadValues;

        if (value.equals(BigInteger.ZERO)) {
            payloadValues = new int[]{0};
        } else {
            // Extract 5-bit groups from least-significant to most-significant, then reverse.
            int estimatedGroups = (value.bitLength() + 4) / 5;
            int[] reversed = new int[estimatedGroups];
            int count = 0;
            BigInteger current = value;

            while (current.signum() > 0) {
                reversed[count++] = current.and(MASK_5_BITS).intValueExact();
                current = current.shiftRight(5);
            }

            payloadValues = new int[count];
            for (int i = 0; i < count; i++) {
                payloadValues[i] = reversed[count - 1 - i];
            }
        }

        int checkIndex = computeLuhnMod32Check(payloadValues);

        // Build output string: payload symbols followed by the single Luhn mod 32 check character.
        StringBuilder out = new StringBuilder(payloadValues.length + 1);
        for (int symVal : payloadValues) {
            out.append(ALPHABET.charAt(symVal));
        }
        out.append(ALPHABET.charAt(checkIndex));
        return out.toString();
    }

    /**
     * Decodes a Crockford Base32 string with a trailing Luhn mod 32 check character and verifies it.
     */
    public static byte[] decodeAndVerify(String encoded) {
        if (encoded == null) {
            throw new IllegalArgumentException("Encoded string must not be null");
        }

        // Strip optional hyphens and spaces used for human readability.
        String cleaned = encoded.replace("-", "").replace(" ", "");
        if (cleaned.length() < 2) {
            throw new IllegalArgumentException("Encoded string must contain payload and check character");
        }

        int len = cleaned.length();
        int[] fullValues = new int[len];

        for (int i = 0; i < len; i++) {
            char c = cleaned.charAt(i);
            int symVal = lookupValue(c);
            if (symVal < 0 || symVal >= BASE) {
                throw new IllegalArgumentException("Invalid character at index " + i + ": " + c);
            }
            fullValues[i] = symVal;
        }

        // Verify redundancy across all symbols including the trailing check character.
        if (!verifyLuhnMod32(fullValues)) {
            throw new IllegalArgumentException("Luhn mod 32 checksum verification failed");
        }

        // Reconstruct the unsigned integer from the payload symbols (excluding the last char).
        BigInteger value = BigInteger.ZERO;
        for (int i = 0; i < len - 1; i++) {
            value = value.shiftLeft(5).or(BigInteger.valueOf(fullValues[i]));
        }

        byte[] rawBytes = value.toByteArray();
        // BigInteger.toByteArray() may prepend a 0x00 sign byte when the most-significant bit is 1.
        if (rawBytes.length > 1 && rawBytes[0] == 0) {
            return Arrays.copyOfRange(rawBytes, 1, rawBytes.length);
        }
        return rawBytes;
    }

    private static int lookupValue(char c) {
        if (c >= ASCII_TO_VAL.length) {
            return -1;
        }
        return ASCII_TO_VAL[c];
    }
}
