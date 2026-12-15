// @file_purpose Exception thrown when parameter conversion fails
// @keywords conversion parameter exception
package lynxindex;

public class ParameterConversionException extends Exception {

    public ParameterConversionException(String message) {
        super(message);
    }

    public ParameterConversionException(String message, Throwable cause) {
        super(message, cause);
    }
}
