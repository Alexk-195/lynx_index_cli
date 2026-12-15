// @file_purpose Table pieces of the TUI Sources view (ticket 2210): column layout, row cells, count cell and the summary line (counts, filter, load phase, Meilisearch state) as stateless helpers
// @keywords SourceTable table columns row cells summary line filter load phase LOADING COUNTING MEILI DONE reloading Meilisearch state error count cell TableLayout stateless render
package lynxindex.tui;

import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Stateless table helpers of {@link SourcesView}: the column layout, the cells of a row and the
 * summary line above the table. Split out of SourcesView (ticket 2210) without any change of the
 * output; the view passes the state it owns (filter text, reload flag) as arguments.
 */
final class SourceTable {

    private SourceTable() {
    }

    /** The columns; the name column is as wide as the longest name (8 to 30). */
    static List<TableLayout.Col> columns(List<SourcesModel.Source> rows) {
        int name = 8;
        for (SourcesModel.Source s : rows) name = Math.max(name, Math.min(30, Text.width(s.name())));
        return List.of(
            TableLayout.Col.left("NAME", 8, name, 10),
            TableLayout.Col.right("FILES", 5, 9, 6),
            TableLayout.Col.right("CHUNKS", 6, 11, 7),
            TableLayout.Col.left("LAST REFRESH", 7, 12, 4),
            TableLayout.Col.left("VERIFY", 6, 14, 8),
            TableLayout.Col.flex("DESCRIPTION", 10, 30, 5));
    }

    static AttributedString summary(SourcesModel.Snapshot snap, String filter, boolean loading, int shown, int width) {
        AttributedStringBuilder b = new AttributedStringBuilder();
        int total = snap.sources().size();
        b.style(Text.ACCENT.bold()).append(" " + (snap.loadedAt() == null ? "…" : shown + " of " + total))
            .style(Text.DIM).append(total == 1 ? " source" : " sources");
        if (!filter.isBlank()) b.style(Text.DIM).append(" · filter ").style(Text.CYAN).append(filter.trim());
        b.style(Text.DIM).append(" · ");
        switch (snap.phase()) {
            case LOADING -> b.style(Text.CYAN).append("loading…");
            case COUNTING -> b.style(Text.CYAN).append("counting files and chunks…");
            case MEILI -> b.style(Text.CYAN).append("asking Meilisearch…");
            case DONE -> {
                if (loading) b.style(Text.CYAN).append("reloading…");
                else if (snap.loadedAt() != null) {
                    b.append("loaded " + TableLayout.ago(Instant.now().getEpochSecond() - snap.loadedAt().getEpochSecond()));
                }
            }
        }
        if (snap.error() != null) b.style(Text.BAD).append(" · " + snap.error());
        else if (snap.meiliState() != null && !"ok".equals(snap.meiliState())) b.style(Text.DIM).append(" · " + snap.meiliState());
        return Text.ellipsize(b.toAttributedString(), width);
    }

    static List<AttributedString> cells(SourcesModel.Source s, SourcesModel.Snapshot snap, long now) {
        List<AttributedString> c = new ArrayList<>();
        c.add(new AttributedString(s.name(), AttributedStyle.DEFAULT.bold()));
        c.add(count(s.files()));
        c.add(count(s.chunks()));
        c.add(SourcesModel.lastRefreshCell(s, now));
        c.add(SourcesModel.verifyCell(s, snap.meiliState()));
        String d = SourcesModel.dashIfBlank(s.description());
        c.add(new AttributedString(d, d.equals("-") ? Text.DIM : AttributedStyle.DEFAULT));
        return c;
    }

    private static AttributedString count(long n) {
        return n < 0 ? new AttributedString("…", Text.DIM) : new AttributedString(TableLayout.groupDigits(n));
    }
}
