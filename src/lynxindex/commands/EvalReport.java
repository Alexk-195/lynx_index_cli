// @file_purpose Renders eval results: per-file table, multi-file/aggregate table with repeat statistics, and JSON output
// @keywords eval report render table JSON aggregate repeat mean min max std Hit@k MRR FileEval printJson printMulti printHumanReadable

package lynxindex.commands;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import lynxindex.ConsoleOutput;
import lynxindex.EvalScorer;

/** Result aggregation and output of the {@code eval} command; see {@link EvalCommand}. */
public final class EvalReport {
    private EvalReport() {}

    /** One parsed eval file with its source and the summaries of its repeated runs. */
    public static final class FileEval {
        final String path;
        final String source;
        final List<EvalScorer.EvalPair> pairs;
        final List<EvalScorer.EvalSummary> runs = new ArrayList<>();
        FileEval(String path, String source, List<EvalScorer.EvalPair> pairs) {
            this.path = path; this.source = source; this.pairs = pairs;
        }
    }

    /** Per-run aggregate over all files (pooled, micro-averaged). */
    static List<EvalScorer.EvalSummary> aggregateRuns(List<FileEval> evals, int repeatN) {
        List<EvalScorer.EvalSummary> out = new ArrayList<>();
        for (int r = 0; r < repeatN; r++) {
            List<EvalScorer.EvalSummary> parts = new ArrayList<>();
            for (FileEval fe : evals) parts.add(fe.runs.get(r));
            out.add(EvalScorer.aggregate(parts));
        }
        return out;
    }

    /** Stats of a metric over runs: 0=Hit@5 1=Hit@10 2=Hit@20 (hit rates, %), 3=MRR. */
    static EvalScorer.Stats metric(List<EvalScorer.EvalSummary> runs, int which) {
        double[] v = new double[runs.size()];
        for (int i = 0; i < v.length; i++) {
            EvalScorer.EvalSummary s = runs.get(i);
            v[i] = switch (which) { case 0 -> s.hitRate5(); case 1 -> s.hitRate10(); case 2 -> s.hitRate20(); default -> s.mrr(); };
        }
        return EvalScorer.Stats.of(v);
    }

    private static String fmt(EvalScorer.Stats st, boolean pct, int repeatN) {
        double k = pct ? 100.0 : 1.0;
        String f = pct ? "%.1f" : "%.3f";
        if (repeatN == 1) return String.format(java.util.Locale.ROOT, f, st.mean() * k);
        return String.format(java.util.Locale.ROOT, f + " [" + f + "-" + f + "] sd " + f,
            st.mean() * k, st.min() * k, st.max() * k, st.std() * k);
    }

    static void printMulti(ConsoleOutput console, List<FileEval> evals, int repeatN, String modeInfo) {
        console.println("=== Retrieval Eval — " + evals.size() + " file(s), mode " + modeInfo + " ===");
        console.println("(Hit rates in %; with --repeat: mean [min-max] sd over " + repeatN + " runs)");
        console.println("");
        List<ConsoleOutput.TableColumn> cols = List.of(
            new ConsoleOutput.TableColumn("FILE",   28),
            new ConsoleOutput.TableColumn("SOURCE", 10),
            new ConsoleOutput.TableColumn("N",       4),
            new ConsoleOutput.TableColumn("HIT@5",  30),
            new ConsoleOutput.TableColumn("HIT@10", 30),
            new ConsoleOutput.TableColumn("HIT@20", 30),
            new ConsoleOutput.TableColumn("MRR",    34));
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        for (FileEval fe : evals) {
            rows.add(new ConsoleOutput.TableRow(List.of(Path.of(fe.path).getFileName().toString(), fe.source,
                String.valueOf(fe.pairs.size()),
                fmt(metric(fe.runs, 0), true, repeatN), fmt(metric(fe.runs, 1), true, repeatN),
                fmt(metric(fe.runs, 2), true, repeatN), fmt(metric(fe.runs, 3), false, repeatN))));
        }
        List<EvalScorer.EvalSummary> agg = aggregateRuns(evals, repeatN);
        rows.add(new ConsoleOutput.TableRow(List.of("AGGREGATE", "-", String.valueOf(agg.get(0).total()),
            fmt(metric(agg, 0), true, repeatN), fmt(metric(agg, 1), true, repeatN),
            fmt(metric(agg, 2), true, repeatN), fmt(metric(agg, 3), false, repeatN))));
        console.printTable(cols, rows, evals.size() + " eval file(s), " + repeatN + " run(s)");
        console.println("");
        console.println("Queries not found in the top-20 (runs missed / runs):");
        int misses = 0;
        for (FileEval fe : evals) {
            for (int i = 0; i < fe.pairs.size(); i++) {
                int missed = 0;
                for (EvalScorer.EvalSummary run : fe.runs) if (run.results().get(i).rank() == 0) missed++;
                if (missed > 0) {
                    misses++;
                    EvalScorer.EvalPair p = fe.pairs.get(i);
                    console.println("  " + Path.of(fe.path).getFileName() + " #" + p.number() + " (" + missed + "/" + repeatN + ") "
                        + String.join("; ", p.expectedPaths()) + "  :: " + truncate(p.query(), 70));
                }
            }
        }
        if (misses == 0) console.println("  (none)");
    }

