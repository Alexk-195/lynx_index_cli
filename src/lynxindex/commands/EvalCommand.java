// @file_purpose Implementation of command for hotword "eval"
// @keywords eval evaluation retrieval scoring harness golden answers
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
//--jtl--imports--end--*

public class EvalCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg source = new StringArg("source", false, null, "Source/project name to filter search; overrides the eval file's 'Source project' header (default: header of each file, else linux)");
    private final StringArg eval_file = new StringArg("eval_file", false, "eval_sets", "Eval file, comma-separated list of files, or a directory of *.md eval files (default: eval_sets, all committed sets); per-file and aggregate results are reported");
    private final IntegerArg repeat = new IntegerArg("repeat", false, 1, "Run each eval file N times and report mean/min/max/std of Hit@k and MRR");
    private final BooleanArg keywords = new BooleanArg("keywords", false, true, "Use the eval file's optional Keywords column as the Meili query when present (default true; false = query text only, as before ticket 1630)");
    private final BooleanArg json = new BooleanArg("json", false, false, "Emit machine-readable JSON output");

    public EvalCommand() {
        super("eval", "Run retrieval eval harness: score search hits against the golden eval set");
        args.addFlag(source);
        args.addFlag(eval_file);
        args.addFlag(repeat);
        args.addFlag(keywords);
        args.addFlag(json);
    }

    /**
     * User-editable command body. The Arg<T> fields above are populated by
     * the base-class dispatcher before this method is called; read values
     * via {@code <name>.get()}.
     */
    @Override
    protected void executeImpl(LynxIndexCLI cli) {
//--jtl--execute--begin--*
        ConsoleOutput console = cli.getConsole();
        LynxIndexConfiguration config = cli.getConfig();

        String sourceOverride = source.get() != null && !source.get().isBlank() ? source.get().trim() : null;
        String evalSpec      = eval_file.get() != null ? eval_file.get() : "eval_sets";
        boolean wantJson     = Boolean.TRUE.equals(json.get());
        boolean useKeywords  = !Boolean.FALSE.equals(keywords.get());
        int repeatN          = repeat.get() != null ? repeat.get() : 1;
        if (repeatN < 1) { console.printError("--repeat must be >= 1"); return; }

        List<EvalReport.FileEval> evals = loadEvals(console, evalSpec, sourceOverride);
        if (evals == null) return;

        MeiliClient meili = connectMeili(console, config, evals);
        if (meili == null) return;

        runAll(config, evals, repeatN, useKeywords);

        String modeInfo = MODE_SEARCH
            + ", keywords=" + useKeywords
            + (repeatN > 1 ? ", repeat=" + repeatN : "");

        if (wantJson) {
            EvalReport.printJson(console, evals, repeatN, evalSpec, MODE_SEARCH);
        } else if (evals.size() == 1 && repeatN == 1) {
            EvalReport.printHumanReadable(console, evals.get(0).runs.get(0), evals.get(0).source, evals.get(0).path, modeInfo);
        } else {
            EvalReport.printMulti(console, evals, repeatN, modeInfo);
        }
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** Resolve and parse the eval files; null after the error was reported. */
    private static List<EvalReport.FileEval> loadEvals(ConsoleOutput console, String evalSpec, String sourceOverride) {
        List<Path> files;
        try {
            files = resolveEvalFiles(evalSpec);
        } catch (IOException e) {
            console.printError("Cannot read eval file(s) '" + evalSpec + "': " + e.getMessage());
            return null;
        }
        if (files.isEmpty()) {
            console.printError("No eval files found for '" + evalSpec + "'.");
            return null;
        }
        List<EvalReport.FileEval> evals = new ArrayList<>();
        for (Path f : files) {
            try {
                List<String> lines = java.nio.file.Files.readAllLines(f, java.nio.charset.StandardCharsets.UTF_8);
                List<EvalScorer.EvalPair> pairs = EvalScorer.parseEvalLines(lines);
                if (pairs.isEmpty()) {
                    console.printError("No eval pairs found in '" + f + "'.");
                    return null;
                }
                String src = sourceOverride != null ? sourceOverride : EvalScorer.parseSource(lines);
                evals.add(new EvalReport.FileEval(f.toString(), src != null ? src : "linux", pairs));
            } catch (IOException e) {
                console.printError("Cannot read eval file '" + f + "': " + e.getMessage());
                return null;
            }
        }
        return evals;
    }

    /** Check connectivity, authentication and that every eval source is indexed; null after the error was reported. */
    private static MeiliClient connectMeili(ConsoleOutput console, LynxIndexConfiguration config,
                                            List<EvalReport.FileEval> evals) {
        MeiliClient meili = MeiliClient.fromConfig(config);
        if (!meili.isReachable()) {
            console.printError(
                "Meilisearch is not reachable at " + config.meili_host + ".\n" +
                "Start Meilisearch, then index the eval sources:\n" +
                "  ./run.sh run " + PN.refresh + " <dir> --source <name>\n" +
                "  ./run.sh run " + PN.reindex + " --source <name>");
            return null;
        }
        if (!meili.canAuthenticate()) {
            console.printError(
                "Meilisearch authentication failed. Set the " +
                config.meili_master_key_env_name + " environment variable to the master key.");
            return null;
        }

        // Verify every source is indexed
        for (EvalReport.FileEval fe : evals) {
            String sf = SearchCommand.buildFilter(fe.source, null, null);
            try {
                if (meili.search(config.meili_index_name, "", sf, 1).isEmpty()) {
                    console.printError(
                        "No documents indexed for source '" + fe.source + "' in '" +
                        config.meili_index_name + "' (eval file " + fe.path + ").\n" +
                        "Index and push the source first:\n" +
                        "  ./run.sh run " + PN.refresh + " <dir> --source " + fe.source + "\n" +
                        "  ./run.sh run " + PN.reindex + " --source " + fe.source);
                    return null;
                }
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                console.printError("probing Meilisearch failed: " + e.getMessage());
                return null;
            }
        }
        return meili;
    }

    /** Run every file repeatN times, filling {@code fe.runs}: each query gives ranked distinct paths (top-20). */
    private static void runAll(LynxIndexConfiguration config, List<EvalReport.FileEval> evals, int repeatN, boolean useKeywords) {
        for (EvalReport.FileEval fe : evals) {
            String sourceFilter = SearchCommand.buildFilter(fe.source, null, null);
            for (int r = 0; r < repeatN; r++) {
                // Ticket 1973: eval only reads Meilisearch, so it may stop between runs.
                CancelToken.current().throwIfCancelled("stopped before run " + (r + 1) + " of "
                    + repeatN + " for " + fe.path + "; no report was printed");
                fe.runs.add(runOnce(fe, sourceFilter, useKeywords, config));
            }
        }
    }

    /** Ticket 1975: Meilisearch only, no DB access, so it holds no gate. */
    @Override
    public boolean isChunked() { return true; }

    /** Ticket 1973: read-only, stops between runs and between queries of a run. */
    @Override
    public boolean isCancellable() { return true; }

    static final String MODE_SEARCH = "search";

    /** A single file, a comma-separated list of files, or a directory (its *.md files, sorted). */
    public static List<Path> resolveEvalFiles(String spec) throws IOException {
        List<Path> out = new ArrayList<>();
        for (String part : spec.split(",")) {
            if (part.isBlank()) continue;
            Path p = Path.of(part.trim());
            if (java.nio.file.Files.isDirectory(p)) {
                try (java.util.stream.Stream<Path> st = java.nio.file.Files.list(p)) {
                    st.filter(x -> x.getFileName().toString().endsWith(".md")).sorted().forEach(out::add);
                }
            } else {
                out.add(p);
            }
        }
        return out;
    }

    private static EvalScorer.EvalSummary runOnce(EvalReport.FileEval fe, String sourceFilter, boolean useKeywords,
            LynxIndexConfiguration config) {
        String sourceName = fe.source;
        CancelToken cancel = CancelToken.current();
        return EvalScorer.scorePairs(fe.pairs, pair -> {
            cancel.throwIfCancelled("stopped during a run of " + fe.path + "; no report was printed");
            String query = pair.query();
            String kw = useKeywords ? pair.keywordsOrQuery() : query;
            try {
                List<MeiliClient.SearchHit> hits =
                    SearchCommand.runSearch(config, kw, sourceFilter, List.of(), 20,
                        SearchCommand.DEFAULT_MAX_CHUNKS, true);
                return hits.stream().map(MeiliClient.SearchHit::path).collect(Collectors.toList());
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                return List.of();
            }
        });
    }


//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "eval";
    }

    @Override
    public String getGroup() {
        return "system";
    }

    @Override
    public String getGroupTitle() {
        return "System";
    }

}
