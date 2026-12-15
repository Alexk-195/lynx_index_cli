// @file_purpose Secret masking for EventBus events (ticket 2120): registered secret values, Bearer tokens, credential-named MCP arguments, text clipping
// @keywords EventRedactor redact registerFrom summarizeArgs clip SECRET_ARG BEARER mcp_http_auth_token meili_master_key_env_name
package lynxindex;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.regex.Pattern;

import static lynxindex.EventBus.MAX_ARGS_SUMMARY;
import static lynxindex.EventBus.MAX_ARG_VALUE;
import static lynxindex.EventBus.REDACTED;

/**
 * Masks secrets in event text for the {@link EventBus} (split out of it by ticket 2120). Holds the
 * registered secret values; the static helpers need no state. Length limits and the replacement
 * text are the public constants of {@link EventBus}.
 */
final class EventRedactor {

    /** Argument names whose value is never shown. */
    private static final Pattern SECRET_ARG =
        Pattern.compile("(?i).*(token|secret|passw|api[_-]?key|apikey|auth|credential|bearer|master[_-]?key).*");
    private static final Pattern BEARER = Pattern.compile("(?i)\\bBearer\\s+\\S+");
    /** Secret values shorter than this are not registered (too likely to match ordinary text). */
    private static final int MIN_SECRET_LENGTH = 4;

    private final Set<String> secrets = new CopyOnWriteArraySet<>();

    /** Registers a secret value that must never appear in an event (ignored if null, "None" or very short). */
    void register(String value) {
        if (value == null) return;
        String v = value.trim();
        if (v.length() < MIN_SECRET_LENGTH || ConfigValues.isNone(v)) return;
        secrets.add(v);
    }

    /**
     * Registers the secrets of a configuration: the MCP bearer token ({@code mcp_http_auth_token})
     * and the values of the Meilisearch master key environment variable.
     */
    void registerFrom(LynxIndexConfiguration config) {
        if (config == null) return;
        register(config.mcp_http_auth_token);
        registerEnvSecret(config.meili_master_key_env_name);
    }

    private void registerEnvSecret(String envName) {
        if (ConfigValues.isUnset(envName)) return;
        try {
            register(System.getenv(envName));
        } catch (SecurityException ignored) {
            // no access to the environment: nothing to register
        }
    }

    /** {@code text} with every registered secret and every {@code Bearer <token>} replaced by {@value EventBus#REDACTED}. */
    String redact(String text) {
        if (text == null || text.isEmpty()) return text;
        String out = text;
        for (String s : secrets) {
            if (out.contains(s)) out = out.replace(s, REDACTED);
        }
        return BEARER.matcher(out).replaceAll("Bearer " + REDACTED);
    }

    /**
     * Short summary of MCP tool arguments: {@code name=value} pairs in argument order, string values
     * quoted, each value cut to {@value EventBus#MAX_ARG_VALUE} chars and the whole to
     * {@value EventBus#MAX_ARGS_SUMMARY}. The value of an argument whose name looks like a credential
     * (token, key, secret, password, auth) is {@value EventBus#REDACTED}. Registered secrets are redacted
     * by the publish methods.
     */
    static String summarizeArgs(JsonNode args) {
        if (args == null || args.isNull() || args.isMissingNode()) return "";
        if (!args.isObject()) return clip(args.toString(), MAX_ARGS_SUMMARY);
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, JsonNode> f : args.properties()) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(f.getKey()).append('=');
            if (SECRET_ARG.matcher(f.getKey()).matches()) {
                sb.append(REDACTED);
            } else {
                JsonNode v = f.getValue();
                String s = v.isTextual() ? "\"" + clip(v.asText(), MAX_ARG_VALUE) + "\"" : clip(v.toString(), MAX_ARG_VALUE);
                sb.append(s.replace('\n', ' ').replace('\r', ' '));
            }
            if (sb.length() > MAX_ARGS_SUMMARY) break;
        }
        return clip(sb.toString(), MAX_ARGS_SUMMARY);
    }

    /** {@code s} cut to {@code max} chars, ending in "..." when cut. */
    static String clip(String s, int max) {
        if (s == null || s.length() <= max) return s;
        return s.substring(0, Math.max(0, max - 3)) + "...";
    }

}
