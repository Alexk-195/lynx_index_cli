// @file_purpose Tests of CrockfordBase32Luhn32: round trip, check character, lookalike normalisation, separators and rejected input
// @keywords CrockfordBase32Luhn32Test Crockford Base32 Luhn mod 32 encodeWithCheck decodeAndVerify checksum
import lynxindex.CrockfordBase32Luhn32;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class CrockfordBase32Luhn32Test {

    @Test
    void roundTrip() {
        byte[] data = "OK".getBytes(StandardCharsets.UTF_8);
        String encoded = CrockfordBase32Luhn32.encodeWithCheck(data);
        assertArrayEquals(data, CrockfordBase32Luhn32.decodeAndVerify(encoded));
    }

    @Test
    void roundTripHighBitSet() {
        byte[] data = {(byte) 0xFF, (byte) 0x80, 0x01};
        assertArrayEquals(data, CrockfordBase32Luhn32.decodeAndVerify(CrockfordBase32Luhn32.encodeWithCheck(data)));
    }

    @Test
    void singleCharacterChangeIsDetected() {
        String encoded = CrockfordBase32Luhn32.encodeWithCheck("hello".getBytes(StandardCharsets.UTF_8));
        String alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
        for (int i = 0; i < encoded.length(); i++) {
            for (char c : alphabet.toCharArray()) {
                if (c == encoded.charAt(i)) continue;
                String changed = encoded.substring(0, i) + c + encoded.substring(i + 1);
                assertThrows(IllegalArgumentException.class, () -> CrockfordBase32Luhn32.decodeAndVerify(changed),
                        "substitution at " + i + " to " + c);
            }
        }
    }

    @Test
    void lowerCaseSeparatorsAndLookalikesAreAccepted() {
        byte[] data = "lynx".getBytes(StandardCharsets.UTF_8);
        String encoded = CrockfordBase32Luhn32.encodeWithCheck(data);
        String variant = encoded.toLowerCase().replace("1", "l").replace("0", "o");
        String spaced = variant.substring(0, 3) + "-" + variant.substring(3, 5) + " " + variant.substring(5);
        assertArrayEquals(data, CrockfordBase32Luhn32.decodeAndVerify(spaced));
    }

    @Test
    void zeroPayload() {
        String encoded = CrockfordBase32Luhn32.encodeWithCheck(new byte[]{0});
        assertArrayEquals(new byte[]{0}, CrockfordBase32Luhn32.decodeAndVerify(encoded));
    }

    @Test
    void invalidInputIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> CrockfordBase32Luhn32.encodeWithCheck(null));
        assertThrows(IllegalArgumentException.class, () -> CrockfordBase32Luhn32.encodeWithCheck(new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> CrockfordBase32Luhn32.decodeAndVerify(null));
        assertThrows(IllegalArgumentException.class, () -> CrockfordBase32Luhn32.decodeAndVerify("A"));
        assertThrows(IllegalArgumentException.class, () -> CrockfordBase32Luhn32.decodeAndVerify("AB*C"));
        assertThrows(IllegalArgumentException.class, () -> CrockfordBase32Luhn32.decodeAndVerify("ABÄC"));
    }

    @Test
    void leadingZeroBytesAreNotPreserved() {
        // Documented limitation: the byte array is treated as an unsigned number, so leading 0x00 bytes are lost.
        byte[] decoded = CrockfordBase32Luhn32.decodeAndVerify(CrockfordBase32Luhn32.encodeWithCheck(new byte[]{0, 0, 7}));
        assertArrayEquals(new byte[]{7}, decoded);
    }
}
