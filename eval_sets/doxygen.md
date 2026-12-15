# lynx_index — Retrieval Eval Set (Doxygen, source `doxygen`)

Source project: `doxygen` (Doxygen repo: C++ sources plus the manual in `doc/*.dox` and `doc_internal/*.md`).
Format: see `golden_answers.md`. Several acceptable files are listed in one cell as `a`; `b` (any hit counts).
Authored by sampling real files (see docs/evaluation.md), reading them, and writing the question an agent would ask
plus the keywords it would type; no path hints.

Pairs 27-50 were added in ticket 2691 (seed `2691`, strata `src` code 12, manual and doc texts 12; sampling is documented in `docs/evaluation.md`).

| # | Query | Keywords | Expected path | Note |
|---|-------|----------|---------------|------|
| 1 | Class that groups all source files sharing the same base name | FileName FileDef base name files | `src/filename.h` | FileName / FileNameLinkedMap |
| 2 | Generator for the Eclipse help plugin table of contents | EclipseHelp toc plugin | `src/eclipsehelp.h` | |
| 3 | VHDL language outline parser with state-based lexical scanning | VHDLOutlineParser VhdlSection parseInput | `src/vhdljjparser.h` | |
| 4 | Graph node class used when generating dot diagrams for classes | DotNode dot graph node ClassDef | `src/dotnode.h` | |
| 5 | Header with the basic enums and types used across doxygen | types.h enum basic types | `src/types.h` | |
| 6 | Singleton that manages dot invocations and patches files for embedding image maps | DotManager singleton dot invocation image map | `src/dot.h` | |
| 7 | Interface every language parser implements to collect entries from source files | OutlineParserInterface parseInput Entry | `src/parserintf.h` | |
| 8 | Code generator that throws away everything it is given | DevNullCodeGenerator OutputCodeIntf | `src/devnullgen.h` | |
| 9 | Writer for the Qt Help Project file with table of contents and keywords | Qhp qhp toc keywords | `src/qhp.cpp` | |
| 10 | Expression parser that evaluates ENABLED_SECTIONS conditions with and/or/not | CondParser ENABLED_SECTIONS expression | `src/condparser.cpp` | |
| 11 | Implementation of the QCString string class helpers such as case conversion and trimming | QCString toLowerChar string | `src/qcstring.cpp` | |
| 12 | Where is the translator for the selected output language created? | setTranslator OUTPUT_LANGUAGE theTranslator | `src/language.cpp` | |
| 13 | In which doxygen version was each special command introduced? | commands history introduced version | `doc_internal/commands_history.md` | |
| 14 | Manual page about inheritance diagrams and graphs generated with dot | diagrams graphs inheritance dot HAVE_DOT | `doc/diagrams.dox` | |
| 15 | Manual page explaining emoji support and the :smile: style names | emoji support unicode | `doc/emojisup.dox` | |
| 16 | Overview of the internal special commands and when they were added | internal commands history ialias | `doc_internal/commands_internal.md` | |
| 17 | How to use the Doxywizard GUI to configure and run doxygen | Doxywizard GUI usage wizard expert | `doc/doxywizard_usage.dox` | |
| 18 | How the C preprocessor is applied to input files, macro expansion and predefined macros | preprocessing MACRO_EXPANSION PREDEFINED | `doc/preprocessing.dox` | |
| 19 | Manual page listing the output formats doxygen can generate | output formats HTML LaTeX RTF man XML | `doc/output.dox` | |
| 20 | How to customize the HTML output with a layout file and custom header and footer | customize layout header footer stylesheet | `doc/customize.dox` | |
| 21 | Table of doxygen release numbers and release dates | releases release dates | `doc_internal/releases.md` | |
| 22 | In which version was each configuration option introduced or deprecated | configuration settings history tags | `doc_internal/tags_history.md` | |
| 23 | How do I build doxygen from source with cmake in a separate build directory? | build cmake build directory Unix Makefiles | `doc/install.dox`; `BUILD.txt` | two files legitimately describe the cmake build |
| 24 | How to put tables in documentation using Markdown or HTML syntax | tables markdown html table caption | `doc/tables.dox`; `doc/markdown.dox` | tables page and Markdown support page both cover tables |
| 25 | How to include LaTeX formulas in the output, with MathJax as alternative | formulas LaTeX MathJax USE_MATHJAX | `doc/formulas.dox` | |
| 26 | How to link to external documentation using tag files | external documentation tag files TAGFILES | `doc/external.dox` | |
| 27 | Building the directory dependency graph with orphaned, truncated and incomplete cluster properties | DotDirDeps DotDirProperty isOrphaned isTruncated | `src/dotdirdeps.cpp` | |
| 28 | Class that stores a LaTeX formula text with its width, height and cached state | Formula FormulaManager isCached setCached | `src/formula.h` | |
| 29 | Table of built-in STL class stubs with template parameters and base classes for BUILTIN_STL_SUPPORT | STLInfo g_stlinfo BUILTIN_STL_SUPPORT className | `src/stlsupport.cpp` | |
| 30 | Patching generated dot files to insert image maps and SVG figures | DotFilePatcher addMap addSVGConversion convertMapFile | `src/dotfilepatcher.h` | |
| 31 | Code generator class that writes source code listings to RTF output | RTFCodeGenerator codify writeCodeLink OutputCodeIntf | `src/rtfgen.h` | |
| 32 | How a namespace definition is stored with its members and classes, and its display name with language specific separators | NamespaceDefImpl makeDisplayName isAnonymous localName | `src/namespacedef.cpp` | |
| 33 | Mapping of documentation command names such as copydoc and dontinclude to command types | g_cmdMap CommandType CMD_COPYDOC CMD_STARTCODE | `src/cmdmapper.cpp` | |
| 34 | Enum of document icons used in the HTML Help contents tree | HtmlHelp ImageNumber BOOK_CLOSED HHC | `src/htmlhelp.h` | |
| 35 | Vector wrapper for lists of members with sorting and comparison of members | MemberVector MemberList genericCompareMembers | `src/memberlist.h` | |
| 36 | Warning about unbalanced grouping commands at the end of a file when handling member groups | DocGroup enterFile leaveFile m_autoGroupStack unbalanced grouping | `src/docgroup.cpp` | |
| 37 | Warning and error message formatting with WARN_FORMAT, suppression of duplicate warnings and warnings as errors | format_warn g_warnFormat WARN_AS_ERROR checkWarnMessage | `src/message.cpp` | |
| 38 | Recoding index entries for the CHM file with the encoding set in the configuration using iconv | HtmlHelpRecoder CHM_INDEX_ENCODING iconv recode | `src/htmlhelp.cpp` | |
| 39 | Which XML tags from C# comments does doxygen support | XML commands C# ECMA-334 summary | `doc/xmlcmds.dox` | |
| 40 | What is doxygen, which languages and output formats does it support and where are the mailing lists | doxygen README annotated sources Mailing Lists | `README.md` | |
| 41 | Main page of the doxygen manual with the table of contents of the user manual | mainpage MAINPAGE_TITLE doxygen manual logo_on | `doc/index.dox` | |
| 42 | Which HTML tags and character entities can be used in documentation comments | HTML commands htmltagcmds HTML4 character entities | `doc/htmlcmds.dox` | |
| 43 | List of the features of doxygen | features doxygen overhead Markdown cross-referenced | `doc/features.dox` | |
| 44 | Step by step guide to create a configuration file, run doxygen and document the sources | doxygen Doxyfile configuration file step2 | `doc/starting.dox` | |
| 45 | How do I make doxygen ignore a code fragment or exclude all test directories | DOXYGEN_SHOULD_SKIP_THIS EXCLUDE_PATTERNS faq ignore code | `doc/faq.dox` | |
| 46 | High level overview of the doxygen internals for developers, including the configuration macros | internals Config_getString configgen.py main developers | `doc_internal/doxygen.md` | |
| 47 | How to add a new language translation for Doxywizard with Qt Linguist | Doxywizard i18n translation .ts .qm Linguist | `doc/i18n_guide.md` | |
| 48 | How to create custom pages and a side panel tree view for additional documentation | custom pages additional documentation treeview | `doc/additional.dox` | |
| 49 | Who maintains the doxygen translation of a given language | maintainers Translator language email maintainer | `doc/maintainers.txt` | |
| 50 | Perl module output format of doxygen and the Perl Module based LaTeX generator | GENERATE_PERLMOD perlmod Perl Module output LaTeX | `doc/perlmod.dox` | |
