// @file_purpose Per-command registry of typed Arg<T> instances + generic parser for "<positional> --flag value ..." input
// @keywords textArgument addFlag setTextArgument parse ParseResult renderUsage parseStructured positionalValue
package lynxindex;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Holds all {@link Arg} instances for a single command and parses the raw
 * argument string passed by the CLI dispatcher.
 *
 * <p>The container is the only place that knows how to split a free-form
 * argument string into per-flag tokens and positional text; per-type
 * conversion is delegated to each {@link Arg} subclass via
 * {@link Arg#setFromString(String)}.
 */
public final class CommandArgsContainer {

    private Arg<?> textArgument;
    private final List<Arg<?>> flags = new ArrayList<>();

    /** Sets (or replaces) the positional argument. Pass {@code null} to clear. */
    public void setTextArgument(Arg<?> arg) {
        this.textArgument = arg;
    }

    /** Registers a flag argument (will be matched as {@code --<name>}). */
    public void addFlag(Arg<?> arg) {
        flags.add(arg);
    }

    public Arg<?>       getTextArgument() { return textArgument; }
    public List<Arg<?>> getFlags()        { return flags; }

    /**
     * Parses the raw argument string. Resets every registered Arg first, then
     * extracts each registered flag in turn, then assigns the remainder to the
     * positional argument (if any). Required-but-missing arguments produce a
     * non-ok result; the caller prints {@code error}.
     */
    public ParseResult parse(String input) {
        if (textArgument != null) textArgument.reset();
        for (Arg<?> f : flags) f.reset();

        String s = input == null ? "" : input.trim();

        for (Arg<?> flag : flags) {
            CommandArgs.FlagResult r = flag instanceof BooleanArg
                    ? CommandArgs.extractBooleanFlag(s, flag.getName())
                    : CommandArgs.extractFlag(s, flag.getName());
            if (!r.present) {
                if (flag.isRequired()) {
                    return ParseResult.fail("--" + flag.getName() + " is required");
                }
                continue;
            }
            if (r.missingValue()) {
                // Boolean flags without explicit values default to 'true' (presence flag behavior)
                if (flag instanceof BooleanArg) {
                    s = r.remaining;
                    try {
                        flag.setFromString("true");
                    } catch (ParameterConversionException e) {
                        return ParseResult.fail(e.getMessage());
                    }
                } else {
                    return ParseResult.fail("--" + flag.getName() + " requires a value");
                }
            } else {
                s = r.remaining;
                try {
                    flag.setFromString(r.value);
                } catch (ParameterConversionException e) {
                    return ParseResult.fail(e.getMessage());
                }
            }
        }

        String stray = strayToken(s);
        if (stray != null) {
            return ParseResult.fail((stray.startsWith("--") ? "unknown argument '" : "unexpected argument '") + stray + "' (valid: "
                + validNames() + ")"
                + (textArgument != null && stray.startsWith("--") ? "; put the text in double quotes if it belongs to the query" : ""));
        }

        if (textArgument != null) {
            String positional = CommandArgs.stripQuotes(s);
            if (positional != null && !positional.isEmpty()) {
                try {
                    textArgument.setFromString(positional);
                } catch (ParameterConversionException e) {
                    return ParseResult.fail(e.getMessage());
                }
            } else if (textArgument.isRequired()) {
                return ParseResult.fail("<" + textArgument.getName() + "> is required");
            }
        }

        return ParseResult.ok();
    }

    /**
     * What is left after the known flags were removed, which the command cannot use (ticket 2982):
     * any text when there is no positional argument, otherwise an unquoted {@code --name} token
     * (a misspelled flag such as {@code --limt}; quote it to search for the text).
     *
     * @return the first offending token, or {@code null}
     */
    private String strayToken(String rest) {
        if (rest.isEmpty()) return null;
        if (textArgument == null) return rest.split("\\s+", 2)[0];
        boolean inQuotes = false;
        int start = -1;
        for (int i = 0; i <= rest.length(); i++) {
            char c = i < rest.length() ? rest.charAt(i) : ' ';
            if (c == '"') inQuotes = !inQuotes;
            boolean ws = !inQuotes && Character.isWhitespace(c);
            if (ws) {
                if (start >= 0) {
                    String tok = rest.substring(start, i);
                    if (tok.matches("--[A-Za-z][A-Za-z0-9_-]*(=.*)?")) return tok;
                    start = -1;
                }
            } else if (start < 0) {
                start = i;
            }
        }
        return null;
    }

    /** Comma list of the flag names this command accepts, for error messages. */
    private String validNames() {
        List<String> names = new ArrayList<>();
        if (textArgument != null) names.add("<" + textArgument.getName() + ">");
        for (Arg<?> f : flags) names.add("--" + f.getName());
        return names.isEmpty() ? "no arguments" : String.join(", ", names);
    }

    /** Builds the one-line usage suffix used in help messages. */
    public String renderUsage() {
        StringBuilder sb = new StringBuilder();
        if (textArgument != null) {
            sb.append(textArgument.isRequired()
                ? "<" + textArgument.getName() + ">"
                : "[" + textArgument.getName() + "]");
        }
        for (Arg<?> f : flags) {
            if (sb.length() > 0) sb.append(" ");
            String tok = "--" + f.getName() + " <" + f.getName() + ">";
            sb.append(f.isRequired() ? tok : "[" + tok + "]");
        }
        return sb.toString();
    }

    /**
     * Parses pre-validated structured parameters from an MCP or programmatic caller.
     * Unlike {@link #parse(String)}, this method accepts the positional value and
     * flag values as discrete strings, bypassing the CLI tokenizer and avoiding
     * flag-injection issues with user-supplied text that contains "--flag" patterns.
     *
     * @param positionalValue the positional argument value (null or blank = absent)
     * @param flagValues      map of flag name to string value (keys without leading "--")
     */
    public ParseResult parseStructured(String positionalValue, Map<String, String> flagValues) {
        if (textArgument != null) textArgument.reset();
        for (Arg<?> f : flags) f.reset();

        if (textArgument != null) {
            String v = positionalValue == null ? "" : positionalValue.trim();
            if (!v.isEmpty()) {
                try {
                    textArgument.setFromString(v);
                } catch (ParameterConversionException e) {
                    return ParseResult.fail(e.getMessage());
                }
            } else if (textArgument.isRequired()) {
                return ParseResult.fail("<" + textArgument.getName() + "> is required");
            }
        }

        for (Arg<?> flag : flags) {
            String value = flagValues == null ? null : flagValues.get(flag.getName());
            if (value != null) {
                try {
                    flag.setFromString(value);
                } catch (ParameterConversionException e) {
                    return ParseResult.fail(e.getMessage());
                }
            } else if (flag.isRequired()) {
                return ParseResult.fail("--" + flag.getName() + " is required");
            }
        }

        return ParseResult.ok();
    }

    /** Result of {@link #parse(String)}. */
    public static final class ParseResult {
        public final boolean ok;
        public final String error;

        private ParseResult(boolean ok, String error) {
            this.ok    = ok;
            this.error = error;
        }
        public static ParseResult ok()                  { return new ParseResult(true,  null); }
        public static ParseResult fail(String message)  { return new ParseResult(false, message); }
    }
}
