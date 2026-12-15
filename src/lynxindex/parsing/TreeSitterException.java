// @file_purpose Unchecked exception for Tree-sitter native library loading and call failures.
// @keywords TreeSitterException missing native library path grammar load failure
package lynxindex.parsing;

/** Raised when a Tree-sitter library or grammar cannot be loaded or a native call fails. */
public class TreeSitterException extends RuntimeException {
    public TreeSitterException(String message) {
        super(message);
    }

    public TreeSitterException(String message, Throwable cause) {
        super(message, cause);
    }
}
