// @file_purpose Output panel of the TUI Tasks view: a box with the selected request's origin, lane, state and time, its error, and the newest captured output lines (or a hint for MCP calls without captured output)
// @keywords TasksOutputPanel render CapturedOutput newest-lines box details MCP no-output-yet
package lynxindex.tui;

import lynxindex.SchedulerBase.Request;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStyle;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The detail panel of the Tasks view (Enter on a request; ticket 2170, split out of
 * {@link TasksView}): the newest output lines of one request in a box, under a line with its
 * origin, lane, state and time, and its error if it failed.
 */
final class TasksOutputPanel {

    private TasksOutputPanel() {
    }

    /**
     * @param cells   the request cells (state text of {@code r})
     * @param r       the request
     * @param width   screen width
     * @param maxRows at most this many lines (box included)
     */
    static List<AttributedString> render(TasksRequestRows cells, Request r, int width, int maxRows) {
        int inner = Math.max(10, width - 4);
        List<AttributedString> body = new ArrayList<>();
        body.add(new AttributedString(Text.ellipsize(r.origin() + " · " + r.lane().name().toLowerCase(Locale.ROOT)
            + " lane · " + cells.stateCell(r) + " · " + TasksRequestRows.time(r, Instant.now()), inner), Text.BOX_DIM));
        List<String> lines = r.output() == null ? List.of() : r.output().lines();
        if (r.error() != null) body.add(new AttributedString(Text.ellipsize("error: " + r.error().getMessage(), inner),
            Text.BOX.foreground(AttributedStyle.RED)));
        int room = Math.max(1, maxRows - 2 - body.size());
        if (lines.isEmpty()) {
            body.add(new AttributedString(r.output() == null ? "(an MCP call: its result went to the client, see the MCP log)"
                : "(no output yet)", Text.BOX_DIM));
        } else {
            for (int i = Math.max(0, lines.size() - room); i < lines.size(); i++) {
                body.add(new AttributedString(Text.ellipsize(AttributedString.fromAnsi(lines.get(i)).toString(), inner), Text.BOX));
            }
        }
        List<AttributedString> out = new ArrayList<>();
        for (AttributedString l : Text.box("#" + r.id() + " " + Text.ellipsize(r.commandLine(), Math.max(4, inner - 12)), body, inner)) {
            out.add(Text.fit(l, width));
        }
        return out;
    }
}
