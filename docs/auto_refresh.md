# Auto-refresh — background refresh schedule

Reference for the background refresh. The decision (poll a schedule table
rather than watch the filesystem) is in `DESIGN.md` §9.

## How it runs

- A process started with the `--auto-refresh` program argument runs one daemon
  thread, `AutoRefreshScheduler`. It wakes every 60 s
  (`DEFAULT_TICK_INTERVAL_MS`; injectable in tests) and runs the due rows.
- Each `auto_refresh` row (`src/sql/schema.sql`) is one thing to keep fresh: a
  source, or a folder inside it (`folder` relative to `projects.path`, NULL or
  empty = root), with a schedule — either `interval_s` (at least 60) or a `cron` expression, never both — and `enabled`.
  Overlapping rows are allowed.
- Rows are managed by the CLI-only commands `auto_refresh_add`, `auto_refresh_list`,
  `auto_refresh_remove`, `auto_refresh_set` and `auto_refresh_trigger` (due_in to 0) (not exposed over MCP). Setting
  `auto_refresh_set` replaced the earlier `_enable` and `_disable` commands.
  Adding a row does not start the scheduler and does not refresh immediately.
- Run status is recorded per row: `last_run_at`, `last_status` (`ok`,
  `error: <msg>`, `folder_missing`, or `ok (unchanged)`), and live `progress`
  with `progress_at` while a run is in flight. `status --auto-refresh` shows
  one line per row.

## Schedule: interval or cron (ticket 2270)

Each row has exactly one of `--interval <seconds>` and `--cron "<expression>"`
(`auto_refresh_add`; `auto_refresh_set` takes either and switches the row's mode).
The scheduler runs a row when `now >= next_run_at`.

- **Interval** (`every 3600s`): a new row is due on the first tick. After a run
  `next_run_at` advances from the previous slot, so it does not drift.
- **Cron** (`cron 0 1/6 * * *`): standard 5 fields `minute hour day-of-month month
  day-of-week`; each field takes `*`, a value, a range `a-b`, a list `a,b`, a step
  `*/n` or `a-b/n`, and `a/n` (from `a` to the field maximum). Month and weekday
  names (`jan`, `mon`) are accepted; Sunday is 0 or 7. `@hourly`, `@daily`, `@weekly`,
  `@monthly` and `@yearly` are accepted and stored as entered (after trimming). If both
  day-of-month and day-of-week are restricted, either matching fires (Vixie rule).
  Example: `--cron "0 1/6 * * *"` runs at 01:00, 07:00, 13:00 and 19:00 — quote it in the
  shell. An invalid expression is rejected with a message naming the field.
- **Slot-based timing**: after a run, the next run is the next slot after
  `max(slot, now)`. Slots missed while the scheduler was off or a run took long collapse
  into a single run. A new cron row (or one switched to cron or re-enabled) waits for its
  first slot instead of running at once.
- **Time zone**: cron is evaluated in the server's local time zone. Across DST, a slot in
  the spring-forward gap fires once right after the gap, and one in the fall-back overlap
  fires once.
- `auto_refresh_trigger` sets `next_run_at` to now; a cron row returns to its slots
  after that run.
- Display: `auto_refresh_list` shows SCHEDULE (`every 3600s` | `cron …`), NEXT (local
  `yyyy-MM-dd HH:mm`) and DUE_IN (from `next_run_at`); `status --auto-refresh` and the TUI
  Tasks view show the same schedule and next run.

## Git update (`update_type = 'git'`, ticket 1740)

1. `GitUpdater` runs `git pull --ff-only` in the **source root** (`projects.path`,
   even when the row has a `folder`). It has a timeout and
   `GIT_TERMINAL_PROMPT=0`, so it never blocks on a credential prompt.
2. The refresh runs only when HEAD differs from the row's `last_revision`
   (ticket 1750, schema v12). `NULL` or a `-dirty` HEAD counts as changed. The
   HEAD is recorded only after the refresh succeeds. Changing `--folder` or
   `--update_type` resets `last_revision` to NULL.
3. If nothing changed, `last_status` becomes `ok (unchanged)`, and `last_run_at`
   still advances.
4. A failed pull still refreshes, with `last_status = 'ok (git pull failed: <msg>)'`.

`projects.source_revision` is provenance only; it is not used for the decision.
