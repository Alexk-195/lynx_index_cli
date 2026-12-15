# lynx_index — Retrieval Eval Set (Doxygen prose, source `doxygen`)

Source project: `doxygen` (Doxygen repo, benchmark copy; prose files only: the manual in `doc/*.dox` `.md` `.txt`, `doc_internal/*.md`, README, BUILD.txt and the doxyparse README).
Format: see `golden_answers.md`. Several acceptable files are listed in one cell as `a`; `b` (any hit counts).
Technical-manual question set (ticket 2694): questions about concepts and configuration ("how do I ...", "what does option X do"), not identifiers.
Authored by sampling prose files and sections (seed `2694`, 64 file/section slots; sampling is documented in `docs/evaluation.md`), reading each section and writing the question an agent would ask plus the keywords it would type; no path hints.
Run it with the harness set name `doxygen_prose` (corpus `doxygen`). It is not part of the regression baseline.

| # | Query | Keywords | Expected path | Note |
|---|-------|----------|---------------|------|
| 1 | Can doxygen be built outside the source tree, and which directory do I pass to cmake? | build cmake build directory out of source Unix Makefiles | `BUILD.txt`; `doc/install.dox` |  |
| 2 | Which mailing lists exist for doxygen users and developers and how do I subscribe? | mailing lists doxygen-users doxygen-develop subscribe | `README.md` |  |
| 3 | How do I make a new release of the doxyparse tool and which packages are built? | doxyparse release debian package tar.gz analizo | `addon/doxyparse/README.md` |  |
| 4 | How do I make doxygen pick up a whole manual folder with all its subdirectories instead of listing every file? | INPUT RECURSIVE manual folder subdirectories | `doc/additional.dox` |  |
| 5 | How does doxygen write several output formats at once, and how can one generator be switched off temporarily? | OutputList OutputGenerator disable enable pushGeneratorState | `doc/arch.dox` |  |
| 6 | How can I see the debug output of the flex lexer while running doxygen? | lexer debugging flex doxygen debug output | `doc/arch.dox` | retried keywords (first: flex debug -d lex LEX_FLAGS stderr) |
| 7 | How do I stop a word that matches a class name from being turned into a link automatically? | autolink class names link percent sign prevent | `doc/autolink.dox` | retried keywords (first: automatic link prevent percent class name word) |
| 8 | How do I hide the values of one particular enum in the output regardless of the global setting? | hideenumvalues SHOW_ENUM_VALUES enum values hide | `doc/commands.dox` |  |
| 9 | How do I document a C++20 concept? | concept command C++20 headerfile documentation | `doc/commands.dox` |  |
| 10 | How do I mark a member as public in a language without protection levels such as C or PHP? | public command protection level publicsection | `doc/commands.dox` |  |
| 11 | How do I add a remarks paragraph to a function comment? | remark remarks paragraph command comment | `doc/commands.dox` |  |
| 12 | What is the command that starts an inline formula without opening the math mode of LaTeX? | inline formula math-mode LaTeX command f( | `doc/commands.dox` |  |
| 13 | How do I define a simple alias that inserts a heading paragraph, and how do I get a newline in the alias value? | ALIASES alias newline custom command | `doc/custcmd.dox` |  |
| 14 | Which options change the overall colour of the HTML output? | HTML_COLORSTYLE_HUE saturation gamma color HTML output | `doc/customize.dox` |  |
| 15 | How do I use the XML output as a basis for my own output format, and which schema files describe it? | GENERATE_XML index.xsd compound.xsd combine.xslt doxmlparser | `doc/customize.dox` |  |
| 16 | What do the colours of the boxes and arrows in the class diagrams mean, and how can I limit the graph size? | class diagram yellow box gray arrow inheritance DOT_GRAPH_MAX_NODES | `doc/diagrams.dox` |  |
| 17 | Where can I put documentation if not directly before the declaration, for instance to document a file? | structural command documentation block file other place | `doc/docblocks.dox` |  |
| 18 | How does doxygen treat Python docstrings with triple quotes, and how do I make special commands work in them? | PYTHON_DOCSTRING docstring comment blocks Python | `doc/docblocks.dox` | retried keywords (first: python docstring triple quotes PYTHON_DOCSTRING special commands) |
| 19 | How do I write doxygen comments in VHDL? | VHDL comment --! brief detailed ports | `doc/docblocks.dox` |  |
| 20 | How do I generate default header, footer and stylesheet files that I can edit? | generate default HTML_HEADER HTML_FOOTER HTML_STYLESHEET -w | `doc/doxygen_usage.dox` | retried keywords (first: doxygen -w html header footer stylesheet) |
| 21 | What does the Mode pane of the Doxywizard wizard let me choose, and what is the default? | Doxywizard wizard mode pane documented entities | `doc/doxywizard_usage.dox` |  |
| 22 | What do the Open recent and Save as items of the Doxywizard file menu do? | Doxywizard file menu open recent save as configuration | `doc/doxywizard_usage.dox` |  |
| 23 | How are emoji represented in the man, perl and XML output? | emoji man perl XML unicode representation | `doc/emojisup.dox` |  |
| 24 | How do I link between the HTML output of two projects with tag files when I only know relative paths? | TAGFILES relative path html output directory tag file external project | `doc/external.dox` |  |
| 25 | After changing the sources, how do I keep the index of the external search engine up to date? | external search doxyindexer update index re-run doxygen | `doc/extsearch.dox` |  |
| 26 | What input format does the indexer of the external search engine expect? | doxyindexer Solr XML index message add doc field | `doc/extsearch.dox` |  |
| 27 | How do I hide a block of code from doxygen with the preprocessor? | DOXYGEN_SHOULD_SKIP_THIS PREDEFINED ENABLE_PREPROCESSING cond endcond | `doc/faq.dox` |  |
| 28 | How do I link between two compressed HTML (CHM) manuals using tag files? | chm compressed HTML tag files TAGFILES MSITStore | `doc/faq.dox` |  |
| 29 | Does doxygen understand Qt signals and slots and link to the Qt documentation? | Qt signals slots links Qt documentation | `doc/features.dox` |  |
| 30 | How do I write a displayed formula block on its own line in a comment? | formula displayed block LaTeX f[ f] | `doc/formulas.dox`; `doc/commands.dox` |  |
| 31 | How do I group related functions and classes together on one separate page? | defgroup ingroup group members topic grouping | `doc/grouping.dox`; `doc/commands.dox` |  |
| 32 | How can I make one page a child page of another page in the manual hierarchy? | subpage page hierarchy subpaging mainpage | `doc/grouping.dox`; `doc/commands.dox` |  |
| 33 | Which HTML tags can I use inside a documentation comment and are their attributes kept in the non-HTML output? | HTML tags commands attributes HREF documentation | `doc/htmlcmds.dox` |  |
| 34 | How can I put an invisible comment inside a doxygen comment block? | HTML comment invisible comment block dashes | `doc/htmlcmds.dox` |  |
| 35 | How do I write a non-breaking space or a copyright sign in a documentation comment? | HTML4 character entities nbsp copy special characters | `doc/htmlcmds.dox` |  |
| 36 | Which files do I have to create or change to add a new language to Doxywizard? | new language Doxywizard translation .ts languageTable config xml | `doc/i18n_guide.md` |  |
| 37 | How do I create the translation source file for a new Doxywizard language? | translation source file copy template language attribute translation tags | `doc/i18n_guide.md` |  |
| 38 | Where can I report enhancement requests for doxygen and find real-life projects that use it? | enhancement requests bug tracker user examples projects | `doc/index.dox` |  |
| 39 | Who added the RTF output generator and VHDL support to doxygen? | acknowledgments thanks RTF output generator VHDL support | `doc/index.dox` |  |
| 40 | Where does make install put the binaries and man pages on Unix and how can I change that? | make install /usr/local/bin man pages Makefile | `doc/install.dox` |  |
| 41 | How do I create numbered lists and check box lists in a doxygen comment? | lists dashes numbered list checkbox nested | `doc/lists.dox` |  |
| 42 | How is the file with the maintainers of the language translations structured? | maintainers translator class language record e-mail resigned | `doc/maintainers.txt` |  |
| 43 | How do I strike through text or show a literal backtick inside a code span in Markdown? | Markdown strikethrough tilde code span backticks | `doc/markdown.dox` |  |
| 44 | How do I get a table of contents at the top of a page and which option does it need for Markdown headers? | table of contents TOC tableofcontents TOC_INCLUDE_HEADINGS | `doc/markdown.dox`; `doc/commands.dox` |  |
| 45 | Which files are written to the output directory when the Perl module output is enabled? | GENERATE_PERLMOD DoxyDocs.pm DoxyModel.pm doxyrules.make | `doc/perlmod.dox` |  |
| 46 | What kinds of nodes make up the tree stored in the doxydocs variable of the Perl module output? | doxydocs tree nodes strings hashes lists Perl module | `doc/perlmod.dox` |  |
| 47 | How can I process the Perl module documentation tree without knowing what each node means? | DoxyModel.pm data structure documentation tree doxylatex.pl | `doc/perlmod.dox` |  |
| 48 | How do I make doxygen expand only selected macros such as COM interface boilerplate? | MACRO_EXPANSION EXPAND_ONLY_PREDEF PREDEFINED macro expand interface | `doc/preprocessing.dox` |  |
| 49 | What does the := operator in the PREDEFINED option do? | PREDEFINED := macro substitution operator expand | `doc/preprocessing.dox` |  |
| 50 | How do I document a requirement and link a function to the requirement it implements? | requirement satisfies command traceability requirement ID | `doc/requirements.dox` |  |
| 51 | How do I enable the built-in search box that needs no server and what are its limits? | SEARCHENGINE SERVER_BASED_SEARCH client side search JavaScript | `doc/searching.dox` |  |
| 52 | How can I generate Qt compressed help files for Qt Assistant? | GENERATE_QHP QHP_NAMESPACE qch Qt Assistant compressed help | `doc/searching.dox` |  |
| 53 | How do I view the generated man pages and which information is lost in them? | man pages MANPATH class diagrams formulas lost | `doc/starting.dox` |  |
| 54 | How can I write a complex table with row spans and a nested table? | HTML table rowspan colspan nested table caption | `doc/tables.dox` |  |
| 55 | What is the best way to report a bug and what information should the report contain? | report bug issue tracker version operating system | `doc/trouble.dox` |  |
| 56 | Which XML tag marks the brief description in C# comments and how is it treated inside a details block? | XML tag summary brief description C# DETAILS | `doc/xmlcmds.dox` |  |
| 57 | Which XML tag copies the documentation of a base class member into an overriding member? | inheritdoc XML tag base class member reimplements | `doc/xmlcmds.dox` |  |
| 58 | Which special commands were introduced in doxygen 1.8.18? | special commands introduced new in 1.8.18 version history | `doc_internal/commands_history.md` |  |
| 59 | Which internal command replaces the code command for Markdown fenced code blocks? | internal command fenced code blocks icode code markdown | `doc_internal/commands_internal.md` |  |
| 60 | Which source languages have a parser according to the doxygen internals overview? | parsers languages Python Fortran VHDL tag files internals | `doc_internal/doxygen.md` |  |
| 61 | How does the doxygen source access configuration options and where are the options defined? | Config_getString config.xml configgen.py configoptions option types | `doc_internal/doxygen.md` |  |
| 62 | On what date was doxygen 1.9.6 released? | release overview dates 1.9.6 | `doc_internal/releases.md` | retried keywords (first: release date 1.9.6 doxygen releases) |
| 63 | Which configuration settings already existed in doxygen 1.0.0? | configuration settings introduced version 1.0.0 history | `doc_internal/tags_history.md` |  |
| 64 | Since which doxygen version can a configuration file include another file with the INCLUDE_PATH directive? | INCLUDE INCLUDE_PATH directive configuration introduced version | `doc_internal/tags_history.md` |  |
