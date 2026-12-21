// @file_purpose Configuration class for LynxIndexCLI which reads config from json file
// @keywords meili_host meili_index_name database_name mcp_http_port loadOrDefault toJson auto_refresh_enabled resolveConfigPath --auto-refresh
// AUTO-GENERATED from configs/configs.jtl and configs/config.def.
// To add new configuration params modify config.def file.
// To change general logic modify configs.jtl
// Then regenerate by command "./run.sh generate"
// For details about jtl (java template language) tool and syntax see "external/jtl/README.md"

package lynxindex;

import java.io.*;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Reading configuration from a json file
 */
public class LynxIndexConfiguration {

    // Configuration file path
    private static final String DEFAULT_CONFIG_FILE = "configuration.json";

    /** Result of resolving the configuration file path from CLI args and/or environment. */
    public static class ConfigResolution {
        public final String path;
        public final boolean explicit;
        public final String[] remainingArgs;
        public final boolean autoRefresh;

        public ConfigResolution(String path, boolean explicit, String[] remainingArgs, boolean autoRefresh) {
            this.path = path;
            this.explicit = explicit;
            this.remainingArgs = remainingArgs;
            this.autoRefresh = autoRefresh;
        }
    }

    /**
     * Resolves the effective configuration file path.
     * Priority: {@code --config} flag &gt; {@code envValue} &gt; implicit default (null).
     * Strips the {@code --config} flag and its value, and the {@code --auto-refresh} flag,
     * from {@code args}; {@link ConfigResolution#remainingArgs} has the rest.
     *
     * @throws IllegalArgumentException if {@code --config} is present but no path follows it
     */
    static ConfigResolution resolveConfigPath(String[] args, String envValue) {
        List<String> remaining = new ArrayList<>(Arrays.asList(args));
        // Strip --auto-refresh first (order-independent relative to --config) so it never
        // leaks into remainingArgs / the CLI command parser, exactly like --config.
        boolean autoRefresh = false;
        for (int i = 0; i < remaining.size(); i++) {
            if (remaining.get(i).equals("--auto-refresh")) {
                remaining.remove(i);
                autoRefresh = true;
                break;
            }
        }
        for (int i = 0; i < remaining.size(); i++) {
            String arg = remaining.get(i);
            if (arg.startsWith("--config=")) {
                String path = arg.substring("--config=".length());
                remaining.remove(i);
                return new ConfigResolution(path, true, remaining.toArray(new String[0]), autoRefresh);
            } else if (arg.equals("--config")) {
                if (i + 1 >= remaining.size()) {
                    throw new IllegalArgumentException("Error: --config requires a path");
                }
                String path = remaining.get(i + 1);
                remaining.remove(i + 1);
                remaining.remove(i);
                return new ConfigResolution(path, true, remaining.toArray(new String[0]), autoRefresh);
            }
        }
        if (envValue != null && !envValue.isEmpty()) {
            return new ConfigResolution(envValue, true, remaining.toArray(new String[0]), autoRefresh);
        }
        return new ConfigResolution(null, false, remaining.toArray(new String[0]), autoRefresh);
    }

    /**
     * Resolves the effective configuration file path from CLI args and the
     * {@code LYNX_INDEX_CONFIG} environment variable.
     *
     * @throws IllegalArgumentException if {@code --config} is present but no path follows it
     */
    public static ConfigResolution resolveConfigPath(String[] args) {
        return resolveConfigPath(args, System.getenv("LYNX_INDEX_CONFIG"));
    }

