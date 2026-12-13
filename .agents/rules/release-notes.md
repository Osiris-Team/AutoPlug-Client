---
trigger: always_on
description: Maintain daily technical release notes and security review in RELEASE_NOTES.md
---

# Release Notes & Changelog Workflow

Whenever you make code changes, bug fixes, feature additions, or dependency/upstream merges in this repository, you MUST keep `RELEASE_NOTES.md` up to date.

## Rules

1. **One Release Section Per Day:**
   - Group all work completed on the same calendar date under a single top-level date heading: `## YYYY-MM-DD` (newest date at the top, directly below the `# AutoPlug-Client Release Notes & Changelog` header).
   - Assume at most one release per day: if a section for today's date (`## YYYY-MM-DD`) already exists, **append/update** inside today's section rather than creating duplicate sections for the same day.
   - If today's date does not have a section yet, insert a new `## YYYY-MM-DD` section at the top above previous dates.

2. **Two-Sentence Technical Entry Format:**
   - For each issue, feature, or fix, write **2 concise technical sentences**:
     1. Sentence 1: Core problem or limitation.
     2. Sentence 2: Technical solution/fix implemented (mentioning key classes, config keys, or commands and referencing `(#<issue>)` when applicable).
   - Organize entries under clear subheadings (e.g., `### Bug Fixes & Core Improvements`, `### Backup & Restarter Enhancements`, `### Updaters, Sources & Commands`).

3. **Mandatory Security & External Surface Review:**
   - Every daily section MUST include a `### Security & External Surface Review` subsection whenever changes touch external URLs, third-party APIs, credentials/tokens, archive extraction, shell/process execution, `PATH`/environment manipulation, or vendored upstream code (such as `io.github.projectunified.mcserverupdater`).
   - Explicitly list:
     - Every new or modified external URL / API endpoint and whether it sends authentication headers.
     - Any credential/secret storage, masking, or host-restriction rules.
     - Any new shell command execution, process termination, file-system/archive extraction safeguards, or vendored-library security audit results.
   - If a day's changes introduce no new external URLs, credentials, or execution surfaces, add a single line: `No new external URLs, APIs, credentials, or execution surfaces introduced.`

4. **Keep `RELEASE_NOTES.md` Consistent with User Git Instructions:**
   - Update `RELEASE_NOTES.md` as part of your working-tree edits before finishing the task; do not commit unless the user explicitly asks for a commit.
