// @file_purpose Status section "config": every bad or unknown configuration value with its key (ticket 3330).
// @keywords status config validate ConfigSpec Issue bad value unknown key default fallback section
package lynxindex.status;

import lynxindex.ConfigSpec;
import lynxindex.LynxIndexConfiguration;

import java.util.List;

/** Result of {@link LynxIndexConfiguration#validate()} for the status report; never throws. */
public final class StatusConfigSection {

    /** {@code keys} = number of known configuration keys; {@code issues} = bad values and unknown keys (empty = all valid). */
    public record Result(int keys, List<ConfigSpec.Issue> issues) {
        public boolean ok() { return issues.isEmpty(); }
    }

    private StatusConfigSection() {}

    public static Result collect(LynxIndexConfiguration config) {
        return new Result(LynxIndexConfiguration.specs().size(), config.validate());
    }
}