    static void printHumanReadable(ConsoleOutput console, EvalScorer.EvalSummary s,
                                            String source, String evalFilePath, String modeInfo) {
        console.println("=== Retrieval Eval — " + source + " (" + evalFilePath + ", mode " + modeInfo + ") ===");
        console.println("");

        List<ConsoleOutput.TableColumn> cols = List.of(
            new ConsoleOutput.TableColumn("#",        4),
            new ConsoleOutput.TableColumn("@5",       4),
            new ConsoleOutput.TableColumn("@10",      4),
            new ConsoleOutput.TableColumn("@20",      4),
            new ConsoleOutput.TableColumn("RANK",     5),
            new ConsoleOutput.TableColumn("EXPECTED", 55),
            new ConsoleOutput.TableColumn("QUERY",    60)
        );
        List<ConsoleOutput.TableRow> rows = new ArrayList<>();
        for (EvalScorer.EvalResult r : s.results()) {
            rows.add(new ConsoleOutput.TableRow(List.of(
                String.valueOf(r.number()),
                r.hitAt5()  ? "HIT" : "---",
                r.hitAt10() ? "HIT" : "---",
                r.hitAt20() ? "HIT" : "---",
                r.rank() > 0 ? String.valueOf(r.rank()) : "MISS",
                r.expectedPath(),
                truncate(r.query(), 60)
            )));
        }
        console.printTable(cols, rows, s.total() + " queries");

        console.println("");
        console.println(String.format("Hit@5:   %d / %d  (%.1f%%)", s.hitsAt5(),  s.total(), s.hitRate5()  * 100));
        console.println(String.format("Hit@10:  %d / %d  (%.1f%%)", s.hitsAt10(), s.total(), s.hitRate10() * 100));
        console.println(String.format("Hit@20:  %d / %d  (%.1f%%)", s.hitsAt20(), s.total(), s.hitRate20() * 100));
        console.println(String.format("MRR:     %.4f", s.mrr()));
    }

    private static void appendStats(StringBuilder sb, String indent, List<EvalScorer.EvalSummary> runs) {
        String[] names = {"hit_rate_5", "hit_rate_10", "hit_rate_20", "mrr"};
        for (int i = 0; i < 4; i++) {
            EvalScorer.Stats st = metric(runs, i);
            sb.append(indent).append(String.format(java.util.Locale.ROOT,
                "\"%s_stats\": {\"mean\": %.4f, \"min\": %.4f, \"max\": %.4f, \"std\": %.4f},\n",
                names[i], st.mean(), st.min(), st.max(), st.std()));
        }
    }