    /**
     * Loads configuration from an explicit path (strict: throws {@link IOException} if missing).
     * Falls back to {@link #loadOrDefault(ConfigStore)} when {@code explicitPath} is {@code null}.
     *
     * @throws IOException if {@code explicitPath} is non-null and the file does not exist or cannot be read
     */
    public static LynxIndexConfiguration loadOrDefault(ConfigStore store, String explicitPath) throws IOException {
        if (explicitPath == null) {
            return loadOrDefault(store);
        }
        if (!Files.exists(Paths.get(explicitPath))) {
            throw new IOException("Fatal: configuration file not found: " + explicitPath);
        }
        LynxIndexConfiguration config = loadFromFile(explicitPath);
        config.configStore = store;
        if (store != null) {
            try {
                config.loadFromStore();
            } catch (SQLException e) {
                System.err.println("Warning: Failed to load configuration from store: " + e.getMessage());
            }
        }
        return config;
    }
    public String database_name = "lynx_index.db"; ///< SQLite database file path
    public String database_debug_commands = "False"; ///< True or False
    public String database_query_timeout_seconds = "5"; ///< Wall-time bound in seconds of one search_by_element, outline or read_element lookup in the database; when it is hit the lookup stops with a message naming this key. Raise it for very large element tables. reports keep their own fixed bound
    public String db_gate_write_chunk_rows = "500"; ///< Files/rows per write chunk of batched exclusive commands (source_remove): each chunk is one short DB transaction, and MCP reads waiting for the DB run between chunks
    public String db_gate_writer_wait_warn_ms = "5000"; ///< Log a warning when a write chunk has waited this many ms for readers (readers have priority, a writer never preempts them); 0 = never warn
    public String db_gate_write_hold_warn_ms = "2000"; ///< Log a warning when one write chunk held the DB this many ms (all MCP reads waited for it); 0 = never warn
    public String output_max_width_plain = "500"; ///< Max characters per value/line in plain mode output
    public String meili_host = "http://localhost:7700"; ///< Meilisearch host URL (default: http://localhost:7700)
    public String meili_master_key_env_name = "MEILI_MASTER_KEY"; ///< Env var name holding the Meilisearch master key; set to None to run without auth
    public String meili_index_name = "lynx_index"; ///< Meilisearch index name
    public String meili_batch_size = "1000"; ///< Number of documents per batch push to Meilisearch
    public String meili_task_timeout_minutes = "240"; ///< Max minutes to wait for one Meilisearch task (settings change, compaction, bulk push) before giving up; raise it for very large indexes
    public String mcp_http_enabled = "False"; ///< Set to True to enable the HTTP MCP server
    public String mcp_http_bind_address = "127.0.0.1"; ///< Address to bind the HTTP MCP server
    public String mcp_http_port = "8765"; ///< Port for the HTTP MCP server
    public String mcp_http_auth_token = "None"; ///< Bearer token for auth; None = no auth required
    public String mcp_http_max_pending_requests = "16"; ///< Max queued+in-flight requests before load-shedding (0 = unlimited)
    public String mcp_http_max_body_bytes = "1048576"; ///< Max size in bytes of one HTTP MCP request body; larger bodies are answered with HTTP 413 (0 = unlimited)
    public String mcp_http_grep_max_seconds = "60"; ///< Wall-time bound in seconds of one grep call over MCP; when it is hit the partial result is returned with a one-line notice (0 = unbounded). The CLI grep is never bounded
    public String mcp_http_skills_ttl_ms = "3600000"; ///< Cache hint (ttlMs) in milliseconds the MCP server sends with skills/list, skills/get, resources/* and server/discover (MCP Skills extension); the served files change only with a new build
    public String grep_index_warmup = "True"; ///< Read the grep trigram index files once in the background after the server or the TUI starts (and after a refresh wrote new segments) so the first grep does not wait for a cold disk; the corpus files are not read. False = no warm-up
    public String tui_keys = ""; ///< Key overrides for the terminal UI: action=Key[,Key...] separated by ';', e.g. help=F1,Alt+1;exit=F10,Alt+0. Actions: help search sources mcp_log tasks menu exit. Keys: F1-F12, Alt+<char>, Ctrl+<letter>, Esc. Empty = defaults
    public String tui_key_timeout_ms = "50"; ///< Milliseconds the terminal UI waits after Esc for the rest of a key sequence (Esc then a digit within this time = Alt+digit)
    public String tui_double_esc_ms = "400"; ///< Milliseconds within which a second Esc clears the prompt line of the terminal UI (a single Esc does not edit)
    public String tui_mouse = "True"; ///< Set to False to start the terminal UI without mouse tracking (keeps normal terminal text selection)
    public String history_file = "lynx_index_history"; ///< Prompt input history file (Up/Down, Ctrl+R), kept across sessions with mode 0600; a relative path is resolved against the directory of the database file; None = do not persist
    public String history_size = "1000"; ///< Max number of prompt history entries kept
    public String auto_refresh_enabled = "False"; ///< Set to True to run the background auto-refresh scheduler in this process
    public String git_checkout_dir = ""; ///< Base folder for repositories cloned by source_add_git (one subfolder per source); empty = a 'repos' folder next to the database file; a relative path is resolved against the directory of the database file. Overridden per call by source_add_git --dir
    public String element_parse_timeout_ms = "5000"; ///< Wall-time budget in ms for parsing and extracting the elements of ONE file; a file that exceeds it is recorded as a parse error 'parse timed out after N ms' and the refresh continues (0 = no deadline). The slowest real source file takes about 150 ms
    public String element_max_file_kb = "512"; ///< Files larger than this many KB are not parsed for elements (recorded as parse error 'file too large for element parsing'; 0 = no limit). Equal to the default per-source --max_file_kb of refresh, so nothing is skipped by default; a source refreshed with a larger --max_file_kb raises the parse exposure unless this is lowered
    public String element_parse_mode = "process"; ///< Where elements are parsed: 'process' (default) runs the native Tree-sitter parse in a long-lived child JVM worker, so a native crash or a hang costs one file (recorded as parse error) and never the server; 'inprocess' parses inside the server JVM (a native crash then ends the server; the crash marker still prevents a crash loop). The worker costs about 0.12 s once per refresh and 6 to 10 percent per file
    public String element_worker_timeout_ms = "10000"; ///< Hard per-file deadline of the parse worker in ms: a worker that has not replied by then is killed and respawned and the file is recorded as 'parser timed out' (0 = none). Should be larger than parse_timeout_ms, which is the cooperative deadline inside the worker
    public String element_worker_max_crashes = "5"; ///< Crash storm guard: after this many worker deaths (crash or kill) in one refresh, element indexing stops for the rest of that refresh and is logged; the skipped files are retried by the next refresh (0 = no limit)
    public String element_worker_xmx_mb = "512"; ///< Heap cap (-Xmx, in MB) of the parse worker JVM, so a pathological file cannot starve the server
    public String element_max_line_bytes = "20000"; ///< Files with a line longer than this many bytes are not parsed for elements (recorded as parse error 'line too long'; 0 = no limit). Catches minified and generated one-liners; the longest line in real corpora is about 1300 bytes
    public String refresh_parallel = "2"; ///< Number of extra parse worker JVMs (and prefetch threads) a refresh uses to read, chunk and parse files ahead while one thread commits in disk order; 0 or 1 = serial. Halves the Java stage of a refresh at 2 and gains nothing beyond 4. Each extra worker costs about 250 to 275 MB of RAM. Ignored (serial) on machines with fewer than 4 cores; the system property lynx.refresh.parallel=N overrides it for developers
    public String log_enabled = "True"; ///< Set to False to disable logging to a file (console output on stderr is unaffected)
    public String log_file = "lynx_index.log"; ///< Log file path; a relative path is resolved against the directory of the database file
    public String log_level = "INFO"; ///< Log level: SEVERE, WARNING, INFO, CONFIG, FINE, FINER, FINEST or OFF
    public String log_max_bytes = "5000000"; ///< Max size in bytes of one log file before it is rotated
    public String log_max_files = "5"; ///< Number of rotated log files kept

