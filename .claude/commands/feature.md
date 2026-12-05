---
description: Runs a feature/change through the full agent pipeline - project-manager -> architect -> dev -> qa -> code-reviewer -> docs.
argument-hint: <feature or change description>
---

Run the following pipeline for: $ARGUMENTS

1. Invoke the `project-manager` subagent with the request. Get back an ordered task breakdown.
2. For tasks that touch API/interface contracts, package structure, or new component boundaries, invoke the `architect` subagent with the breakdown to get a concrete design (including any contract/schema changes). Skip this stage if the task has no architectural decisions to make.
3. Invoke the `dev` subagent to implement the task(s), following the architect's design where one exists.
4. Invoke the `qa` subagent to write and run tests against dev's changes.
5. Invoke the `code-reviewer` subagent (read-only) to audit the resulting diff. If it reports CONFIRMED findings, send them back to `dev` (or `qa`, if the finding is in test code) to fix, then re-review. Limit this loop to 2 rounds; if issues remain, stop and report them to the user instead of looping indefinitely.
6. Once the review is clean, invoke the `docs` subagent to update README.md/CLAUDE.md if the change warrants it.
7. Summarize what changed across all stages in a few sentences. Do not commit — this repo only commits on explicit user request.

Keep every stage's output concise, per this repo's working style. If a stage has nothing meaningful to add, skip it and say so rather than padding output.
