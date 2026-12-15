// @file_purpose Detail panel of the TUI Sources view (ticket 2210): boxed field list for one source (description, root dir, revision, counts, size limit, Meilisearch count, auto-refresh rows) with the refresh/verify/change_source action bar, cut to fit the height
// @keywords SourceDetailPanel detail panel box field action bar refresh verify change_source auto-refresh schedules root dir revision size limit Meilisearch count ellipsis stateless render
package lynxindex.tui;

import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lynxindex.PN;

/**
 * Stateless renderer for the detail panel of {@link SourcesView}: a pure function of the selected
 * source, the snapshot, the picked action and the screen size. Split out of SourcesView (ticket 2210)
 * without any change of the output.
 */
final class SourceDetailPanel {

    private SourceDetailPanel() {
    }

    /** The detail panel of a source: a box at the bottom of the content area; {@code action} is the picked action index. */
    static List<AttributedString> render(SourcesModel.Source s, SourcesModel.Snapshot snap, int action, int width, int height) {
        int inner = Math.max(10, width - 4);
        List<AttributedString> body = new ArrayList<>();
        int labelW = 13;
        body.add(field("description", SourcesModel.dashIfBlank(s.description()), labelW, inner));
        body.add(field("root dir", s.path() == null ? "-" : s.path(), labelW, inner));
        body.add(field("revision", s.revision() == null ? "-" : s.revision(), labelW, inner));
        body.add(field("files", (s.files() < 0 ? "…" : TableLayout.groupDigits(s.files()))
            + "   chunks " + (s.chunks() < 0 ? "…" : TableLayout.groupDigits(s.chunks()))
            + "   recursive " + (s.recursive() ? "yes" : "no")
            + "   size limit " + lynxindex.Projects.formatMaxFileKb(s.maxFileKb())
            + (s.maxFileKb() != null && s.maxFileKb() > 0 ? " KB" : ""), labelW, inner));
        String meili = s.meili() != null ? TableLayout.groupDigits(s.meili()) + " documents ("
            + SourcesModel.verifyCell(s, snap.meiliState()) + "; quick count, no queue drain - run " + PN.verify + " for the exact check)"
            : snap.meiliState() == null ? "…" : snap.meiliState();
        body.add(field("meilisearch", meili, labelW, inner));
        if (s.schedules().isEmpty()) {
            body.add(field("auto-refresh", "none (" + PN.auto_refresh_add + " --source " + SourcesView.quote(s.name()) + " ...)", labelW, inner));
        } else {
            long now = Instant.now().getEpochSecond();
            boolean first = true;
            for (SourcesModel.Schedule r : s.schedules()) {
                StringBuilder sb = new StringBuilder("#" + r.id() + " " + (r.folder() == null ? "<root>" : r.folder())
                    + " " + r.scheduleText() + (r.updateType() != null && !r.updateType().isBlank() ? " (" + r.updateType() + ")" : "")
                    + (r.enabled() ? "" : " disabled") + ", last run "
                    + (r.lastRunAt() == null ? "never" : TableLayout.ago(now - r.lastRunAt()))
                    + (r.lastStatus() != null ? ": " + r.lastStatus() : ""));
                if (r.progress() != null) sb.append(" · running: ").append(r.progress());
                body.add(field(first ? "auto-refresh" : "", sb.toString(), labelW, inner));
                first = false;
            }
        }
        body.add(AttributedString.EMPTY);
        body.add(actionBar(action, inner));
        // keep at least the header and three table rows above the panel
        int maxBody = Math.max(3, height - 1 - 3 - 3 - 2);
        if (body.size() > maxBody) {
            List<AttributedString> cut = new ArrayList<>(body.subList(0, maxBody - 1));
            cut.add(body.get(body.size() - 1));
            body = cut;
        }
        List<AttributedString> box = Text.box("source " + s.name(), body, inner);
        List<AttributedString> out = new ArrayList<>();
        for (AttributedString l : box) out.add(Text.fit(l, width));
        return out;
    }

    private static AttributedString field(String label, String value, int labelW, int inner) {
        AttributedStringBuilder b = new AttributedStringBuilder();
        b.style(Text.BOX_DIM).append(String.format(Locale.ROOT, "%-" + labelW + "s", label));
        b.style(Text.BOX).append(value);
        return Text.ellipsize(b.toAttributedString(), inner);
    }

    private static AttributedString actionBar(int action, int inner) {
        AttributedStringBuilder b = new AttributedStringBuilder();
        for (int i = 0; i < SourcesView.ACTIONS.size(); i++) {
            if (i > 0) b.style(Text.BOX).append("  ");
            AttributedStyle st = i == action ? Text.SELECTED.bold() : Text.BOX.foreground(208);
            b.style(st).append("[ " + SourcesView.ACTIONS.get(i) + " ]");
        }
        b.style(Text.BOX_DIM).append("   ←/→ pick · Enter puts it into the Search prompt (not run) · Esc close");
        return Text.ellipsize(b.toAttributedString(), inner);
    }
}
