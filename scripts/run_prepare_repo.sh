#!/bin/bash
# @file_purpose run.sh prepare-repo command: verifies that all vendored jars, licence files and the JTL tool are present, clones JTL if missing (ticket 3157)
# @keywords run.sh prepare-repo jar licence JTL clone external dependencies check dispatcher
# Not meant to be called directly: ./run.sh prepare-repo. No set -e/-u.

source "$(dirname "${BASH_SOURCE[0]}")/lib/run_env.sh"
source "$(dirname "${BASH_SOURCE[0]}")/lib/run_licences.sh"

prepare_repo() {
    echo -e "${GREEN}Preparing repository for build...${NC}"
    local ok=true

    if [ ! -f "$SQLITE_JAR" ]; then
        echo -e "${RED}Missing: $SQLITE_JAR${NC}"; ok=false
    fi
    if [ ! -f "$JUNIT_JAR" ]; then
        echo -e "${RED}Missing: $JUNIT_JAR${NC}"; ok=false
    fi
    if [ ! -f "$JLINE_JAR" ]; then
        echo -e "${RED}Missing: $JLINE_JAR${NC}"; ok=false
    fi
    IFS=: read -ra _jars <<< "$JACKSON_CP"
    for jar in "${_jars[@]}"; do
        if [ ! -f "$jar" ]; then
            echo -e "${RED}Missing: $jar${NC}"; ok=false
        fi
    done
    # Ticket 2900: licence texts, VERSIONS.txt of every vendored library and the repository licence
    local lic
    for lic in LICENSE THIRD_PARTY_NOTICES.md \
               external/jline/VERSIONS.txt external/sqlite-jdbc/VERSIONS.txt external/jackson/VERSIONS.txt \
               external/junit-platform/VERSIONS.txt external/junit-platform/LICENSE.txt; do
        if [ ! -f "$PROJECT_ROOT/$lic" ]; then
            echo -e "${RED}Missing: $PROJECT_ROOT/$lic${NC}"; ok=false
        fi
    done
    local tp_entry
    for tp_entry in "${THIRD_PARTY_FILES[@]}"; do
        if [ ! -f "$EXTERNAL_DIR/${tp_entry#*|}" ]; then
            echo -e "${RED}Missing: $EXTERNAL_DIR/${tp_entry#*|}${NC}"; ok=false
        fi
    done
    while IFS= read -r lic; do
        if [ ! -f "$EXTERNAL_DIR/tree-sitter/licenses/$lic" ]; then
            echo -e "${RED}Missing: $EXTERNAL_DIR/tree-sitter/licenses/$lic${NC}"; ok=false
        fi
    done < <(tree_sitter_license_names)
    if [ -f "$EXTERNAL_DIR/jtl/build/jtl.sh" ]; then
        echo -e "${GREEN}JTL tool present.${NC}"
    else
        echo -e "${YELLOW}JTL not found; cloning at the commit pinned in external/jtl.pin ...${NC}"
        "$(dirname "${BASH_SOURCE[0]}")/jtl_checkout.sh" "$EXTERNAL_DIR/jtl" || ok=false
    fi
    [ -d "$EXTERNAL_DIR/jtl/.git" ] && "$(dirname "${BASH_SOURCE[0]}")/jtl_checkout.sh" "$EXTERNAL_DIR/jtl" >/dev/null

    if $ok; then
        echo -e "${GREEN}Repository ready. Run './run.sh build' to compile.${NC}"
    else
        echo -e "${RED}Some dependencies are missing — see above.${NC}"
        exit 1
    fi
}

prepare_repo
