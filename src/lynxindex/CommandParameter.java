// @file_purpose Type-safe parameter definition for CLI commands
// @keywords ParameterType fromString isValid getName isRequired defaultValue
package lynxindex;

public class CommandParameter {

    private final String name;
    private final String description;
    private final ParameterType type;
    private final String defaultValue;
    private final boolean required;

    public CommandParameter(String name, String description,
                            ParameterType type, String defaultValue,
                            boolean required) {
        this.name = name;
        this.description = description;
        this.type = type;
        this.defaultValue = defaultValue;
        this.required = required;
    }

    public String fromString(String value) throws ParameterConversionException {
        if (value == null || value.isEmpty()) {
            if (required) {
                throw new ParameterConversionException(
                    "Parameter '" + name + "' is required but no value provided");
            }
            return defaultValue;
        }
        switch (type) {
            case STRING:
            case PATH:
                return value;
            case INTEGER:
                try {
                    Integer.parseInt(value);
                    return value;
                } catch (NumberFormatException e) {
                    throw new ParameterConversionException(
                        "Parameter '" + name + "' must be an integer, got: " + value);
                }
            case BOOLEAN:
                String lower = value.toLowerCase();
                if (lower.equals("true") || lower.equals("false")) return lower;
                throw new ParameterConversionException(
                    "Parameter '" + name + "' must be true/false, got: " + value);
            default:
                return value;
        }
    }

    public boolean isValid(String value) {
        try {
            fromString(value);
            return true;
        } catch (ParameterConversionException e) {
            return false;
        }
    }

    public String getName()         { return name; }
    public String getDescription()  { return description; }
    public ParameterType getType()  { return type; }
    public String getDefaultValue() { return defaultValue; }
    public boolean isRequired()     { return required; }
}
