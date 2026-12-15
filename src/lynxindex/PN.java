// @file_purpose Generated public command names: constant = internal entity name, value = public (visible) name; use PN.read_file_lines instead of a string literal.
// @keywords PN public name command tool name constant internal entity name public_name
// Generated from commands/groups/*.def and commands/public_names.jtl. Generated, do not edit: change public_name(...) in the def and regenerate with: ./run.sh generate
package lynxindex;

/**
 * Public (visible) command names, keyed by the INTERNAL entity name (the {@code command(...)} name in
 * {@code commands/groups/*.def}). Compile-time constants: {@code "Use " + PN.read_file_lines + "(uid=...)"} is folded
 * into one literal. A rename changes only the value (the def), never the identifier.
 */
public final class PN {

    private PN() {}

    public static final String add_git_repo = "source_add_git";
    public static final String add_source = "source_add";
    public static final String auto_refresh_add = "auto_refresh_add";
    public static final String auto_refresh_list = "auto_refresh_list";
    public static final String auto_refresh_remove = "auto_refresh_remove";
    public static final String auto_refresh_set = "auto_refresh_set";
    public static final String auto_refresh_trigger = "auto_refresh_trigger";
    public static final String change_source = "source_set";
    public static final String compact = "index_compact";
    public static final String count = "search_count";
    public static final String db_query = "db_query";
    public static final String duplicates = "read_duplicates";
    public static final String eval = "eval";
    public static final String find_element = "search_by_element";
    public static final String find_files = "search_by_filename";
    public static final String grep = "search_regex";
    public static final String grep_index = "index_regex";
    public static final String help = "help";
    public static final String index_file = "index_file";
    public static final String index_remove = "index_remove";
    public static final String init = "index_init";
    public static final String list_folder = "list_folder";
    public static final String list_sources = "source_list";
    public static final String outline = "read_outline";
    public static final String read_element = "read_element";
    public static final String read_file_lines = "read_file_lines";
    public static final String recent = "search_recent";
    public static final String refresh = "refresh";
    public static final String refresh_all = "refresh_all";
    public static final String reindex = "index_push";
    public static final String remove_source = "source_remove";
    public static final String report_add = "report_add";
    public static final String report_delete = "report_remove";
    public static final String report_examples = "report_add_examples";
    public static final String report_list = "report_list";
    public static final String report_run = "report_run";
    public static final String search = "search";
    public static final String set_mode = "set_mode";
    public static final String status = "status";
    public static final String verify = "index_verify";
    public static final String version = "version";
    public static final String write_config = "write_config";
}
