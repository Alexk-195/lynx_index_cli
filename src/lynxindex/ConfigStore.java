// @file_purpose Interface for persistent configuration key-value storage
// @keywords getConfig setConfig key value
package lynxindex;

import java.sql.SQLException;

public interface ConfigStore {
    String getConfig(String key) throws SQLException;
    void setConfig(String key, String value, String description) throws SQLException;
}
