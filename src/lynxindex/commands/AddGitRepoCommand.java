// @file_purpose Implementation of command for hotword "add_git_repo"
// @keywords add git repo clone checkout url branch source auto_refresh cron interval refresh
// Partially generated from commands/groups/*.def and commands/commands.jtl.
// To change hotword/description/parameters: edit commands/groups/*.def and regenerate with: ./run.sh generate
// To change command behavior: edit ONLY the manual sections in this file, which are marked with "//--jtl--"

package lynxindex.commands;
import lynxindex.*;

//--jtl--imports--begin--*
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import lynxindex.refresh.RefreshResult;
//--jtl--imports--end--*

public class AddGitRepoCommand extends Command {

    // Argument declarations (generated) 
    private final StringArg url = new StringArg("url", true, null, "Repository URL (https, ssh, file:// or a local path)");
    private final StringArg branch = new StringArg("branch", false, null, "Branch or tag to check out (git clone --branch); default: the remote's default branch");
    private final StringArg cron = new StringArg("cron", false, null, "Auto-refresh schedule as 5-field cron expression or @hourly/@daily/...; not together with interval; default @daily when neither is given");
    private final IntegerArg interval = new IntegerArg("interval", false, null, "Auto-refresh schedule in seconds between refreshes (>= 60); not together with cron");
    private final StringArg source = new StringArg("source", false, null, "Source name; default: repository name from the URL without .git (must not already exist)");
    private final IntegerArg depth = new IntegerArg("depth", false, null, "Shallow clone depth; default full clone");
    private final IntegerArg max_file_kb = new IntegerArg("max_file_kb", false, null, "Skip files larger than this size in KB (0 = no limit); passed to source_add");
    private final StringArg description = new StringArg("description", false, null, "Optional free-text description of the source (max 300 characters); passed to source_add");
    private final StringArg h_language = new StringArg("h_language", false, null, "Language of the source's .h files: c (default when unset) or cpp; passed to source_add");
    private final PathArg dir = new PathArg("dir", false, null, "Checkout base folder for this call (the clone goes to <dir>/<source>); overrides the config key git_checkout_dir");
    private final BooleanArg skip_refresh = new BooleanArg("skip_refresh", false, false, "Clone, register and schedule, but do not run the first refresh now");

    public AddGitRepoCommand() {
        super("source_add_git", "Clone a git repository, register it as a source, schedule its auto-refresh (git pull) and index it, in one step");
        args.setTextArgument(url);
        args.addFlag(branch);
        args.addFlag(cron);
        args.addFlag(interval);
        args.addFlag(source);
        args.addFlag(depth);
        args.addFlag(max_file_kb);
        args.addFlag(description);
        args.addFlag(h_language);
        args.addFlag(dir);
        args.addFlag(skip_refresh);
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
        Plan plan = validate(cli);
        if (plan == null) return;
        if (!cloneRepo(cli, plan)) return;
        String head = GitUpdater.headRevision(plan.target());
        LOG.info(PN.add_git_repo + ": clone done, head " + head);
        if (!register(cli, plan)) return;
        String refreshText = firstRefresh(cli, plan);
        printSummary(console, plan, head, refreshText);
//--jtl--execute--end--*
    }

//--jtl--helpers--begin--*
    /** The validated inputs of one add_git_repo run. */
    private record Plan(String url, String sourceName, Integer depth, Integer interval, String cron,
                        Path base, Path target, String scheduleText) {}

