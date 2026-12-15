// @file_purpose Loader of the extended help texts of the commands: classpath resources command_help/<internal name>.txt, cached, UTF-8, absent or empty = no extended help
// @keywords CommandHelpResources command_help getExtendedHelp classpath resource internal name cache getResourceAsStream ticket 3160
package lynxindex.commands;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads the long help text of a command from the classpath resource {@code /command_help/<internal name>.txt}
 * (ticket 3160). The files are written by {@code ./run.sh generate} (commands/commands.jtl) from
 * {@code commands/docs/<entity>.txt} with the {@code {{entity}}} placeholders already resolved to public names,
 * copied next to the classes by {@code run.sh build} and packed into the jar by {@code run.sh package}, so they are
 * found from any working directory. {@link Command#getExtendedHelp()} calls {@link #get(String)}.
 *
 * <p>A text is read once per class loader and name (also when it is absent) and then served from the cache.
 * The file is UTF-8; one trailing newline written by the generator is not part of the text. A missing or empty
 * resource means "no extended help" and yields {@code null}, never an exception.
 */
public final class CommandHelpResources {

    /** Classpath folder of the resources (source folder: src/resources/command_help/). */
    public static final String FOLDER = "command_help";

    private record Key(ClassLoader loader, String name) { }

    private static final ConcurrentHashMap<Key, Optional<String>> CACHE = new ConcurrentHashMap<>();

    private CommandHelpResources() {
    }

    /** Extended help of the command with this internal name, or {@code null} when there is none. Cached. */
    public static String get(String internalName) {
        return get(internalName, CommandHelpResources.class.getClassLoader());
    }

    /** Like {@link #get(String)}, but looks in the given class loader (tests). */
    public static String get(String internalName, ClassLoader loader) {
        if (internalName == null || internalName.isEmpty()) return null;
        return CACHE.computeIfAbsent(new Key(loader, internalName), k -> Optional.ofNullable(read(k.name(), k.loader()))).orElse(null);
    }

    /** The classpath resource name of a command's help text, e.g. {@code command_help/search.txt}. */
    public static String resourceName(String internalName) {
        return FOLDER + "/" + internalName + ".txt";
    }

    private static String read(String internalName, ClassLoader loader) {
        // the name is an entity name used as a file name: never let it leave the folder
        if (internalName.indexOf('/') >= 0 || internalName.indexOf('\\') >= 0 || internalName.contains("..")) return null;
        try (InputStream in = loader.getResourceAsStream(resourceName(internalName))) {
            if (in == null) return null;
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            if (text.endsWith("\n")) text = text.substring(0, text.length() - 1);
            return text.isEmpty() ? null : text;
        } catch (IOException e) {
            return null;
        }
    }
}