    // ---- Typed view of the keys (ticket 3330). The fields above stay strings (the JSON file format is unchanged);
    // ---- each key has a ConfigSpec built from its type in config.def and a typed accessor get_<key>() that falls
    // ---- back to the default for a bad value. validate() lists every bad value.
    private static final ConfigSpec S_database_name = ConfigSpec.of("database_name", "lynx_index.db", "SQLite database file path", "path");
    /** {@code database_name} as text ({@code path}); the default for a bad value. */
    public String get_database_name() { return S_database_name.asString(database_name); }
    private static final ConfigSpec S_database_debug_commands = ConfigSpec.of("database_debug_commands", "False", "True or False", "bool");
    /** {@code database_debug_commands} as a flag; the default for a bad value. */
    public boolean get_database_debug_commands() { return S_database_debug_commands.asBool(database_debug_commands); }
    private static final ConfigSpec S_database_query_timeout_seconds = ConfigSpec.of("database_query_timeout_seconds", "5", "Wall-time bound in seconds of one search_by_element, outline or read_element lookup in the database; when it is hit the lookup stops with a message naming this key. Raise it for very large element tables. reports keep their own fixed bound", "int:1");
    /** {@code database_query_timeout_seconds} as a number ({@code int:1}); the default for a bad value. */
    public int get_database_query_timeout_seconds() { return (int) S_database_query_timeout_seconds.asLong(database_query_timeout_seconds); }
    private static final ConfigSpec S_db_gate_write_chunk_rows = ConfigSpec.of("db_gate_write_chunk_rows", "500", "Files/rows per write chunk of batched exclusive commands (source_remove): each chunk is one short DB transaction, and MCP reads waiting for the DB run between chunks", "long:1:100000");
    /** {@code db_gate_write_chunk_rows} as a number ({@code long:1:100000}); the default for a bad value. */
    public long get_db_gate_write_chunk_rows() { return S_db_gate_write_chunk_rows.asLong(db_gate_write_chunk_rows); }
    private static final ConfigSpec S_db_gate_writer_wait_warn_ms = ConfigSpec.of("db_gate_writer_wait_warn_ms", "5000", "Log a warning when a write chunk has waited this many ms for readers (readers have priority, a writer never preempts them); 0 = never warn", "long:0");
    /** {@code db_gate_writer_wait_warn_ms} as a number ({@code long:0}); the default for a bad value. */
    public long get_db_gate_writer_wait_warn_ms() { return S_db_gate_writer_wait_warn_ms.asLong(db_gate_writer_wait_warn_ms); }
    private static final ConfigSpec S_db_gate_write_hold_warn_ms = ConfigSpec.of("db_gate_write_hold_warn_ms", "2000", "Log a warning when one write chunk held the DB this many ms (all MCP reads waited for it); 0 = never warn", "long:0");
    /** {@code db_gate_write_hold_warn_ms} as a number ({@code long:0}); the default for a bad value. */
    public long get_db_gate_write_hold_warn_ms() { return S_db_gate_write_hold_warn_ms.asLong(db_gate_write_hold_warn_ms); }
    private static final ConfigSpec S_output_max_width_plain = ConfigSpec.of("output_max_width_plain", "500", "Max characters per value/line in plain mode output", "int:1");
    /** {@code output_max_width_plain} as a number ({@code int:1}); the default for a bad value. */
    public int get_output_max_width_plain() { return (int) S_output_max_width_plain.asLong(output_max_width_plain); }
    private static final ConfigSpec S_meili_host = ConfigSpec.of("meili_host", "http://localhost:7700", "Meilisearch host URL (default: http://localhost:7700)", "string");
    /** {@code meili_host} as text ({@code string}); the default for a bad value. */
    public String get_meili_host() { return S_meili_host.asString(meili_host); }
    private static final ConfigSpec S_meili_master_key_env_name = ConfigSpec.of("meili_master_key_env_name", "MEILI_MASTER_KEY", "Env var name holding the Meilisearch master key; set to None to run without auth", "string");
    /** {@code meili_master_key_env_name} as text ({@code string}); the default for a bad value. */
    public String get_meili_master_key_env_name() { return S_meili_master_key_env_name.asString(meili_master_key_env_name); }
    private static final ConfigSpec S_meili_index_name = ConfigSpec.of("meili_index_name", "lynx_index", "Meilisearch index name", "string");
    /** {@code meili_index_name} as text ({@code string}); the default for a bad value. */
    public String get_meili_index_name() { return S_meili_index_name.asString(meili_index_name); }
    private static final ConfigSpec S_meili_batch_size = ConfigSpec.of("meili_batch_size", "1000", "Number of documents per batch push to Meilisearch", "int:1");
    /** {@code meili_batch_size} as a number ({@code int:1}); the default for a bad value. */
    public int get_meili_batch_size() { return (int) S_meili_batch_size.asLong(meili_batch_size); }
    private static final ConfigSpec S_meili_task_timeout_minutes = ConfigSpec.of("meili_task_timeout_minutes", "240", "Max minutes to wait for one Meilisearch task (settings change, compaction, bulk push) before giving up; raise it for very large indexes", "int:1");
    /** {@code meili_task_timeout_minutes} as a number ({@code int:1}); the default for a bad value. */
    public int get_meili_task_timeout_minutes() { return (int) S_meili_task_timeout_minutes.asLong(meili_task_timeout_minutes); }
    private static final ConfigSpec S_mcp_http_enabled = ConfigSpec.of("mcp_http_enabled", "False", "Set to True to enable the HTTP MCP server", "bool");
    /** {@code mcp_http_enabled} as a flag; the default for a bad value. */
    public boolean get_mcp_http_enabled() { return S_mcp_http_enabled.asBool(mcp_http_enabled); }
    private static final ConfigSpec S_mcp_http_bind_address = ConfigSpec.of("mcp_http_bind_address", "127.0.0.1", "Address to bind the HTTP MCP server", "string");
    /** {@code mcp_http_bind_address} as text ({@code string}); the default for a bad value. */
    public String get_mcp_http_bind_address() { return S_mcp_http_bind_address.asString(mcp_http_bind_address); }
    private static final ConfigSpec S_mcp_http_port = ConfigSpec.of("mcp_http_port", "8765", "Port for the HTTP MCP server", "int:0:65535");
    /** {@code mcp_http_port} as a number ({@code int:0:65535}); the default for a bad value. */
    public int get_mcp_http_port() { return (int) S_mcp_http_port.asLong(mcp_http_port); }
    private static final ConfigSpec S_mcp_http_auth_token = ConfigSpec.of("mcp_http_auth_token", "None", "Bearer token for auth; None = no auth required", "string");
    /** {@code mcp_http_auth_token} as text ({@code string}); the default for a bad value. */
    public String get_mcp_http_auth_token() { return S_mcp_http_auth_token.asString(mcp_http_auth_token); }
    private static final ConfigSpec S_mcp_http_max_pending_requests = ConfigSpec.of("mcp_http_max_pending_requests", "16", "Max queued+in-flight requests before load-shedding (0 = unlimited)", "int:0");
    /** {@code mcp_http_max_pending_requests} as a number ({@code int:0}); the default for a bad value. */
    public int get_mcp_http_max_pending_requests() { return (int) S_mcp_http_max_pending_requests.asLong(mcp_http_max_pending_requests); }
    private static final ConfigSpec S_mcp_http_max_body_bytes = ConfigSpec.of("mcp_http_max_body_bytes", "1048576", "Max size in bytes of one HTTP MCP request body; larger bodies are answered with HTTP 413 (0 = unlimited)", "long:0");
    /** {@code mcp_http_max_body_bytes} as a number ({@code long:0}); the default for a bad value. */
    public long get_mcp_http_max_body_bytes() { return S_mcp_http_max_body_bytes.asLong(mcp_http_max_body_bytes); }
    private static final ConfigSpec S_mcp_http_grep_max_seconds = ConfigSpec.of("mcp_http_grep_max_seconds", "60", "Wall-time bound in seconds of one grep call over MCP; when it is hit the partial result is returned with a one-line notice (0 = unbounded). The CLI grep is never bounded", "long:0");
    /** {@code mcp_http_grep_max_seconds} as a number ({@code long:0}); the default for a bad value. */
    public long get_mcp_http_grep_max_seconds() { return S_mcp_http_grep_max_seconds.asLong(mcp_http_grep_max_seconds); }
    private static final ConfigSpec S_mcp_http_skills_ttl_ms = ConfigSpec.of("mcp_http_skills_ttl_ms", "3600000", "Cache hint (ttlMs) in milliseconds the MCP server sends with skills/list, skills/get, resources/* and server/discover (MCP Skills extension); the served files change only with a new build", "long:0");
    /** {@code mcp_http_skills_ttl_ms} as a number ({@code long:0}); the default for a bad value. */
    public long get_mcp_http_skills_ttl_ms() { return S_mcp_http_skills_ttl_ms.asLong(mcp_http_skills_ttl_ms); }
    private static final ConfigSpec S_grep_index_warmup = ConfigSpec.of("grep_index_warmup", "True", "Read the grep trigram index files once in the background after the server or the TUI starts (and after a refresh wrote new segments) so the first grep does not wait for a cold disk; the corpus files are not read. False = no warm-up", "bool");
    /** {@code grep_index_warmup} as a flag; the default for a bad value. */
    public boolean get_grep_index_warmup() { return S_grep_index_warmup.asBool(grep_index_warmup); }
    private static final ConfigSpec S_tui_keys = ConfigSpec.of("tui_keys", "", "Key overrides for the terminal UI: action=Key[,Key...] separated by ';', e.g. help=F1,Alt+1;exit=F10,Alt+0. Actions: help search sources mcp_log tasks menu exit. Keys: F1-F12, Alt+<char>, Ctrl+<letter>, Esc. Empty = defaults", "string");
    /** {@code tui_keys} as text ({@code string}); the default for a bad value. */
    public String get_tui_keys() { return S_tui_keys.asString(tui_keys); }
    private static final ConfigSpec S_tui_key_timeout_ms = ConfigSpec.of("tui_key_timeout_ms", "50", "Milliseconds the terminal UI waits after Esc for the rest of a key sequence (Esc then a digit within this time = Alt+digit)", "long:1");
    /** {@code tui_key_timeout_ms} as a number ({@code long:1}); the default for a bad value. */
    public long get_tui_key_timeout_ms() { return S_tui_key_timeout_ms.asLong(tui_key_timeout_ms); }
    private static final ConfigSpec S_tui_double_esc_ms = ConfigSpec.of("tui_double_esc_ms", "400", "Milliseconds within which a second Esc clears the prompt line of the terminal UI (a single Esc does not edit)", "long:1");
    /** {@code tui_double_esc_ms} as a number ({@code long:1}); the default for a bad value. */
    public long get_tui_double_esc_ms() { return S_tui_double_esc_ms.asLong(tui_double_esc_ms); }
    private static final ConfigSpec S_tui_mouse = ConfigSpec.of("tui_mouse", "True", "Set to False to start the terminal UI without mouse tracking (keeps normal terminal text selection)", "bool");
    /** {@code tui_mouse} as a flag; the default for a bad value. */
    public boolean get_tui_mouse() { return S_tui_mouse.asBool(tui_mouse); }
    private static final ConfigSpec S_history_file = ConfigSpec.of("history_file", "lynx_index_history", "Prompt input history file (Up/Down, Ctrl+R), kept across sessions with mode 0600; a relative path is resolved against the directory of the database file; None = do not persist", "path");
    /** {@code history_file} as text ({@code path}); the default for a bad value. */
    public String get_history_file() { return S_history_file.asString(history_file); }
    private static final ConfigSpec S_history_size = ConfigSpec.of("history_size", "1000", "Max number of prompt history entries kept", "int:1");
    /** {@code history_size} as a number ({@code int:1}); the default for a bad value. */
    public int get_history_size() { return (int) S_history_size.asLong(history_size); }
    private static final ConfigSpec S_auto_refresh_enabled = ConfigSpec.of("auto_refresh_enabled", "False", "Set to True to run the background auto-refresh scheduler in this process", "bool");
    /** {@code auto_refresh_enabled} as a flag; the default for a bad value. */
    public boolean get_auto_refresh_enabled() { return S_auto_refresh_enabled.asBool(auto_refresh_enabled); }
    private static final ConfigSpec S_git_checkout_dir = ConfigSpec.of("git_checkout_dir", "", "Base folder for repositories cloned by source_add_git (one subfolder per source); empty = a 'repos' folder next to the database file; a relative path is resolved against the directory of the database file. Overridden per call by source_add_git --dir", "path");
    /** {@code git_checkout_dir} as text ({@code path}); the default for a bad value. */
    public String get_git_checkout_dir() { return S_git_checkout_dir.asString(git_checkout_dir); }
    private static final ConfigSpec S_element_parse_timeout_ms = ConfigSpec.of("element_parse_timeout_ms", "5000", "Wall-time budget in ms for parsing and extracting the elements of ONE file; a file that exceeds it is recorded as a parse error 'parse timed out after N ms' and the refresh continues (0 = no deadline). The slowest real source file takes about 150 ms", "long:0");
    /** {@code element_parse_timeout_ms} as a number ({@code long:0}); the default for a bad value. */
    public long get_element_parse_timeout_ms() { return S_element_parse_timeout_ms.asLong(element_parse_timeout_ms); }
    private static final ConfigSpec S_element_max_file_kb = ConfigSpec.of("element_max_file_kb", "512", "Files larger than this many KB are not parsed for elements (recorded as parse error 'file too large for element parsing'; 0 = no limit). Equal to the default per-source --max_file_kb of refresh, so nothing is skipped by default; a source refreshed with a larger --max_file_kb raises the parse exposure unless this is lowered", "long:0");
    /** {@code element_max_file_kb} as a number ({@code long:0}); the default for a bad value. */
    public long get_element_max_file_kb() { return S_element_max_file_kb.asLong(element_max_file_kb); }
    private static final ConfigSpec S_element_parse_mode = ConfigSpec.of("element_parse_mode", "process", "Where elements are parsed: 'process' (default) runs the native Tree-sitter parse in a long-lived child JVM worker, so a native crash or a hang costs one file (recorded as parse error) and never the server; 'inprocess' parses inside the server JVM (a native crash then ends the server; the crash marker still prevents a crash loop). The worker costs about 0.12 s once per refresh and 6 to 10 percent per file", "enum:process|inprocess");
    /** {@code element_parse_mode} as text ({@code enum:process|inprocess}); the default for a bad value. */
    public String get_element_parse_mode() { return S_element_parse_mode.asString(element_parse_mode); }
    private static final ConfigSpec S_element_worker_timeout_ms = ConfigSpec.of("element_worker_timeout_ms", "10000", "Hard per-file deadline of the parse worker in ms: a worker that has not replied by then is killed and respawned and the file is recorded as 'parser timed out' (0 = none). Should be larger than parse_timeout_ms, which is the cooperative deadline inside the worker", "long:0");
    /** {@code element_worker_timeout_ms} as a number ({@code long:0}); the default for a bad value. */
    public long get_element_worker_timeout_ms() { return S_element_worker_timeout_ms.asLong(element_worker_timeout_ms); }
    private static final ConfigSpec S_element_worker_max_crashes = ConfigSpec.of("element_worker_max_crashes", "5", "Crash storm guard: after this many worker deaths (crash or kill) in one refresh, element indexing stops for the rest of that refresh and is logged; the skipped files are retried by the next refresh (0 = no limit)", "int:0");
    /** {@code element_worker_max_crashes} as a number ({@code int:0}); the default for a bad value. */
    public int get_element_worker_max_crashes() { return (int) S_element_worker_max_crashes.asLong(element_worker_max_crashes); }
    private static final ConfigSpec S_element_worker_xmx_mb = ConfigSpec.of("element_worker_xmx_mb", "512", "Heap cap (-Xmx, in MB) of the parse worker JVM, so a pathological file cannot starve the server", "int:1");
    /** {@code element_worker_xmx_mb} as a number ({@code int:1}); the default for a bad value. */
    public int get_element_worker_xmx_mb() { return (int) S_element_worker_xmx_mb.asLong(element_worker_xmx_mb); }
    private static final ConfigSpec S_element_max_line_bytes = ConfigSpec.of("element_max_line_bytes", "20000", "Files with a line longer than this many bytes are not parsed for elements (recorded as parse error 'line too long'; 0 = no limit). Catches minified and generated one-liners; the longest line in real corpora is about 1300 bytes", "long:0");
    /** {@code element_max_line_bytes} as a number ({@code long:0}); the default for a bad value. */
    public long get_element_max_line_bytes() { return S_element_max_line_bytes.asLong(element_max_line_bytes); }
    private static final ConfigSpec S_refresh_parallel = ConfigSpec.of("refresh_parallel", "2", "Number of extra parse worker JVMs (and prefetch threads) a refresh uses to read, chunk and parse files ahead while one thread commits in disk order; 0 or 1 = serial. Halves the Java stage of a refresh at 2 and gains nothing beyond 4. Each extra worker costs about 250 to 275 MB of RAM. Ignored (serial) on machines with fewer than 4 cores; the system property lynx.refresh.parallel=N overrides it for developers", "int:0:16");
    /** {@code refresh_parallel} as a number ({@code int:0:16}); the default for a bad value. */
    public int get_refresh_parallel() { return (int) S_refresh_parallel.asLong(refresh_parallel); }
    private static final ConfigSpec S_log_enabled = ConfigSpec.of("log_enabled", "True", "Set to False to disable logging to a file (console output on stderr is unaffected)", "bool");
    /** {@code log_enabled} as a flag; the default for a bad value. */
    public boolean get_log_enabled() { return S_log_enabled.asBool(log_enabled); }
    private static final ConfigSpec S_log_file = ConfigSpec.of("log_file", "lynx_index.log", "Log file path; a relative path is resolved against the directory of the database file", "path");
    /** {@code log_file} as text ({@code path}); the default for a bad value. */
    public String get_log_file() { return S_log_file.asString(log_file); }
    private static final ConfigSpec S_log_level = ConfigSpec.of("log_level", "INFO", "Log level: SEVERE, WARNING, INFO, CONFIG, FINE, FINER, FINEST or OFF", "enum:SEVERE|WARNING|INFO|CONFIG|FINE|FINER|FINEST|OFF");
    /** {@code log_level} as text ({@code enum:SEVERE|WARNING|INFO|CONFIG|FINE|FINER|FINEST|OFF}); the default for a bad value. */
    public String get_log_level() { return S_log_level.asString(log_level); }
    private static final ConfigSpec S_log_max_bytes = ConfigSpec.of("log_max_bytes", "5000000", "Max size in bytes of one log file before it is rotated", "int:1");
    /** {@code log_max_bytes} as a number ({@code int:1}); the default for a bad value. */
    public int get_log_max_bytes() { return (int) S_log_max_bytes.asLong(log_max_bytes); }
    private static final ConfigSpec S_log_max_files = ConfigSpec.of("log_max_files", "5", "Number of rotated log files kept", "int:1");
    /** {@code log_max_files} as a number ({@code int:1}); the default for a bad value. */
    public int get_log_max_files() { return (int) S_log_max_files.asLong(log_max_files); }

