---
name: review-checklist
description: Checklist for reviewing code changes in this repo - correctness (edge cases, state handling, performance) plus style and naming. Load before starting any review.
---

# Review checklist

Cover all sections below, even if the request only mentions one — note explicitly when a finding is a style nit vs. a correctness bug, but don't drop a category just because it wasn't asked for by name.

## Correctness
- Golden path and boundary inputs (empty, single-element, max-size) produce valid, complete results.
- Mutable or shared state is handled correctly across all branches, including early returns and error paths.
- Off-by-one and index errors, especially loop bounds and collection access.
- Error handling: failures are surfaced, not silently swallowed; callers can distinguish an expected empty/no-result case from an actual error.

## Performance
- Per-iteration cost inside hot loops (allocations, sorts, nested scans, unnecessary collection copies).
- Unbounded or blocking operations running on paths that need to stay responsive.

## Style & naming
- Names must be descriptive, not obscure abbreviations (`tmp`, `x1`) — established idioms like loop indices `i`/`j` are fine.
- Dead code, unused imports/vals/fields, unreachable branches — state exactly why a branch is unreachable, don't guess.

## Design quality
- Model/type correctness — prefer immutability, case classes, and pattern matching idiomatic to Scala where applicable.
- Unnecessary complexity or duplication that a simpler existing pattern in the codebase already covers.