    /** Step 1: validate everything before anything is cloned or changed; null after the error was reported. */
    private Plan validate(LynxIndexCLI cli) {
        String urlVal = this.url.get() == null ? "" : this.url.get().trim();
        String urlError = checkUrl(urlVal);
        if (urlError != null) { fail(cli, urlError); return null; }
        // git runs in the checkout base folder, so a relative local path must be made absolute first
        if (!urlVal.contains("://") && Files.isDirectory(Path.of(urlVal))) {
            urlVal = Path.of(urlVal).toAbsolutePath().normalize().toString();
        }

        String sourceName = this.source.get() == null || this.source.get().isBlank()
            ? repoNameFromUrl(urlVal) : this.source.get().trim();
        if (sourceName == null || !SOURCE_NAME.matcher(sourceName).matches()) {
            fail(cli, "Cannot derive a valid source name from '" + urlVal + "'; pass --source <name> (letters, digits, '.', '_', '-')");
            return null;
        }

        String descError = Projects.checkDescription(this.description.get());
        if (descError == null) descError = SourceConfig.checkHLanguage(this.h_language.get());
        if (descError != null) { fail(cli, descError); return null; }

        Integer depthVal = this.depth.isSet() ? this.depth.get() : null;
        if (depthVal != null && depthVal < 1) { fail(cli, "--depth must be >= 1 (got " + depthVal + ")"); return null; }

        Integer intervalVal = this.interval.isSet() ? this.interval.get() : null;
        String cronVal = this.cron.isSet() && !this.cron.get().isBlank() ? this.cron.get().trim() : null;
        if (intervalVal != null && cronVal != null) {
            fail(cli, "Pass only one of --cron and --interval (both given)");
            return null;
        }
        if (intervalVal != null && intervalVal < AutoRefresh.MIN_INTERVAL_S) {
            fail(cli, "--interval must be >= " + AutoRefresh.MIN_INTERVAL_S + " seconds (got " + intervalVal + ")");
            return null;
        }
        if (cronVal != null) {
            try {
                CronSchedule.parse(cronVal);
            } catch (IllegalArgumentException e) {
                fail(cli, "Invalid --cron: " + e.getMessage());
                return null;
            }
        }
        if (intervalVal == null && cronVal == null) cronVal = DEFAULT_CRON;
        String scheduleText = intervalVal != null ? "interval=" + intervalVal + "s" : "cron=" + cronVal;

        try {
            if (Database.read(() -> new Projects(Database.getConnection()).findByName(sourceName)) != null) {
                fail(cli, "Source '" + sourceName + "' already exists; pass another --source, or run '" + PN.refresh + " --source "
                    + sourceName + "' to update it");
                return null;
            }
        } catch (SQLException e) {
            fail(cli, "Database error: " + e.getMessage());
            return null;
        }

        Path base = checkoutBase(cli, this.dir.isSet() ? this.dir.get() : null);
        Path target = base.resolve(sourceName);
        if (Files.exists(target)) {
            boolean emptyDir;
            try (var entries = Files.isDirectory(target) ? Files.list(target) : null) {
                emptyDir = entries != null && entries.findAny().isEmpty();
            } catch (IOException e) {
                emptyDir = false;
            }
            if (!emptyDir) {
                fail(cli, "Target folder '" + target + "' already exists and is not empty; pass another --source or --dir");
                return null;
            }
        }
        LOG.info(PN.add_git_repo + ": validated url=" + urlVal + " source=" + sourceName + " folder=" + target + " " + scheduleText);
        return new Plan(urlVal, sourceName, depthVal, intervalVal, cronVal, base, target, scheduleText);
    }

    /** Step 2: clone into the target folder; false after the failure was reported and the clone cleaned up. */
    private boolean cloneRepo(LynxIndexCLI cli, Plan plan) {
        ConsoleOutput console = cli.getConsole();
        String url = plan.url();
        Path base = plan.base();
        Path target = plan.target();
        boolean createdTarget = !Files.exists(target);
        boolean createdBase = !Files.exists(base);
        try {
            Files.createDirectories(base);
        } catch (IOException e) {
            fail(cli, "Cannot create checkout folder '" + base + "': " + e.getMessage());
            return false;
        }
        console.printInfo("Cloning " + url + " into " + target + " ...");
        LOG.info(PN.add_git_repo + ": cloning " + url + " into " + target);
        GitUpdater.PullResult cloned = GitUpdater.clone(url, target, this.branch.get(), plan.depth(),
            GitUpdater.DEFAULT_CLONE_TIMEOUT_S);
        if (!cloned.ok()) {
            if (createdTarget) removeTree(target);
            if (createdBase) {
                try { Files.deleteIfExists(base); } catch (IOException e) { /* not empty: keep */ }
            }
            LOG.warning(PN.add_git_repo + ": clone failed: " + cloned.message());
            fail(cli, "git clone failed: " + cloned.message() + ". Nothing was added.");
            return false;
        }
        return true;
    }