    /** Every key with its type, default and description, in config.def order. */
    public static List<ConfigSpec> specs() {
        return Arrays.asList(
            S_database_name,
            S_database_debug_commands,
            S_database_query_timeout_seconds,
            S_db_gate_write_chunk_rows,
            S_db_gate_writer_wait_warn_ms,
            S_db_gate_write_hold_warn_ms,
            S_output_max_width_plain,
            S_meili_host,
            S_meili_master_key_env_name,
            S_meili_index_name,
            S_meili_batch_size,
            S_meili_task_timeout_minutes,
            S_mcp_http_enabled,
            S_mcp_http_bind_address,
            S_mcp_http_port,
            S_mcp_http_auth_token,
            S_mcp_http_max_pending_requests,
            S_mcp_http_max_body_bytes,
            S_mcp_http_grep_max_seconds,
            S_mcp_http_skills_ttl_ms,
            S_grep_index_warmup,
            S_tui_keys,
            S_tui_key_timeout_ms,
            S_tui_double_esc_ms,
            S_tui_mouse,
            S_history_file,
            S_history_size,
            S_auto_refresh_enabled,
            S_git_checkout_dir,
            S_element_parse_timeout_ms,
            S_element_max_file_kb,
            S_element_parse_mode,
            S_element_worker_timeout_ms,
            S_element_worker_max_crashes,
            S_element_worker_xmx_mb,
            S_element_max_line_bytes,
            S_refresh_parallel,
            S_log_enabled,
            S_log_file,
            S_log_level,
            S_log_max_bytes,
            S_log_max_files
        );
    }

