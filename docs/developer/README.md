# lynx_index developer manual

**What you learn here:** which chapter of this handbook answers which question, and where the other project documents live.
The handbook replaces the long [CONTRIBUTING.md](../../CONTRIBUTING.md), which stays as the short entry point with the rules every agent must know at once.

## Chapters (reading order)

| Chapter | Read it to ... |
|---|---|
| [01 Orientation and conventions](01-orientation-and-conventions.md) | create folders and files correctly, follow naming and code style, read big files with the outline tool, write commit messages |
| [02 Commands and doc generation](02-commands-and-doc-generation.md) | add CLI commands, name or rename them, write the manual sections, generate docs from templates |
| [03 Build, test, release](03-build-test-release.md) | understand `run.sh`, build, test, package, version and release the project |
| [04 Data layer and logging](04-data-layer-and-logging.md) | use the data-access layer, transactions and logging correctly |

## Where is what

| Question | Document |
|---|---|
| What does the whole project consist of, which files exist? | `./context.py` (run it, read the output, exit code 0) |
| Architecture and locked decisions | [DESIGN.md](../../DESIGN.md), start with section 0 "Orientation" |
| Lasting decisions and constraints | [MEMORIES.md](../../MEMORIES.md) |
| Rules for AI coding agents | [CLAUDE.md](../../CLAUDE.md) |
| Command definition format | [commands/README.md](../../commands/README.md) |
| Using the product (not changing it) | [user manual](../manual/README.md) |

## Next

Start with [chapter 01](01-orientation-and-conventions.md), then [chapter 02](02-commands-and-doc-generation.md) if you add or rename commands [chapter 03](03-build-test-release.md) before you build, test or release, and [chapter 04](04-data-layer-and-logging.md) before you touch the database or add logging.
