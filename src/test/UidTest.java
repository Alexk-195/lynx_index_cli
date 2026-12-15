// @file_purpose Unit tests for Uid: format and parse round trips, prefix and case handling, lookalikes, plain numbers and every decode error
// @keywords Uid format parse round trip check character lookalike prefix plain number too large invalid UID probable typo
import lynxindex.Uid;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class UidTest {

    private static final long[] IDS = {1, 2, 31, 32, 33, 255, 256, 1000, 65535, 1L << 31, (1L << 32) + 7, 1L << 40,
        (1L << 40) + 12345, Long.MAX_VALUE};

    @Test
    void roundTrip_fileAndChunk_manyIds() {
        for (Uid.Kind kind : Uid.Kind.values()) {
            for (long id : IDS) {
                String uid = Uid.format(kind, id);
                assertTrue(uid.startsWith(kind.prefix + "-"), uid);
                assertEquals(uid, uid.toUpperCase(), "output is upper case");
                Uid.Parsed p = Uid.parse(Uid.Kind.FILE, uid);
                assertEquals(kind, p.kind(), uid);
                assertEquals(id, p.id(), uid);
                assertFalse(p.plain());
            }
        }
    }

    @Test
    void roundTrip_consecutiveIds() {
        for (long id = 1; id <= 5000; id++) {
            assertEquals(id, Uid.parse(Uid.Kind.CHUNK, Uid.format(Uid.Kind.CHUNK, id)).id());
        }
    }

    @Test
    void format_shape_isPrefixPayloadCheck() {
        // shortest payload: ids below 32 need one symbol plus the check character
        assertEquals(4, Uid.format(Uid.Kind.FILE, 1).length(), "F- + 1 payload + 1 check");
        assertTrue(Uid.format(Uid.Kind.FILE, 1000).matches("F-[0-9A-Z]{3,4}"));
    }

    @Test
    void parse_prefixAndCase_anyCase() {
        String uid = Uid.format(Uid.Kind.CHUNK, 123456);
        assertEquals(123456, Uid.parse(Uid.Kind.FILE, uid.toLowerCase()).id());
        assertEquals(Uid.Kind.CHUNK, Uid.parse(Uid.Kind.FILE, uid.toLowerCase()).kind());
        assertEquals(123456, Uid.parse(Uid.Kind.FILE, "  " + uid + "  ").id());
    }

    @Test
    void parse_hyphenAndSpaceInsidePayload_accepted() {
        String uid = Uid.format(Uid.Kind.FILE, 1L << 40);
        String payload = uid.substring(2);
        String spaced = "F-" + payload.substring(0, 3) + "-" + payload.substring(3, 5) + " " + payload.substring(5);
        assertEquals(1L << 40, Uid.parse(Uid.Kind.FILE, spaced).id());
    }

    @Test
    void parse_lookalikes_IandLandO() {
        // find an id whose payload has a 1 or a 0 and swap in the lookalikes
        for (long id = 1; id < 3000; id++) {
            String uid = Uid.format(Uid.Kind.FILE, id);
            String payload = uid.substring(2);
            if (payload.contains("1") || payload.contains("0")) {
                String alt = "F-" + payload.replace('1', 'l').replace('0', 'o');
                assertEquals(id, Uid.parse(Uid.Kind.FILE, alt).id(), alt);
                alt = "F-" + payload.replace('1', 'I').replace('0', 'O');
                assertEquals(id, Uid.parse(Uid.Kind.FILE, alt).id(), alt);
            }
        }
    }

    @Test
    void parse_plainNumber_readAsExpectedKind() {
        Uid.Parsed f = Uid.parse(Uid.Kind.FILE, "42");
        assertEquals(Uid.Kind.FILE, f.kind());
        assertEquals(42, f.id());
        assertTrue(f.plain());
        Uid.Parsed c = Uid.parse(Uid.Kind.CHUNK, " 9007199254740993 ");
        assertEquals(Uid.Kind.CHUNK, c.kind());
        assertEquals(9007199254740993L, c.id());
    }

    private static void assertInvalid(String text, String reasonPart) {
        Uid.InvalidUidException e = assertThrows(Uid.InvalidUidException.class, () -> Uid.parse(Uid.Kind.FILE, text), text);
        assertTrue(e.getMessage().startsWith("invalid UID (probable typo)"), e.getMessage());
        assertTrue(e.getMessage().contains("Expected shape: F-<id>"), e.getMessage());
        assertTrue(e.getMessage().contains(reasonPart), e.getMessage());
    }

    @Test
    void parse_wrongCheckCharacter_rejected() {
        String uid = Uid.format(Uid.Kind.CHUNK, 1000);
        String payload = uid.substring(2);
        // change the check character to every other symbol: all must fail
        String alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
        int bad = 0;
        for (char c : alphabet.toCharArray()) {
            if (c == payload.charAt(payload.length() - 1)) continue;
            assertInvalid("C-" + payload.substring(0, payload.length() - 1) + c, "wrong check character");
            bad++;
        }
        assertEquals(31, bad);
    }

    @Test
    void parse_singleTypo_inPayload_rejected() {
        String payload = Uid.format(Uid.Kind.FILE, (1L << 40) + 99).substring(2);
        String alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
        for (int i = 0; i < payload.length() - 1; i++) {
            for (char c : alphabet.toCharArray()) {
                if (c == payload.charAt(i)) continue;
                String typo = payload.substring(0, i) + c + payload.substring(i + 1);
                // Luhn mod 32 detects every single-symbol substitution
                assertThrows(Uid.InvalidUidException.class, () -> Uid.parse(Uid.Kind.FILE, "F-" + typo), typo);
            }
        }
    }

    @Test
    void parse_invalidCharacter_rejected() {
        assertInvalid("F-12U45", "invalid character");
        assertInvalid("F-12#45", "invalid character");
    }

    @Test
    void parse_emptyPayloadAndEmptyValue_rejected() {
        assertInvalid("F-", "empty payload");
        assertInvalid("F- - ", "empty payload");
        assertInvalid("F-0", "empty payload");   // only a check character
        assertInvalid("", "empty value");
        assertInvalid("   ", "empty value");
        assertThrows(Uid.InvalidUidException.class, () -> Uid.parse(Uid.Kind.FILE, null));
    }

    @Test
    void parse_unknownPrefix_rejected() {
        assertInvalid("X-1A2B3", "unknown prefix");
        assertInvalid("E-1A2B3", "unknown prefix");     // elements are not part of this ticket
        assertInvalid("FF-1A2B3", "unknown prefix");
        assertInvalid("1A2B3", "no prefix");
        assertInvalid("linux/mm/slab.c", "no prefix");
    }

    @Test
    void parse_tooLarge_rejected() {
        assertInvalid("99999999999999999999", "number too large");
        // a valid UID of 2^63 does not fit a long
        String big = "F-" + lynxindex.CrockfordBase32Luhn32.encodeWithCheck(
            new java.math.BigInteger("9223372036854775808").toByteArray());
        assertInvalid(big, "number too large");
        String big2 = "F-" + lynxindex.CrockfordBase32Luhn32.encodeWithCheck(new byte[]{1, 0, 0, 0, 0, 0, 0, 0, 0, 0});
        assertInvalid(big2, "number too large");
    }

    @Test
    void format_negative_rejected() {
        assertThrows(IllegalArgumentException.class, () -> Uid.format(Uid.Kind.FILE, -1));
    }

    @Test
    void parseAny_plainNumber_isRejectedWithBothForms() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Uid.parseAny("4711"));
        assertEquals("'4711' is a plain number: give a UID with its prefix, " + Uid.format(Uid.Kind.FILE, 4711)
            + " for file 4711 or " + Uid.format(Uid.Kind.CHUNK, 4711) + " for chunk 4711.", e.getMessage());
        assertFalse(e instanceof Uid.InvalidUidException);
        assertThrows(Uid.InvalidUidException.class, () -> Uid.parseAny("99999999999999999999"));
    }

    @Test
    void parseAny_prefixedUid_andOtherErrorsLikeParse() {
        String uid = Uid.format(Uid.Kind.CHUNK, 77);
        assertEquals(77, Uid.parseAny(uid.toLowerCase()).id());
        assertEquals(Uid.Kind.CHUNK, Uid.parseAny(uid).kind());
        assertThrows(Uid.InvalidUidException.class, () -> Uid.parseAny("F-ZZZZZ9"));
        assertThrows(Uid.InvalidUidException.class, () -> Uid.parseAny(""));
    }
}