    /** Keys of the JSON file that are not configuration keys (ignored); set by {@link #fromJson}. */
    private List<String> unknownKeys = new ArrayList<>();

    /** The unknown keys found in the loaded configuration file (not the legacy ones named in {@link #REMOVED_KEY_PREFIXES}). */
    public List<String> unknownKeys() { return new ArrayList<>(unknownKeys); }

    /**
     * Checks every key against its type and range and lists each bad value (and each unknown key of the file) with
     * its key. Never throws; the accessors already use the default for a bad value, so this is a report only.
     */
    public List<ConfigSpec.Issue> validate() {
        List<ConfigSpec.Issue> out = new ArrayList<>();
        ConfigSpec.Issue i;
        if ((i = S_database_name.validate(database_name)) != null) out.add(i);
        if ((i = S_database_debug_commands.validate(database_debug_commands)) != null) out.add(i);
        if ((i = S_database_query_timeout_seconds.validate(database_query_timeout_seconds)) != null) out.add(i);
        if ((i = S_db_gate_write_chunk_rows.validate(db_gate_write_chunk_rows)) != null) out.add(i);
        if ((i = S_db_gate_writer_wait_warn_ms.validate(db_gate_writer_wait_warn_ms)) != null) out.add(i);
        if ((i = S_db_gate_write_hold_warn_ms.validate(db_gate_write_hold_warn_ms)) != null) out.add(i);
        if ((i = S_output_max_width_plain.validate(output_max_width_plain)) != null) out.add(i);
        if ((i = S_meili_host.validate(meili_host)) != null) out.add(i);
        if ((i = S_meili_master_key_env_name.validate(meili_master_key_env_name)) != null) out.add(i);
        if ((i = S_meili_index_name.validate(meili_index_name)) != null) out.add(i);
        if ((i = S_meili_batch_size.validate(meili_batch_size)) != null) out.add(i);
        if ((i = S_meili_task_timeout_minutes.validate(meili_task_timeout_minutes)) != null) out.add(i);
        if ((i = S_mcp_http_enabled.validate(mcp_http_enabled)) != null) out.add(i);
        if ((i = S_mcp_http_bind_address.validate(mcp_http_bind_address)) != null) out.add(i);
        if ((i = S_mcp_http_port.validate(mcp_http_port)) != null) out.add(i);
        if ((i = S_mcp_http_auth_token.validate(mcp_http_auth_token)) != null) out.add(i);
        if ((i = S_mcp_http_max_pending_requests.validate(mcp_http_max_pending_requests)) != null) out.add(i);
        if ((i = S_mcp_http_max_body_bytes.validate(mcp_http_max_body_bytes)) != null) out.add(i);
        if ((i = S_mcp_http_grep_max_seconds.validate(mcp_http_grep_max_seconds)) != null) out.add(i);
        if ((i = S_mcp_http_skills_ttl_ms.validate(mcp_http_skills_ttl_ms)) != null) out.add(i);
        if ((i = S_grep_index_warmup.validate(grep_index_warmup)) != null) out.add(i);
        if ((i = S_tui_keys.validate(tui_keys)) != null) out.add(i);
        if ((i = S_tui_key_timeout_ms.validate(tui_key_timeout_ms)) != null) out.add(i);
        if ((i = S_tui_double_esc_ms.validate(tui_double_esc_ms)) != null) out.add(i);
        if ((i = S_tui_mouse.validate(tui_mouse)) != null) out.add(i);
        if ((i = S_history_file.validate(history_file)) != null) out.add(i);
        if ((i = S_history_size.validate(history_size)) != null) out.add(i);
        if ((i = S_auto_refresh_enabled.validate(auto_refresh_enabled)) != null) out.add(i);
        if ((i = S_git_checkout_dir.validate(git_checkout_dir)) != null) out.add(i);
        if ((i = S_element_parse_timeout_ms.validate(element_parse_timeout_ms)) != null) out.add(i);
        if ((i = S_element_max_file_kb.validate(element_max_file_kb)) != null) out.add(i);
        if ((i = S_element_parse_mode.validate(element_parse_mode)) != null) out.add(i);
        if ((i = S_element_worker_timeout_ms.validate(element_worker_timeout_ms)) != null) out.add(i);
        if ((i = S_element_worker_max_crashes.validate(element_worker_max_crashes)) != null) out.add(i);
        if ((i = S_element_worker_xmx_mb.validate(element_worker_xmx_mb)) != null) out.add(i);
        if ((i = S_element_max_line_bytes.validate(element_max_line_bytes)) != null) out.add(i);
        if ((i = S_refresh_parallel.validate(refresh_parallel)) != null) out.add(i);
        if ((i = S_log_enabled.validate(log_enabled)) != null) out.add(i);
        if ((i = S_log_file.validate(log_file)) != null) out.add(i);
        if ((i = S_log_level.validate(log_level)) != null) out.add(i);
        if ((i = S_log_max_bytes.validate(log_max_bytes)) != null) out.add(i);
        if ((i = S_log_max_files.validate(log_max_files)) != null) out.add(i);
        out.addAll(ConfigSpec.unknownKeyIssues(unknownKeys));
        return out;
    }

