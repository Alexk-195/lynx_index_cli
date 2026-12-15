#!/bin/bash
# @file_purpose run.sh javadoc command: generates Javadoc HTML into build/javadoc/ (package-info from .folder_purpose, @file_purpose injected as class comment) (ticket 3157)
# @keywords run.sh javadoc package-info folder_purpose file_purpose awk HTML build dispatcher
# Not meant to be called directly: ./run.sh javadoc. No set -e/-u.

source "$(dirname "${BASH_SOURCE[0]}")/lib/run_env.sh"

generate_javadoc() {
    echo -e "${GREEN}Generating Javadoc...${NC}"
    JAVADOC_DIR="$BUILD_DIR/javadoc"
    mkdir -p "$JAVADOC_DIR"

    # Generate package-info.java from .folder_purpose for named packages
    local package_info_files=()
    local package_dirs=(
        "$SRC_DIR/lynxindex:lynxindex"
        "$SRC_DIR/lynxindex/commands:lynxindex.commands"
        "$SRC_DIR/lynxindex/wordembed:lynxindex.wordembed"
    )
    for entry in "${package_dirs[@]}"; do
        local dir="${entry%%:*}"
        local pkg="${entry##*:}"
        local fp="$dir/.folder_purpose"
        local pi="$dir/package-info.java"
        if [ -f "$fp" ]; then
            {
                echo "/**"
                sed 's/^/ * /' "$fp"
                echo " */"
                echo "package $pkg;"
            } > "$pi"
            package_info_files+=("$pi")
        fi
    done

    # Copy source files to a temp dir, injecting a Javadoc comment from
    # the file purpose line into each file that doesn't already have one before its
    # public type declaration.
    local tmp_src
    tmp_src=$(mktemp -d)
    local javadoc_java_files=()
    while IFS= read -r f; do
        local rel="${f#$SRC_DIR/}"
        local dest="$tmp_src/$rel"
        mkdir -p "$(dirname "$dest")"
        awk '
            BEGIN { desc = ""; injected = 0; has_javadoc = 0 }
            /^\/\/ [@]file_purpose / {
                line = $0; sub(/^\/\/ [@]file_purpose /, "", line)
                gsub(/&/, "\\&amp;",  line)
                gsub(/</, "\\&lt;",  line)
                gsub(/>/, "\\&gt;",  line)
                desc = line
                print; next
            }
            /^\/\*\*/ { has_javadoc = 1 }
            !injected && desc != "" && !has_javadoc && /^public / {
                print "/** " desc " */"
                injected = 1
            }
            !injected && /^public / { injected = 1 }
            { print }
        ' "$f" > "$dest"
        javadoc_java_files+=("$dest")
    done < <(find "$SRC_DIR" -name "*.java" ! -path "*/test/*")

    javadoc -cp "$CLASSPATH" -d "$JAVADOC_DIR" -quiet -Xdoclint:none \
        "${javadoc_java_files[@]}"
    local status=$?

    rm -rf "$tmp_src"
    for pi in "${package_info_files[@]}"; do
        rm -f "$pi"
    done

    if [ $status -eq 0 ]; then
        echo -e "${GREEN}Javadoc written to $JAVADOC_DIR${NC}"
    else
        echo -e "${RED}Javadoc generation failed.${NC}"
        exit 1
    fi
}

generate_javadoc
