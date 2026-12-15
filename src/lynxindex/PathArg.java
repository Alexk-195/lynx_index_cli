// @file_purpose Filesystem-path CLI argument (carried as String; semantic distinction kept for help and future validation)
// @keywords PathArg fromString filesystem
package lynxindex;

public final class PathArg extends Arg<String> {

    public PathArg(String name, boolean required, String defaultValue, String description) {
        super(name, required, defaultValue, description);
    }

    @Override
    public String fromString(String raw) {
        return raw;
    }
}