    // Config store reference for persistent storage (optional, may be null)
    private ConfigStore configStore;

    public LynxIndexConfiguration() {}

    /**
     * Load configuration from JSON file
     */
    public static LynxIndexConfiguration loadFromFile(String filepath) throws IOException {
        String content = new String(Files.readAllBytes(Paths.get(filepath)), StandardCharsets.UTF_8);
        return fromJson(content);
    }

    /**
     * Load configuration with optional persistent store support.
     * Database values are loaded first, then overwritten by JSON file if present.
     *
     * @param store ConfigStore instance (can be null for file-only mode)
     */
    public static LynxIndexConfiguration loadOrDefault(ConfigStore store) {
        LynxIndexConfiguration config = new LynxIndexConfiguration();
        config.configStore = store;

        if (store != null) {
            try {
                config.loadFromStore();
            } catch (SQLException e) {
                System.err.println("Warning: Failed to load configuration from store: " + e.getMessage());
            }
        }

        try {
            LynxIndexConfiguration fileConfig = loadFromFile(DEFAULT_CONFIG_FILE);
            config.copyFieldsFrom(fileConfig);
        } catch (IOException e) {
            if (Files.exists(Paths.get(DEFAULT_CONFIG_FILE))) {
                System.err.println("Warning: Failed to read configuration file, overwriting with defaults: " + e.getMessage());
            }
            try {
                config.saveToFile();
            } catch (IOException saveEx) {
                System.err.println("Warning: Failed to write default configuration file: " + saveEx.getMessage());
            }
        }

        return config;
    }

