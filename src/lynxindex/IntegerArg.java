// @file_purpose Integer-typed CLI argument
// @keywords IntegerArg fromString Integer.parseInt
package lynxindex;

public final class IntegerArg extends Arg<Integer> {

    public IntegerArg(String name, boolean required, Integer defaultValue, String description) {
        super(name, required, defaultValue, description);
    }

    @Override
    public Integer fromString(String raw) throws ParameterConversionException {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new ParameterConversionException(
                "--" + getName() + " must be an integer, got: " + raw);
        }
    }
}
