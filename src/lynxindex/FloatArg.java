// @file_purpose Float-typed CLI argument
// @keywords FloatArg fromString Float.parseFloat
package lynxindex;

public final class FloatArg extends Arg<Float> {

    public FloatArg(String name, boolean required, Float defaultValue, String description) {
        super(name, required, defaultValue, description);
    }

    @Override
    public Float fromString(String raw) throws ParameterConversionException {
        try {
            return Float.parseFloat(raw);
        } catch (NumberFormatException e) {
            throw new ParameterConversionException(
                "--" + getName() + " must be a number, got: " + raw);
        }
    }
}
