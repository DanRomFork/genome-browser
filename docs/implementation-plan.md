# Genome Browser: Implementation Plan

v0.1 · 2026-12-05 · Builds on `docs/high-level-design.md` (v0.5) and `docs/system-design.md` (v0.4). Budget: 2 weeks, one developer.

Each phase after 0 runs through the `/feature` pipeline (project-manager → architect → dev → qa → code-reviewer → docs). A phase is done only when its "Done when" line holds.

## Stack

| Layer | Choice |
|---|---|
| Backend | Scala 2.13 (`-Xsource:3`), JDK 21, sbt; Cats Effect 3, http4s 0.23 (Ember), circe, doobie, Flyway, decline (CLI), Argon2id via password4j or Bouncy Castle (architect picks in phase 3) |
| Contract | `api/openapi.yaml`, hand-written; guardrail (sbt-guardrail) generates the http4s server; openapi-typescript generates frontend types (D25) |
| Backend tests | munit + munit-cats-effect; Testcontainers (PostgreSQL) for DB and HTTP tests |
| Frontend | TypeScript, React, Vite, npm; `@jbrowse/react-linear-genome-view2` pinned to an exact v4 version; Vitest |
| Import tools | Shell script with curl, bgzip/tabix (htslib), samtools, `@jbrowse/cli` (D26) |
| Runtime | Docker Compose: nginx (mkcert HTTPS), api, postgres; `cli` as a one-off container |

## Repo layout

```
api/openapi.yaml          the contract, shared by both sides
backend/                  sbt build
  domain/                 pure types and rules: coordinates, Span, visibility, validation
  db/                     doobie repositories; Flyway SQL migrations (resources/db/migration)
  api/                    guardrail-generated server + handlers, wiring, Main
  cli/                    decline commands: register-assembly, invite, reset-link, user, comment, seed-demo
frontend/                 Vite app: embedded JBrowse view, comments plugin, auth pages
deploy/                   docker-compose.yml, nginx config, Dockerfiles, import.sh
docs/
```

Dependencies: `domain` ← `db` ← `api`, `cli`. `domain` has no effect or DB dependencies.

---

## Phase 0: Scaffold (½ day)

- Skeleton of the layout above; sbt modules compile; tpolecat, scalafmt and scalafix set up; `sbt check` and `sbt fix` aliases.
- `api/openapi.yaml` with `/health` only, generating through guardrail; frontend skeleton generating types from the same file.
- `CLAUDE.md` (layout, conventions, coordinate rule) and a rewritten `.claude/skills/build-test` (the current one belongs to another project).
- `.gitignore` for sbt, node, IDE and `/data`.

**Done when:** `sbt check` and `npm run build` pass; a change to `openapi.yaml` regenerates code on both sides.

## Phase 1: Day-1 spike, go/no-go (day 1)

Frontend only, dummy track and hard-coded data (system design §12):

1. Plugin loads in the pinned embedded view.
2. Rubber-band menu item gets the selected region(s), 0-based.
3. Right-click menu item on a gene feature gets the feature and its subfeatures.
4. Custom widget opens in the drawer (else note the fallback panel).
5. Custom adapter fetches from a test endpoint and refetches after a write without a reload.
6. Gene search works with a `jbrowse text-index` index.
7. Runs under the planned CSP; record the `style-src` / `worker-src` it needs.

**Done when:** all seven are answered and written down in `docs/spike-results.md`. If any of 1–4 is a no, stop and rethink D1 before phase 2.

## Phase 2: Local environment and import (days 2–3)