    /** Steps 3 and 4: add_source (register only), then auto_refresh_add (update type git); false after the error was reported. */
    private boolean register(LynxIndexCLI cli, Plan plan) {
        ConsoleOutput console = cli.getConsole();
        String sourceName = plan.sourceName();
        String scheduleText = plan.scheduleText();
        Integer intervalVal = plan.interval();
        String cronFinal = plan.cron();
        String folder = plan.target().toString();
        String addCmd = PN.add_source + " " + quote(folder) + " --source " + sourceName
            + (this.max_file_kb.isSet() ? " --max_file_kb " + this.max_file_kb.get() : "")
            + (this.description.get() != null && !this.description.get().isBlank()
                ? " --description " + quote(this.description.get()) : "")
            + (this.h_language.get() != null && !this.h_language.get().isBlank() ? " --h_language " + this.h_language.get() : "")
            + " --skip_index true";
        String schedCmd = PN.auto_refresh_add + " --source " + sourceName
            + (intervalVal != null ? " --interval " + intervalVal : " --cron " + quote(cronFinal)) + " --update_type git";
        String refreshCmd = PN.refresh + " --source " + sourceName;
        LOG.info(PN.add_git_repo + ": " + PN.add_source + " " + sourceName);
        if (!AddSourceCommand.addSource(cli, folder, sourceName, this.max_file_kb.isSet() ? this.max_file_kb.get() : null,
                this.description.get(), this.h_language.get(), true)) {
            cli.setExitCode(1);
            console.printError(PN.add_git_repo + " stopped: the clone is kept in " + folder + ", " + PN.add_source + " failed, "
                + "no schedule was added and nothing was indexed. Finish by hand: " + addCmd + " ; " + schedCmd + " ; " + refreshCmd);
            return false;
        }

        // ---- Step 4: auto_refresh_add (update type git) ----
        LOG.info(PN.add_git_repo + ": " + PN.auto_refresh_add + " " + sourceName + " " + scheduleText);
        if (!AutoRefreshAddCommand.addSchedule(cli, sourceName, null, intervalVal, cronFinal == null ? null : cronFinal, "git")) {
            cli.setExitCode(1);
            console.printError(PN.add_git_repo + " stopped: the clone is kept in " + folder + " and source '" + sourceName
                + "' is registered, but the schedule was not added and nothing was indexed. Finish by hand: "
                + schedCmd + " ; " + refreshCmd);
            return false;
        }
        return true;
    }

    /** Step 5: the first refresh unless --skip_refresh; returns its text for the summary. */
    private String firstRefresh(LynxIndexCLI cli, Plan plan) {
        ConsoleOutput console = cli.getConsole();
        boolean skipRefresh = Boolean.TRUE.equals(this.skip_refresh.get());
        String sourceName = plan.sourceName();
        String folder = plan.target().toString();
        String refreshCmd = PN.refresh + " --source " + sourceName;
        String refreshText;
        if (skipRefresh) {
            refreshText = "skipped (--skip_refresh true); run: " + refreshCmd;
        } else {
            LOG.info(PN.add_git_repo + ": refresh " + sourceName);
            RefreshResult result = RefreshCommand.refreshOneSource(cli, sourceName, folder, null);
            if (!result.ok()) {
                cli.setExitCode(1);
                console.printError(PN.add_git_repo + ": the first refresh failed; the clone, the source and the schedule are in place. "
                    + "Retry with: " + refreshCmd);
                refreshText = "FAILED; retry with: " + refreshCmd;
            } else {
                refreshText = "ok, " + result.added() + " file(s) indexed";
            }
        }

        return refreshText;
    }