    private static String escapeJson(String text) {
        return text.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    public void saveToFile(String filepath) throws IOException {
        writeConfigFile(Paths.get(filepath), toJson());
    }

    private static volatile boolean permissionWarningLogged = false;

    /**
     * Writes a configuration file (it holds the MCP bearer token) with POSIX mode rw------- (ticket 3250).
     * A new file is created with that mode, an existing one is tightened after the write. On file systems
     * without POSIX permissions this is skipped; a failure to set the mode is logged once on stderr.
     */
    public static void writeConfigFile(java.nio.file.Path path, String json) throws IOException {
        java.util.Set<java.nio.file.attribute.PosixFilePermission> rw = java.nio.file.attribute.PosixFilePermissions.fromString("rw-------");
        boolean posix = path.toAbsolutePath().getFileSystem().supportedFileAttributeViews().contains("posix");
        try {
            if (posix && !Files.exists(path)) {
                Files.createFile(path, java.nio.file.attribute.PosixFilePermissions.asFileAttribute(rw));
            }
        } catch (java.nio.file.FileAlreadyExistsException ignore) {
            // raced with another writer: fall through to the write and the chmod below
        } catch (IOException | UnsupportedOperationException e) {
            warnPermissionsOnce(path, e);
        }
        Files.write(path, json.getBytes(StandardCharsets.UTF_8));
        if (!posix) return;
        try {
            Files.setPosixFilePermissions(path, rw);
        } catch (IOException | UnsupportedOperationException e) {
            warnPermissionsOnce(path, e);
        }
    }

    private static void warnPermissionsOnce(java.nio.file.Path path, Exception e) {
        if (permissionWarningLogged) return;
        permissionWarningLogged = true;
        System.err.println("Warning: could not restrict permissions of " + path + " to rw-------: " + e.getMessage());
    }

    /** Masks a secret for display: {@code ***} plus its last 4 characters; {@code ***} alone when 8 characters or shorter; unset values stay as they are. */
    public static String maskSecret(String secret) {
        if (secret == null) return "";
        if (secret.isEmpty() || ConfigValues.isNone(secret)) return secret;
        return secret.length() <= 8 ? "***" : "***" + secret.substring(secret.length() - 4);
    }

    public void saveToFile() throws IOException {
        saveToFile(DEFAULT_CONFIG_FILE);
    }

    public void save() throws SQLException, IOException {
        if (configStore != null) saveToStore();
        saveToFile();
    }

    private void loadFromStore() throws SQLException {
        if (configStore == null) return;
        for (Field field : getClass().getDeclaredFields()) {
            if (isConfigField(field)) {
                String value = configStore.getConfig(field.getName());
                if (value != null) {
                    try { field.set(this, value); }
                    catch (IllegalAccessException e) {
                        System.err.println("Warning: Cannot set field " + field.getName() + ": " + e.getMessage());
                    }
                }
            }
        }
    }

    private void saveToStore() throws SQLException {
        if (configStore == null) return;
        for (Field field : getClass().getDeclaredFields()) {
            if (isConfigField(field)) {
                try {
                    String value = (String) field.get(this);
                    if (value != null) configStore.setConfig(field.getName(), value, null);
                } catch (IllegalAccessException e) {
                    System.err.println("Warning: Cannot get field " + field.getName() + ": " + e.getMessage());
                }
            }
        }
    }

    private void copyFieldsFrom(LynxIndexConfiguration other) {
        this.unknownKeys = new ArrayList<>(other.unknownKeys);
        for (Field field : getClass().getDeclaredFields()) {
            if (isConfigField(field)) {
                try { field.set(this, field.get(other)); }
                catch (IllegalAccessException e) {
                    System.err.println("Warning: Cannot copy field " + field.getName() + ": " + e.getMessage());
                }
            }
        }
    }

    private static boolean isConfigField(Field field) {
        return field.getType() == String.class
            && !Modifier.isStatic(field.getModifiers())
            && Modifier.isPublic(field.getModifiers());
    }

    public String toJson() {
        StringBuilder json = new StringBuilder("{\n");
        // Separator goes BEFORE each entry after the first, so the object never ends with a
        // trailing comma. Emitting "...,\n" per field and then "}" produces invalid JSON that
        // this class's own hand-rolled parser tolerates but jq/Python/editors reject.
        boolean first = true;
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"database_name\": \"").append(escapeJson(database_name)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"database_debug_commands\": \"").append(escapeJson(database_debug_commands)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"database_query_timeout_seconds\": \"").append(escapeJson(database_query_timeout_seconds)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"db_gate_write_chunk_rows\": \"").append(escapeJson(db_gate_write_chunk_rows)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"db_gate_writer_wait_warn_ms\": \"").append(escapeJson(db_gate_writer_wait_warn_ms)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"db_gate_write_hold_warn_ms\": \"").append(escapeJson(db_gate_write_hold_warn_ms)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"output_max_width_plain\": \"").append(escapeJson(output_max_width_plain)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"meili_host\": \"").append(escapeJson(meili_host)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"meili_master_key_env_name\": \"").append(escapeJson(meili_master_key_env_name)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"meili_index_name\": \"").append(escapeJson(meili_index_name)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"meili_batch_size\": \"").append(escapeJson(meili_batch_size)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"meili_task_timeout_minutes\": \"").append(escapeJson(meili_task_timeout_minutes)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"mcp_http_enabled\": \"").append(escapeJson(mcp_http_enabled)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"mcp_http_bind_address\": \"").append(escapeJson(mcp_http_bind_address)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"mcp_http_port\": \"").append(escapeJson(mcp_http_port)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"mcp_http_auth_token\": \"").append(escapeJson(mcp_http_auth_token)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"mcp_http_max_pending_requests\": \"").append(escapeJson(mcp_http_max_pending_requests)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"mcp_http_max_body_bytes\": \"").append(escapeJson(mcp_http_max_body_bytes)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"mcp_http_grep_max_seconds\": \"").append(escapeJson(mcp_http_grep_max_seconds)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"mcp_http_skills_ttl_ms\": \"").append(escapeJson(mcp_http_skills_ttl_ms)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"grep_index_warmup\": \"").append(escapeJson(grep_index_warmup)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"tui_keys\": \"").append(escapeJson(tui_keys)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"tui_key_timeout_ms\": \"").append(escapeJson(tui_key_timeout_ms)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"tui_double_esc_ms\": \"").append(escapeJson(tui_double_esc_ms)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"tui_mouse\": \"").append(escapeJson(tui_mouse)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"history_file\": \"").append(escapeJson(history_file)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"history_size\": \"").append(escapeJson(history_size)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"auto_refresh_enabled\": \"").append(escapeJson(auto_refresh_enabled)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"git_checkout_dir\": \"").append(escapeJson(git_checkout_dir)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"element_parse_timeout_ms\": \"").append(escapeJson(element_parse_timeout_ms)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"element_max_file_kb\": \"").append(escapeJson(element_max_file_kb)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"element_parse_mode\": \"").append(escapeJson(element_parse_mode)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"element_worker_timeout_ms\": \"").append(escapeJson(element_worker_timeout_ms)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"element_worker_max_crashes\": \"").append(escapeJson(element_worker_max_crashes)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"element_worker_xmx_mb\": \"").append(escapeJson(element_worker_xmx_mb)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"element_max_line_bytes\": \"").append(escapeJson(element_max_line_bytes)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"refresh_parallel\": \"").append(escapeJson(refresh_parallel)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"log_enabled\": \"").append(escapeJson(log_enabled)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"log_file\": \"").append(escapeJson(log_file)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"log_level\": \"").append(escapeJson(log_level)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"log_max_bytes\": \"").append(escapeJson(log_max_bytes)).append("\"");
        if (!first) json.append(",\n");
        first = false;
        json.append("    \"log_max_files\": \"").append(escapeJson(log_max_files)).append("\"");
        json.append("\n}\n");
        return json.toString();
    }