    private static void appendSummaryFields(StringBuilder sb, String indent, EvalScorer.EvalSummary s) {
        sb.append(indent).append("\"total\": ").append(s.total()).append(",\n");
        sb.append(indent).append("\"hits_at_5\": ").append(s.hitsAt5()).append(",\n");
        sb.append(indent).append("\"hits_at_10\": ").append(s.hitsAt10()).append(",\n");
        sb.append(indent).append("\"hits_at_20\": ").append(s.hitsAt20()).append(",\n");
        sb.append(String.format(java.util.Locale.ROOT, indent + "\"hit_rate_5\": %.4f,\n", s.hitRate5()));
        sb.append(String.format(java.util.Locale.ROOT, indent + "\"hit_rate_10\": %.4f,\n", s.hitRate10()));
        sb.append(String.format(java.util.Locale.ROOT, indent + "\"hit_rate_20\": %.4f,\n", s.hitRate20()));
        sb.append(String.format(java.util.Locale.ROOT, indent + "\"mrr\": %.4f,\n", s.mrr()));
    }

    private static void appendResults(StringBuilder sb, String indent, List<EvalScorer.EvalResult> results) {
        sb.append(indent).append("\"results\": [\n");
        for (int i = 0; i < results.size(); i++) {
            EvalScorer.EvalResult r = results.get(i);
            sb.append(indent).append("  {")
              .append("\"number\": ").append(r.number()).append(", ")
              .append("\"expected\": ").append(jsonStr(r.expectedPath())).append(", ")
              .append("\"rank\": ").append(r.rank()).append(", ")
              .append("\"hit_at_5\": ").append(r.hitAt5()).append(", ")
              .append("\"hit_at_10\": ").append(r.hitAt10()).append(", ")
              .append("\"hit_at_20\": ").append(r.hitAt20()).append(", ")
              .append("\"query\": ").append(jsonStr(r.query()))
              .append("}");
            if (i < results.size() - 1) sb.append(",");
            sb.append("\n");
        }
        sb.append(indent).append("]");
    }

    /**
     * JSON: top-level keys are the pooled aggregate of the first run (backward compatible for a single file),
     * "repeat" and "*_stats" give mean/min/max/std over runs, "files" the per-file breakdown.
     */
    static void printJson(ConsoleOutput console, List<FileEval> evals, int repeatN, String evalSpec,
                                   String mode) {
        List<EvalScorer.EvalSummary> agg = aggregateRuns(evals, repeatN);
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"eval_file\": ").append(jsonStr(evalSpec)).append(",\n");
        sb.append("  \"source\": ").append(jsonStr(evals.stream().map(f -> f.source).distinct()
            .collect(Collectors.joining(",")))).append(",\n");
        sb.append("  \"mode\": ").append(jsonStr(mode)).append(",\n");
        sb.append("  \"repeat\": ").append(repeatN).append(",\n");
        appendSummaryFields(sb, "  ", agg.get(0));
        appendStats(sb, "  ", agg);
        sb.append("  \"files\": [\n");
        for (int i = 0; i < evals.size(); i++) {
            FileEval fe = evals.get(i);
            sb.append("    {\n");
            sb.append("      \"eval_file\": ").append(jsonStr(fe.path)).append(",\n");
            sb.append("      \"source\": ").append(jsonStr(fe.source)).append(",\n");
            appendSummaryFields(sb, "      ", fe.runs.get(0));
            appendStats(sb, "      ", fe.runs);
            appendResults(sb, "      ", fe.runs.get(0).results());
            sb.append("\n    }").append(i < evals.size() - 1 ? "," : "").append("\n");
        }
        sb.append("  ],\n");
        appendResults(sb, "  ", agg.get(0).results());
        sb.append("\n}");
        console.println(sb.toString());
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER = new com.fasterxml.jackson.databind.ObjectMapper();

    /** Encodes a string as a JSON string literal (null becomes {@code null}); Jackson escapes control characters. */
    public static String jsonStr(String s) {
        if (s == null) return "null";
        try {
            return MAPPER.writeValueAsString(s);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e); // a String always serialises
        }
    }
}
