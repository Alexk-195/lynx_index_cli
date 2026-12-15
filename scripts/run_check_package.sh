#!/bin/bash
# @file_purpose run.sh check-package command: checks that tarball and jar contain the licence files, LICENSE is the BSL text and the generated command_help texts are in the jar (ticket 3156)
# @keywords run.sh check-package licence LICENSE THIRD_PARTY_NOTICES third-party tree-sitter command_help tarball jar tar unzip dispatcher
# Not meant to be called directly: ./run.sh check-package [tarball [jar]]; run.sh package calls it at the end. No set -e/-u.

source "$(dirname "${BASH_SOURCE[0]}")/lib/run_env.sh"
source "$(dirname "${BASH_SOURCE[0]}")/lib/run_licences.sh"

# Ticket 2900: package check. Lists the tarball (tar -tzf) and the jar (unzip -Z1) and fails with a clear message when a required
# licence file is missing or when LICENSE is not our Business Source License text. The required files come from THIRD_PARTY_FILES and
# tree_sitter_license_names (lib/run_licences.sh). Run alone against an existing package with './run.sh check-package'.
check_package_licences() {
    local tarball="${1:-$PROJECT_ROOT/dist/lynx-index-dist.tar.gz}" jar="${2:-$PROJECT_ROOT/dist/lynx-index.jar}"
    local tar_list jar_list missing=() name tp_entry help_src
    tar_list="$(tar -tzf "$tarball")" || { echo -e "${RED}Package check: cannot list $tarball${NC}"; exit 1; }
    jar_list="$(unzip -Z1 "$jar")" || { echo -e "${RED}Package check: cannot list $jar${NC}"; exit 1; }
    _need() { # _need <listing> <label> <entry>
        grep -Fxq -- "$3" <<< "$1" || missing+=("$2: $3")
    }
    # _same <tar|jar> <entry in the archive> <source file>: the entry must be byte-equal to its (non-empty) source in the repository
    _same() {
        local kind="$1" entry="$2" src="$3"
        if [ ! -s "$src" ]; then missing+=("source file missing or empty: $src"); return; fi
        if [ "$kind" = tar ]; then
            tar -xzOf "$tarball" "$entry" 2>/dev/null | cmp -s - "$src" || missing+=("tarball: $entry differs from $src (or is missing or empty)")
        else
            unzip -p "$jar" "$entry" 2>/dev/null | cmp -s - "$src" || missing+=("jar: $entry differs from $src (or is missing or empty)")
        fi
    }
    # Ticket 3160: every generated command help text is in the jar (classpath resource command_help/<command>.txt), byte-equal to the source
    for help_src in "$SRC_DIR"/resources/command_help/*.txt; do
        [ -f "$help_src" ] && _same jar "command_help/$(basename "$help_src")" "$help_src"
    done
    _need "$tar_list" tarball "dist/LICENSE"
    _need "$tar_list" tarball "dist/THIRD_PARTY_NOTICES.md"
    _need "$jar_list" jar "META-INF/LICENSE"
    _need "$jar_list" jar "META-INF/THIRD_PARTY_NOTICES.md"
    # LICENSE must be the Business Source License of this repository (first line and byte-equal content), in the tarball and in the jar
    local first
    first="$(head -n1 "$PROJECT_ROOT/LICENSE")"
    [ "$first" = "Business Source License 1.1" ] || missing+=("repository LICENSE does not start with 'Business Source License 1.1'")
    _same tar dist/LICENSE "$PROJECT_ROOT/LICENSE"
    _same jar META-INF/LICENSE "$PROJECT_ROOT/LICENSE"
    _same tar dist/THIRD_PARTY_NOTICES.md "$PROJECT_ROOT/THIRD_PARTY_NOTICES.md"
    _same jar META-INF/THIRD_PARTY_NOTICES.md "$PROJECT_ROOT/THIRD_PARTY_NOTICES.md"
    for tp_entry in "${THIRD_PARTY_FILES[@]}"; do
        name="${tp_entry%%|*}"
        _need "$tar_list" tarball "dist/third-party/$name"
        _need "$jar_list" jar "META-INF/third-party/$name"
        _same tar "dist/third-party/$name" "$EXTERNAL_DIR/${tp_entry#*|}"
        _same jar "META-INF/third-party/$name" "$EXTERNAL_DIR/${tp_entry#*|}"
    done
    while IFS= read -r name; do
        _need "$tar_list" tarball "dist/external/tree-sitter/licenses/$name"
        _need "$jar_list" jar "META-INF/third-party/tree-sitter/$name"
        _same tar "dist/external/tree-sitter/licenses/$name" "$EXTERNAL_DIR/tree-sitter/licenses/$name"
        _same jar "META-INF/third-party/tree-sitter/$name" "$EXTERNAL_DIR/tree-sitter/licenses/$name"
    done < <(tree_sitter_license_names)
    if [ ${#missing[@]} -gt 0 ]; then
        echo -e "${RED}Package check FAILED: ${#missing[@]} problem(s):${NC}"
        printf '  %s\n' "${missing[@]}"
        echo -e "${RED}Fix the file or the list in scripts/lib/third_party_files.txt, then run ./run.sh package again.${NC}"
        exit 1
    fi
    echo -e "${GREEN}Package check passed: LICENSE, THIRD_PARTY_NOTICES.md, ${#THIRD_PARTY_FILES[@]} third-party files and the Tree-sitter licences are in tarball and jar.${NC}"
}

check_package_licences "$@"