    /** Step 6: the summary of what was done. */
    private static void printSummary(ConsoleOutput console, Plan plan, String head, String refreshText) {
        String sourceName = plan.sourceName();
        String folder = plan.target().toString();
        String scheduleText = plan.scheduleText();
        LOG.info(PN.add_git_repo + ": done " + sourceName);
        console.printSuccess(PN.add_git_repo + " summary:\n"
            + "  source:   " + sourceName + "\n"
            + "  folder:   " + folder + "\n"
            + "  revision: " + (head == null ? "-" : head) + "\n"
            + "  schedule: " + scheduleText + " update_type=git\n"
            + "  refresh:  " + refreshText + "\n"
            + "Next: " + PN.list_sources + " (the checkout folder is kept if you remove the source)");
    }

    private static final Logger LOG = Log.get("add_git_repo");
    private static final String DEFAULT_CRON = "@daily";
    private static final Pattern SOURCE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
    private static final Pattern SCP_LIKE = Pattern.compile("[A-Za-z0-9._-]+@[A-Za-z0-9.-]+:[^\\s]+");

    @Override
    public boolean isChunked() { return true; }

    @Override
    public boolean isCancellable() { return true; }

    private static void fail(LynxIndexCLI cli, String message) {
        cli.getConsole().printError(message);
        cli.setExitCode(1);
    }

    private static String quote(String text) {
        return "\"" + text.replace("\"", "\\\"") + "\"";
    }

    /** Null when {@code url} is acceptable: https, ssh, file:// (or scp-like user@host:path) or an existing local folder. */
    static String checkUrl(String url) {
        if (url == null || url.isBlank()) return "url is required: a git repository URL (https, ssh or a local path)";
        if (url.startsWith("-")) return "Invalid url '" + url + "': must not start with '-'";
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("https://") || lower.startsWith("ssh://") || lower.startsWith("file://")) {
            return lower.matches("[a-z]+://.+") ? null : "Invalid url '" + url + "'";
        }
        if (SCP_LIKE.matcher(url).matches()) return null;
        if (url.contains("::") || lower.matches("^[a-z][a-z0-9+.-]*:.*") && !Files.isDirectory(Path.of(url))) {
            return "Unsupported url '" + url + "': use an https, ssh or file:// URL or a local folder";
        }
        if (!Files.isDirectory(Path.of(url))) return "Not a git URL and not an existing folder: " + url;
        return null;
    }

    /** Repo name from the URL: last path segment without trailing slashes and '.git'; null when none. */
    static String repoNameFromUrl(String url) {
        String u = url.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (u.endsWith(".git")) u = u.substring(0, u.length() - 4);
        int cut = Math.max(u.lastIndexOf('/'), u.lastIndexOf(':'));
        String name = u.substring(cut + 1);
        return name.isBlank() ? null : name;
    }

    /** Checkout base folder: --dir, else config git_checkout_dir, else 'repos' next to the database file. */
    private static Path checkoutBase(LynxIndexCLI cli, String dirArg) {
        if (dirArg != null && !dirArg.isBlank()) return Path.of(dirArg.trim()).toAbsolutePath().normalize();
        String dbName = Database.getPath() != null ? Database.getPath() : cli.getConfig().database_name;
        Path dbDir = Path.of(dbName).toAbsolutePath().getParent();
        String cfg = cli.getConfig().git_checkout_dir;
        if (cfg != null && !cfg.isBlank()) {
            Path p = Path.of(cfg.trim());
            if (p.isAbsolute() || dbDir == null) return p.toAbsolutePath().normalize();
            return dbDir.resolve(p).normalize();
        }
        return (dbDir == null ? Path.of("repos").toAbsolutePath() : dbDir.resolve("repos")).normalize();
    }

    /** Deletes a folder this command created (only used for a failed clone); never follows symlinks. */
    private static void removeTree(Path root) {
        try (var walk = Files.walk(root)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException e) { /* best effort */ }
            });
        } catch (IOException e) { /* best effort */ }
    }
//--jtl--helpers--end--*

    // Internal name (the entity name; hidden alias, never listed), group and aliases (generated from
    // command(...) / group(...) / alias(...) in commands/groups/*.def)
    @Override
    public String getInternalName() {
        return "add_git_repo";
    }

    @Override
    public String getGroup() {
        return "sources";
    }

    @Override
    public String getGroupTitle() {
        return "Sources";
    }

}