    private static String extractJsonValue(String json, String key) throws Exception {
        String searchKey = "\"" + key + "\":";
        int startIndex = json.indexOf(searchKey);
        if (startIndex == -1) throw new Exception("Key not found: " + key);
        startIndex += searchKey.length();
        while (startIndex < json.length() && Character.isWhitespace(json.charAt(startIndex))) startIndex++;
        if (startIndex < json.length() && json.charAt(startIndex) != '\"') {
            // A bare number or true/false (hand-edited file): taken as its text, validated like any string value.
            int end = startIndex;
            while (end < json.length() && ",}\r\n \t".indexOf(json.charAt(end)) < 0) end++;
            String bare = json.substring(startIndex, end);
            if (bare.isEmpty() || bare.equals("null")) throw new Exception("Expected string value for key: " + key);
            return bare;
        }
        if (startIndex >= json.length()) throw new Exception("Expected string value for key: " + key);
        startIndex++;
        int endIndex = json.indexOf('\"', startIndex);
        if (endIndex == -1) throw new Exception("Unterminated string value for key: " + key);
        return json.substring(startIndex, endIndex);
    }

    public static LynxIndexConfiguration fromJson(String json) throws IOException {
        LynxIndexConfiguration config = new LynxIndexConfiguration();
        try {
            try { config.database_name = extractJsonValue(json, "database_name"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.database_debug_commands = extractJsonValue(json, "database_debug_commands"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.database_query_timeout_seconds = extractJsonValue(json, "database_query_timeout_seconds"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.db_gate_write_chunk_rows = extractJsonValue(json, "db_gate_write_chunk_rows"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.db_gate_writer_wait_warn_ms = extractJsonValue(json, "db_gate_writer_wait_warn_ms"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.db_gate_write_hold_warn_ms = extractJsonValue(json, "db_gate_write_hold_warn_ms"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.output_max_width_plain = extractJsonValue(json, "output_max_width_plain"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.meili_host = extractJsonValue(json, "meili_host"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.meili_master_key_env_name = extractJsonValue(json, "meili_master_key_env_name"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.meili_index_name = extractJsonValue(json, "meili_index_name"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.meili_batch_size = extractJsonValue(json, "meili_batch_size"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.meili_task_timeout_minutes = extractJsonValue(json, "meili_task_timeout_minutes"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.mcp_http_enabled = extractJsonValue(json, "mcp_http_enabled"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.mcp_http_bind_address = extractJsonValue(json, "mcp_http_bind_address"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.mcp_http_port = extractJsonValue(json, "mcp_http_port"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.mcp_http_auth_token = extractJsonValue(json, "mcp_http_auth_token"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.mcp_http_max_pending_requests = extractJsonValue(json, "mcp_http_max_pending_requests"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.mcp_http_max_body_bytes = extractJsonValue(json, "mcp_http_max_body_bytes"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.mcp_http_grep_max_seconds = extractJsonValue(json, "mcp_http_grep_max_seconds"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.mcp_http_skills_ttl_ms = extractJsonValue(json, "mcp_http_skills_ttl_ms"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.grep_index_warmup = extractJsonValue(json, "grep_index_warmup"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.tui_keys = extractJsonValue(json, "tui_keys"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.tui_key_timeout_ms = extractJsonValue(json, "tui_key_timeout_ms"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.tui_double_esc_ms = extractJsonValue(json, "tui_double_esc_ms"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.tui_mouse = extractJsonValue(json, "tui_mouse"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.history_file = extractJsonValue(json, "history_file"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.history_size = extractJsonValue(json, "history_size"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.auto_refresh_enabled = extractJsonValue(json, "auto_refresh_enabled"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.git_checkout_dir = extractJsonValue(json, "git_checkout_dir"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.element_parse_timeout_ms = extractJsonValue(json, "element_parse_timeout_ms"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.element_max_file_kb = extractJsonValue(json, "element_max_file_kb"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.element_parse_mode = extractJsonValue(json, "element_parse_mode"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.element_worker_timeout_ms = extractJsonValue(json, "element_worker_timeout_ms"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.element_worker_max_crashes = extractJsonValue(json, "element_worker_max_crashes"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.element_worker_xmx_mb = extractJsonValue(json, "element_worker_xmx_mb"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.element_max_line_bytes = extractJsonValue(json, "element_max_line_bytes"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.refresh_parallel = extractJsonValue(json, "refresh_parallel"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.log_enabled = extractJsonValue(json, "log_enabled"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.log_file = extractJsonValue(json, "log_file"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.log_level = extractJsonValue(json, "log_level"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.log_max_bytes = extractJsonValue(json, "log_max_bytes"); }
            catch (Exception e) { /* key absent -- default already set */ }
            try { config.log_max_files = extractJsonValue(json, "log_max_files"); }
            catch (Exception e) { /* key absent -- default already set */ }
        } catch (Exception e) {
            throw new IOException("Failed to parse JSON configuration: " + e.getMessage(), e);
        }
        warnRemovedKeys(json);
        config.unknownKeys = findUnknownKeys(json);
        if (!config.unknownKeys.isEmpty()) {
            System.err.println("Warning: unknown configuration key(s) ignored: " + String.join(", ", config.unknownKeys));
        }
        return config;
    }

    /** Prefixes of keys of removed features: ignored without being reported as unknown (see {@link #warnRemovedKeys}). */
    static final String[] REMOVED_KEY_PREFIXES = {"question_search_"};

    private static final java.util.regex.Pattern JSON_KEY = java.util.regex.Pattern.compile("\"([^\"\\\\]+)\"\\s*:");

    /** Keys of a JSON text that are neither configuration keys nor legacy keys, in file order, without duplicates. */
    static List<String> findUnknownKeys(String json) {
        List<String> out = new ArrayList<>();
        if (json == null) return out;
        java.util.Set<String> known = new java.util.HashSet<>();
        for (ConfigSpec s : specs()) known.add(s.key);
        java.util.regex.Matcher m = JSON_KEY.matcher(json);
        outer:
        while (m.find()) {
            String k = m.group(1);
            if (known.contains(k) || out.contains(k)) continue;
            for (String pre : REMOVED_KEY_PREFIXES) if (k.startsWith(pre)) continue outer;
            out.add(k);
        }
        return out;
    }

    /** Ticket 3270: the question_search_* keys of the removed search_with_question feature are ignored, with one warning. */
    static void warnRemovedKeys(String json) {
        if (json != null && json.contains("\"question_search_")) {
            System.err.println("Warning: configuration keys question_search_* belong to a removed feature and are ignored (delete them from the configuration file)");
        }
    }

    // The legacy embeddings_dimension/embeddings_schema_dim -> slot1 migration was removed
    // along with the embeddings config block itself: the fields it migrated into no longer
    // exist. Unknown keys in an existing configuration.json are ignored, so older config
    // files still load — the removed keys simply have no effect.
}
