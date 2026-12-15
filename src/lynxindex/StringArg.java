// @file_purpose String-typed CLI argument
// @keywords StringArg fromString
package lynxindex;

public final class StringArg extends Arg<String> {

    public StringArg(String name, boolean required, String defaultValue, String description) {
        super(name, required, defaultValue, description);
    }

    @Override
    public String fromString(String raw) {
        return raw;
    }
}
