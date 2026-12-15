// @file_purpose Tests of the secret masking behind EventBus (EventRedactor, ticket 2120): secrets masked, normal text unchanged, credential args hidden
// @keywords EventRedactorTest redact registerSecret Bearer summarizeArgs clip
import lynxindex.EventBus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class EventRedactorTest {

    @Test
    void masksRegisteredSecretsAndBearerButKeepsNormalText() {
        try (EventBus bus = new EventBus()) {
            bus.registerSecret("s3cr3t-value");
            bus.registerSecret("ab"); // too short, ignored
            bus.registerSecret("None");
            assertEquals("key=*** end", bus.redact("key=s3cr3t-value end"));
            assertEquals("Authorization: Bearer ***", bus.redact("Authorization: Bearer abc.def"));
            assertEquals("plain text about abc", bus.redact("plain text about abc"));
            assertNull(bus.redact(null));
        }
    }

    @Test
    void summarizeArgsHidesCredentialArgumentsAndPublishedTextIsRedacted() throws Exception {
        var args = new ObjectMapper().readTree("{\"query\":\"hello\",\"api_key\":\"topsecret\"}");
        String s = EventBus.summarizeArgs(args);
        assertEquals("query=\"hello\" api_key=***", s);
        assertFalse(s.contains("topsecret"));
        try (EventBus bus = new EventBus()) {
            bus.registerSecret("hunter22");
            var e = bus.publishLog(java.time.Instant.now(), java.util.logging.Level.WARNING, "x", "pw hunter22 ok");
            assertEquals("pw *** ok", e.message());
        }
    }
}
