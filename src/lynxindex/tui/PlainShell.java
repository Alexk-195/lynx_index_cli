// @file_purpose Plain no-TTY fallback of the terminal UI: reads commands line by line from stdin with a BufferedReader and dispatches them, no stty raw mode
// @keywords PlainShell fallback no TTY pipe CI TERM dumb LYNX_INDEX_PLAIN BufferedReader line by line exit quit dispatch strict non-interactive
package lynxindex.tui;

import lynxindex.LynxIndexCLI;

import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;

/**
 * The small fallback used when {@link TuiApp#canRun()} is false and no command was given as
 * arguments (ticket 1964, parent #1960 decision 4): one command per input line, dispatched
 * through the shared CLI; {@code exit}/{@code quit} or end of input stops. Questions a command
 * would ask take their defaults (strict non-interactive), because stdin carries the commands.
 */
public final class PlainShell {

    private PlainShell() {}

    /**
     * @param cli    initialised CLI (output goes to its console)
     * @param in     command lines
     * @param prompt prompt printed before each line, or {@code null} for none (pipes)
     * @param out    where the prompt goes
     * @return the CLI exit code after the last command
     */
    public static int run(LynxIndexCLI cli, InputStream in, String prompt, PrintStream out) {
        boolean prevStrict = cli.isStrictNonInteractive();
        cli.setStrictNonInteractive(true);
        try {
            BufferedReader sc = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            while (true) {
                if (prompt != null) {
                    out.print(prompt);
                    out.flush();
                }
                String raw = sc.readLine();
                if (raw == null) break;
                String line = raw.trim();
                if (line.isEmpty()) continue;
                if (line.equals("exit") || line.equals("quit")) break;
                cli.dispatch(cli.getConsole(), line);
            }
            return cli.getExitCode();
        } catch (IOException e) {
            return cli.getExitCode();
        } finally {
            cli.setStrictNonInteractive(prevStrict);
        }
    }
}