- Compose stack: nginx (mkcert certificate, `/`, `/data/` with immutable caching, `/api/v1/` proxy), postgres with `btree_gist` and `citext`, api.
- CLI image: JRE + htslib + samtools + Node with `@jbrowse/cli` + the Scala CLI.
- Migrations: `organism`, `assembly`, `sequence`, `annotation_set`.
- `import.sh`: download from NCBI and verify checksums → bgzip + faidx → drop GFF3 `region` features, sort, bgzip, tabix → text index → write to a new `/data/<assembly>/<annotation_set_id>/` → call `cli register-assembly` (names and lengths from `.fai`, chromosome aliases from the assembly report). Fails before the catalog changes.
- Endpoints: `GET /assemblies`, `GET /assemblies/{asm}/jbrowse-config`.
- Frontend loads the config from the API and shows the view.
- Load *Culex pipiens pallens* (GCF_016801865.2).

**Done when:** *Culex* genes are visible and searchable by name at https://localhost.

## Phase 3: API and database (days 4–6)

- `domain`: coordinate types, `Span` enforcing `0 ≤ start < end ≤ length`, thread visibility rule, comment body rules (1–10,000 chars).
- Migrations: `app_user`, `invite`, `session`, `thread`, `anchor_version` (`int8range`, gist index on `(sequence_id, span) WHERE is_current`, unique partial index on `(thread_id, assembly_id) WHERE is_current`), `comment`.
- Endpoints (contract first in `openapi.yaml`):
  - `GET /assemblies/{asm}/markers` with bins above 500 threads
  - `GET /threads/{id}`, idempotent `PUT /threads/{id}` and `PUT /threads/{id}/comments/{cid}`, `DELETE /comments/{cid}`
  - `POST /signup`, `/login`, `/logout`, `/password-reset`; `GET` and `DELETE /me`
- Auth: sessions in the DB (hashed IDs, 30-day idle expiry), Argon2id, `Origin` check on writes, error body format and status codes per §4.2.
- Per-user rate limit on new comments (counted in the DB).
- Scala CLI: `invite create`, `reset-link create`, `user list`, `comment hide`.
- Tests (Testcontainers): coordinate edges (single base; last base of a sequence; touching but not overlapping ranges don't match); idempotent PUT (same → one row, different → 409); account deletion leaves no personal fields and shows "deleted user"; only the author can delete; anonymous reads work, anonymous writes are rejected.

**Done when:** all of the above pass in `sbt check`.

## Phase 4: Comments plugin (days 7–10)

- API client on the generated types; cookie session.
- Marker track adapter: `getRefNames` from the catalog, `getFeatures` from `/markers`, density bins, hover preview, refetch after a write.
- "Comment on this range" (rubber band); rejected with a message across two regions.
- "Comment on this feature" (right click) with a feature label; exon numbers from the transcript's 5′ end.
- Thread panel (drawer widget, or fallback panel): read, reply, delete own comment, "[deleted]" placeholders.
- Permalink route `/t/{id}`.
- Minimal sign-in, sign-up (invite token, CC BY 4.0 terms) and account deletion pages.
- One helper for 1-based display coordinates.
- Vitest tests: exon numbering on plus and minus strands; coordinate display helper.

**Done when:** a comment can be created, replied to, deleted and opened by link in the browser.

## Phase 5: Hardening and demo (days 11–12)

- CSP from the spike results, HSTS, nginx per-IP login limit and body size limit.
- `cli seed-demo` with realistic example threads.
- *Aedes albopictus* (GCF_035046485.1) if time allows.
- Measure bytes and requests per navigation (system design §2).
- README: the three-command demo.

**Done when:** the demo runs from a clean checkout with three commands (start, import, seed).

## Phase 6: Buffer (days 13–14)

Not in this plan: hosting [H] and everything marked [v2].

## Risks to the plan

- **Spike fails** (items 1–4): phase 2 onwards changes; decide before day 2.
- **guardrail friction** (generated code vs. tpolecat warnings, http4s version): keep generated sources out of strict lint; if it blocks for more than half a day, fall back to hand-written http4s routes checked against the same `openapi.yaml`.
- **Import tooling on Windows**: all of htslib, samtools and the JBrowse CLI run inside the CLI container, never on the host.
