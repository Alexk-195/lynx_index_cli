#!/bin/bash
# @file_purpose run.sh package command: builds dist/ (fat jar with licences, launcher files, Tree-sitter libraries) and the tarball, then runs the licence check and the structure check (tickets 3156, 3156b)
# @keywords run.sh package dist fat jar tarball licences manifest command_help copy_resources skill reports tree-sitter check-package dispatcher
# Not meant to be called directly: ./run.sh package. No set -e/-u.

source "$(dirname "${BASH_SOURCE[0]}")/lib/run_env.sh"
source "$(dirname "${BASH_SOURCE[0]}")/lib/run_licences.sh"
source "$(dirname "${BASH_SOURCE[0]}")/lib/run_compile.sh"
source "$(dirname "${BASH_SOURCE[0]}")/lib/run_package_checks.sh"

package_project() {
    local dist="$PROJECT_ROOT/dist"
    echo -e "${GREEN}Packaging Lynx Index into $dist ...${NC}"

    # Build first
    build_project

    # Prepare dist dir
    rm -rf "$dist"
    mkdir -p "$dist"

    # Merge all runtime JARs + compiled classes into a fat JAR
    local tmp_jar
    tmp_jar=$(mktemp -d)
    IFS=: read -ra _runtime_jars <<< "$SQLITE_JAR:$JACKSON_CP:$JLINE_JAR"
    for jar in "${_runtime_jars[@]}"; do
        (cd "$tmp_jar" && jar xf "$jar")
        # Keep the library's own manifest as third-party/<lib>-MANIFEST.MF; the jar gets one manifest of its own (2890).
        if [ -f "$tmp_jar/META-INF/MANIFEST.MF" ]; then
            mkdir -p "$tmp_jar/META-INF/third-party"
            mv "$tmp_jar/META-INF/MANIFEST.MF" "$tmp_jar/META-INF/third-party/$(basename "$jar" .jar)-MANIFEST.MF"
        fi
    done
    # Production classes only (ticket 2890): build/ also holds the default-package test classes compiled by
    # run.sh test, so compile the non-test sources into the jar tree instead of copying build/.
    local prod_java
    prod_java=$(find "$SRC_DIR" -name "*.java" ! -path "*/test/*")
    # Separate output dir: the extracted libraries still carry module-info.class, which would make javac treat $tmp_jar as a module.
    local prod_out
    prod_out=$(mktemp -d)
    javac $JAVAC_FLAGS -cp "$RUN_CLASSPATH" -d "$prod_out" $prod_java || { echo -e "${RED}Packaging compile failed.${NC}"; exit 1; }
    cp -r "$prod_out"/. "$tmp_jar/"
    rm -rf "$prod_out"
    # Generated runtime resources (commands.def) live next to the classes in build/.
    if [ -d "$BUILD_DIR/generated" ]; then
        cp -r "$BUILD_DIR/generated" "$tmp_jar/generated"
    fi
    # Bundle schema.sql as classpath resource
    mkdir -p "$tmp_jar/sql"
    cp "$SRC_DIR/sql/schema.sql" "$tmp_jar/sql/schema.sql"
    # Generated command help texts (ticket 3160): classpath folder command_help/, read by Command.getExtendedHelp
    copy_resources "$tmp_jar"
    # Bundle the lynx-search agent skill (single source: skills/lynx-search/SKILL.md) as classpath resource, served by help --skill true; it is not copied to dist/
    mkdir -p "$tmp_jar/skills/lynx-search"
    # The front-matter version is stamped from LynxIndexCLI.VERSION so the served skill always names the build it ships with.
    local skill_version
    skill_version="$(sed -n 's/.*VERSION = "\([^"]*\)".*/\1/p' "$SRC_DIR/lynxindex/LynxIndexCLI.java" | head -n1)"
    sed "s/^version: .*/version: $skill_version/" "$PROJECT_ROOT/skills/lynx-search/SKILL.md" > "$tmp_jar/skills/lynx-search/SKILL.md"
    # Bundle the report-writing guide (single source: docs/reports.md), served by help --reports true
    mkdir -p "$tmp_jar/docs"
    cp "$PROJECT_ROOT/docs/reports.md" "$tmp_jar/docs/reports.md"
    # Bundle the help topics (single source: docs/help_topics.md), served by help --topic <name>
    cp "$PROJECT_ROOT/docs/help_topics.md" "$tmp_jar/docs/help_topics.md"
    # Remove module-info and signature files that cause trouble in fat JARs
    find "$tmp_jar" -name "module-info.class" -delete
    rm -rf "$tmp_jar/META-INF/versions"
    find "$tmp_jar/META-INF" -name "*.SF" -o -name "*.RSA" -o -name "*.DSA" 2>/dev/null | xargs rm -f

    # Licences (ticket 2900). The merge left the META-INF/LICENSE and NOTICE of whichever Jackson jar was extracted last; remove them
    # and write our own after the merge so that no third-party jar can overwrite it. Every third-party licence and notice text goes
    # to META-INF/third-party/ (same file names as in dist/third-party/), the Tree-sitter licences to META-INF/third-party/tree-sitter/.
    rm -f "$tmp_jar/META-INF/LICENSE" "$tmp_jar/META-INF/NOTICE"
    mkdir -p "$tmp_jar/META-INF/third-party/tree-sitter"
    local tp_entry
    for tp_entry in "${THIRD_PARTY_FILES[@]}"; do
        cp "$EXTERNAL_DIR/${tp_entry#*|}" "$tmp_jar/META-INF/third-party/${tp_entry%%|*}" \
            || { echo -e "${RED}Missing licence file ${tp_entry#*|} (see scripts/lib/third_party_files.txt)${NC}"; exit 1; }
    done
    local ts_lic
    while IFS= read -r ts_lic; do
        cp "$EXTERNAL_DIR/tree-sitter/licenses/$ts_lic" "$tmp_jar/META-INF/third-party/tree-sitter/$ts_lic" \
            || { echo -e "${RED}Missing Tree-sitter licence file $ts_lic${NC}"; exit 1; }
    done < <(tree_sitter_license_names)
    cp "$PROJECT_ROOT/LICENSE" "$tmp_jar/META-INF/LICENSE"
    cp "$PROJECT_ROOT/THIRD_PARTY_NOTICES.md" "$tmp_jar/META-INF/THIRD_PARTY_NOTICES.md"

    # Own manifest (ticket 2890): template src/META-INF/MANIFEST.MF with the stamped version (single source:
    # LynxIndexCLI.VERSION), git revision (+ -dirty) and UTC build date. Main-Class is in the template, so no --main-class.
    local build_rev build_date manifest_file
    if build_rev="$(git -C "$PROJECT_ROOT" rev-parse --short HEAD 2>/dev/null)" && [ -n "$build_rev" ]; then
        [ -n "$(git -C "$PROJECT_ROOT" status --porcelain --untracked-files=no 2>/dev/null)" ] && build_rev="$build_rev-dirty"
    else
        build_rev="unknown"
    fi
    build_date="$(date -u +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || echo unknown)"
    manifest_file="$(mktemp)"
    sed -e "s/@VERSION@/$skill_version/" -e "s/@REVISION@/$build_rev/" -e "s/@DATE@/$build_date/" \
        "$SRC_DIR/META-INF/MANIFEST.MF" > "$manifest_file"
    jar --create \
        --file="$dist/lynx-index.jar" \
        --manifest="$manifest_file" \
        -C "$tmp_jar" .
    rm -f "$manifest_file"
    rm -rf "$tmp_jar"
    # Licences next to the jar (ticket 2900): LICENSE (BSL), THIRD_PARTY_NOTICES.md, third-party/*, external/tree-sitter/licenses/*
    cp "$PROJECT_ROOT/LICENSE" "$dist/LICENSE" || { echo -e "${RED}Cannot copy LICENSE${NC}"; exit 1; }
    cp "$PROJECT_ROOT/THIRD_PARTY_NOTICES.md" "$dist/THIRD_PARTY_NOTICES.md" || { echo -e "${RED}Cannot copy THIRD_PARTY_NOTICES.md${NC}"; exit 1; }
    mkdir -p "$dist/third-party" "$dist/external/tree-sitter/licenses"
    for tp_entry in "${THIRD_PARTY_FILES[@]}"; do
        cp "$EXTERNAL_DIR/${tp_entry#*|}" "$dist/third-party/${tp_entry%%|*}" || { echo -e "${RED}Cannot copy ${tp_entry#*|}${NC}"; exit 1; }
    done
    while IFS= read -r ts_lic; do
        cp "$EXTERNAL_DIR/tree-sitter/licenses/$ts_lic" "$dist/external/tree-sitter/licenses/$ts_lic" || { echo -e "${RED}Cannot copy $ts_lic${NC}"; exit 1; }
    done < <(tree_sitter_license_names)

    # Copy files from dist_files
    if compgen -G "$PROJECT_ROOT/dist_files/*" > /dev/null 2>&1; then
        cp "$PROJECT_ROOT/dist_files/"* "$dist"
    fi

    # Bundle the optional data/ tree when present, preserving layout so relative paths
    # resolve when the package is run from the dist/ directory. Nothing in the current
    # codebase requires it — it exists so auxiliary data files can ship alongside the jar
    # without changing the packaging step. Absence is a notice, not an error.
    if [ -d "$PROJECT_ROOT/data" ]; then
        (cd "$PROJECT_ROOT" && find data -type f -print0 \
            | while IFS= read -r -d '' f; do
                mkdir -p "$dist/$(dirname "$f")"
                cp "$f" "$dist/$f"
              done)
        echo -e "${GREEN}Bundled data/ tree ($(find "$PROJECT_ROOT/data" -type f | wc -l) file(s)).${NC}"
    fi

    # Tree-sitter libraries for the build platform, same relative layout as in the repo
    # (launchers pass dist/external/tree-sitter/<os>-<arch> as -Dlynx.treesitter.dir).
    if [ -d "$EXTERNAL_DIR/tree-sitter/$TS_PLATFORM" ]; then
        mkdir -p "$dist/external/tree-sitter"
        cp -r "$EXTERNAL_DIR/tree-sitter/$TS_PLATFORM" "$dist/external/tree-sitter/"
        cp "$EXTERNAL_DIR/tree-sitter/PINS.txt" "$dist/external/tree-sitter/"
    else
        echo -e "${YELLOW}No Tree-sitter libraries for $TS_PLATFORM; element indexing will be disabled in the package.${NC}"
    fi

    # INSTALL.md and the single launcher lynx-index.sh are static files in dist_files/ and were copied above (ticket 2910).

    # Create tarball
    # The tarball is written into dist/ (not the repository root) and does not contain itself.
    local tarball="$dist/lynx-index-dist.tar.gz"
    echo -e "${GREEN}Contents of $dist/:${NC}"
    ls -lah "$dist/"
    tar -czf "$tarball" -C "$PROJECT_ROOT" --exclude="dist/lynx-index-dist.tar.gz" dist/
    echo -e "${GREEN}Deployment package created: $tarball${NC}"
    echo -e "${GREEN}Extract with: tar -xzf $tarball${NC}"
    echo -e "${GREEN}Read INSTALL.md from the extracted dist/ directory${NC}"

    # Fails the package step when a licence file is missing (ticket 2900)
    "$PROJECT_ROOT/scripts/run_check_package.sh" "$tarball" "$dist/lynx-index.jar" || exit 1
    # Structure check (manifest, no test classes, one launcher; owner decision 8b of ticket 3150): also fails the package step
    check_package_structure "$dist/lynx-index.jar" "$dist" "$(source_version)" || exit 1
}

package_project
