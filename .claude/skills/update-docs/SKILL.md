---
name: update-docs
description: Conventions for updating README.md and CLAUDE.md in this repo — when to use this rather than writing code comments, and how to keep docs short.
---

# Updating docs in this repo

- Be concise. No filler sections, no restating what the code already makes obvious, no speculative "future work" sections unless asked.
- README.md: keep to project purpose, structure, and current status. Update the "Structure" list when directories are added/renamed; update "Status" when a milestone changes (e.g. "early stage" -> "backend skeleton working").
- CLAUDE.md (create if missing): record conventions and context a new Claude session would need and can't derive by reading the code — e.g. non-obvious build steps, why a dependency or module layout was chosen, agent/skill pipeline usage. Don't restate file structure or code patterns that are visible by exploring the repo.
- Never document work that hasn't landed yet, and never leave TODO-shaped promises in committed docs.
