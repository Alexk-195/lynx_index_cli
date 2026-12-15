// @file_purpose Boolean-typed CLI argument
// @keywords BooleanArg fromString true false
package lynxindex;

public final class BooleanArg extends Arg<Boolean> {

    public BooleanArg(String name, boolean required, Boolean defaultValue, String description) {
        super(name, required, defaultValue, description);
    }

    @Override
    public Boolean fromString(String raw) throws ParameterConversionException {
        String lower = raw.toLowerCase();
        if (lower.equals("true"))  return Boolean.TRUE;
        if (lower.equals("false")) return Boolean.FALSE;
        throw new ParameterConversionException(
            "--" + getName() + " must be true/false, got: " + raw);
    }
}
