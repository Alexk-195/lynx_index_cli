// @file_purpose Base class for typed CLI command arguments managed by CommandArgsContainer
// @keywords fromString setFromString isRequired defaultValue typeLabel isSet reset
package lynxindex;

/**
 * Typed CLI argument: holds the descriptor pulled from commands.def (name,
 * required, default, description) plus the currently parsed value.
 *
 * <p>Subclasses provide the type-specific {@link #fromString(String)}
 * conversion. Generated command classes create one {@code Arg<T>} instance
 * per parameter and register it with the command's {@link CommandArgsContainer}.
 */
public abstract class Arg<T> {

    private final String  name;
    private final boolean required;
    private final T       defaultValue;
    private final String  description;
    private T value;

    protected Arg(String name, boolean required, T defaultValue, String description) {
        this.name         = name;
        this.required     = required;
        this.defaultValue = defaultValue;
        this.description  = description;
    }

    /** Parses the raw value token. Throws on malformed input. */
    public abstract T fromString(String raw) throws ParameterConversionException;

    /**
     * Short, lowercase type label used in help text (e.g. "string", "integer").
     * Defaults to the simple class name minus the "Arg" suffix, lowercased.
     */
    public String typeLabel() {
        String cn = getClass().getSimpleName();
        if (cn.endsWith("Arg")) cn = cn.substring(0, cn.length() - 3);
        return cn.toLowerCase();
    }

    /** Returns the parsed value if set, otherwise the declared default. */
    public T get() {
        return value != null ? value : defaultValue;
    }

    /** True once {@link #setFromString(String)} has populated this arg in the current parse pass. */
    public boolean isSet() {
        return value != null;
    }

    /** Clears any value set on a previous parse pass. */
    public void reset() {
        this.value = null;
    }

    /** Parses and stores the raw value. */
    public void setFromString(String raw) throws ParameterConversionException {
        this.value = fromString(raw);
    }

    public String  getName()         { return name; }
    public boolean isRequired()      { return required; }
    public T       getDefault()      { return defaultValue; }
    public String  getDescription()  { return description; }
}
