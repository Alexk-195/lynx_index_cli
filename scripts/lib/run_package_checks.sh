# @file_purpose Sourced lib with the package structure check (jar manifest, no test classes, one launcher script) shared by run.sh package and package-local (ticket 3156b)
# @keywords package structure check manifest Main-Class Implementation-Version Enable-Native-Access Build-Revision test classes junit launcher lynx-index.sh
# Sourced, never executed. No set -e/-u here (the caller decides). Functions print their error to stderr and return 1; callers exit.

# Version in the source (LynxIndexCLI.VERSION); empty when not found.
source_version() {
    sed -n 's/.*VERSION = "\([^"]*\)".*/\1/p' "$PROJECT_ROOT/src/lynxindex/LynxIndexCLI.java" | head -n1
}

# check_package_structure <jar> <dist-dir> <version>
# Ticket 2890: the jar manifest must be our own (Main-Class, stamped version, native access) and the jar must not contain test
# classes or JUnit. Ticket 2910: the package has exactly one launcher script. Silent on success.
check_package_structure() {
    local jar="$1" dist_dir="$2" version="$3"
    local manifest
    manifest="$(unzip -p "$jar" META-INF/MANIFEST.MF | tr -d '\r')"
    manifest_value() { printf '%s\n' "$manifest" | sed -n "s/^$1: *//p" | head -n1; }
    [ "$(manifest_value Main-Class)" = "lynxindex.LynxIndexCLI" ] || { echo "Manifest has no Main-Class lynxindex.LynxIndexCLI" >&2; return 1; }
    [ "$(manifest_value Implementation-Version)" = "$version" ] \
        || { echo "Manifest Implementation-Version '$(manifest_value Implementation-Version)' differs from $version" >&2; return 1; }
    [ "$(manifest_value Enable-Native-Access)" = "ALL-UNNAMED" ] || { echo "Manifest lacks Enable-Native-Access: ALL-UNNAMED" >&2; return 1; }
    [ -n "$(manifest_value Build-Revision)" ] && [ -n "$(manifest_value Build-Date)" ] \
        || { echo "Manifest lacks Build-Revision or Build-Date" >&2; return 1; }
    if unzip -Z1 "$jar" | grep -E 'Test[^/]*\.class$|^org/junit|^org/opentest4j'; then
        echo "Jar contains test classes (listed above)" >&2; return 1
    fi

    local f scripts=()
    for f in "$dist_dir"/*.sh; do
        [ -e "$f" ] && scripts+=("dist/$(basename "$f")")
    done
    [ "${#scripts[@]}" -eq 1 ] && [ "${scripts[0]}" = "dist/lynx-index.sh" ] \
        || { echo "dist/ must hold lynx-index.sh as its only .sh, found: ${scripts[*]:-none}" >&2; return 1; }
    return 0
}
