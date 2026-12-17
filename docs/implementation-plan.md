# Genome Browser: Implementation Plan

v0.3 · 2026-12-05 · Builds on `docs/high-level-design.md` (v0.6) and `docs/system-design.md` (v0.7). Replaces the v0.1 phase plan.

**Changes in v0.3:** the catalog registrar moves into B2.2, so B2.5 is the CLI command only.

**Changes in v0.2:** one maintainer, with development done by AI agents; no time budget and no day-based schedule. Backend first: milestones B0–B6, then frontend F0–F5. Test strategy in D29. Phase 0 (scaffold) and Phase 1 (spike) are done; spike results are in `docs/spike-results.md`.

**Status:** P, B0–B6, F0, F1 and F2 done (F2's CI run is pending the maintainer's push). F3: F3.1, F3.2a, F3.2b, F3.3a, F3.3b, F3.7, F3.9, F3.4a, F3.4b, F3.5, F3.8, F3.6, F3.12, F3.10 and F3.11 done: F3 complete. F4: F4.1a, F4.1b, F4.2a, F4.2b and F4.3 done: F4 complete. F5: F5.1a, F5.1b, F5.1c, F5.4, F5.2 and F5.3 (locally) done. Next: the maintainer pushes and runs Nightly by hand (F5.3 checklist), then F5.5. F6 (maintainer follow-ups): F6.1 done; next F6.2.

## How the work runs

- One maintainer. Agents do the coding through `/feature` (project-manager → architect → dev → qa → code-reviewer → docs). Coding time is not the bottleneck. The maintainer's review and decisions, verification, and outside feedback are.
- Each task is one `/feature` run and one commit. A task is at most about 800 lines of diff, leaves `main` green, and has its own "done when".
- During prototyping, each task is committed straight to `main` after the local check passes. Nothing is pushed until the maintainer pushes. Once `main` is pushed (late in the prototype), GitHub Actions must be green.
- Milestones end with a "done when" that is a CI result, a local result, or a manual check by the maintainer. Manual tasks are marked *(manual)*.
- Test and fixture files sit under `test/` and `*.test.*` paths, so the write-scope hook lets qa write them. Tasks that add fixtures name qa explicitly. Task P.7 tightens that hook.

## Stack

| Layer | Choice |
|---|---|
| Backend | Scala 2.13 (`-Xsource:3`), JDK 21, sbt; Cats Effect 3, http4s 0.23 (Ember), circe, doobie, Flyway, decline (CLI); password4j for Argon2id; log4cats-slf4j for the request log; sbt-native-packager (`stage` layout for the Dockerfiles) |
| Contract | `api/openapi.yaml`, hand-written OpenAPI 3.0.3; `@redocly/cli` lint; guardrail generates the http4s server and a typed Scala test client; openapi-typescript generates frontend types; openapi-fetch makes the typed calls (D25) |
| Backend tests | munit, munit-scalacheck, munit-cats-effect, doobie-munit; `backend/testkit` with Testcontainers PostgreSQL and Flyway; swagger-request-validator-core checks every HTTP exchange against the spec (D29) |
| Frontend | TypeScript (strict), React 19, Vite, npm with exact pins; `@jbrowse/react-linear-genome-view2` pinned to 4.3.0; react-router; openapi-fetch; react-markdown and remark-gfm (F4); ESLint (flat config), Prettier |
| Frontend tests | Vitest (node, and jsdom where needed), Testing Library, user-event; no MSW (a fake API is injected through context) |
| e2e | Playwright (`frontend/e2e/`) against the full Compose stack over HTTPS |
| Import tools | Shell script with curl, bgzip/tabix (htslib), samtools, `@jbrowse/cli`; bats for the script (D26) |
| Runtime | Docker Compose: nginx (mkcert HTTPS locally), api, postgres; `cli` as a one-off container |
| CI | GitHub Actions. The same jobs as the local `check-all` script (B0.4) |

Not added: a config library, a metrics stack, MSW, Renovate or Dependabot (revisit monthly as grouped updates, since each bump costs review).

## Repo layout

```
api/openapi.yaml          the contract, shared by both sides
backend/                  sbt build
  domain/                 pure types and rules: coordinates, Span, visibility, Markdown stripping
  db/                     doobie repositories; Flyway SQL migrations
  api/                    guardrail-generated server, handlers, wiring, Main
  cli/                    decline commands: register-assembly, invite, reset-link, user, comment, seed-demo
  testkit/                Testcontainers Postgres resource, migrate-once helper, rollback helper, contract validator
frontend/                 Vite app: embedded JBrowse view, comments plugin, auth pages
  test/                   Vitest tests, mirroring src/
frontend/e2e/             Playwright specs and the JBrowse page object
test/fixtures/            shared fixtures: tiny assembly (NCBI shape) and a second tiny set
deploy/                   compose.yaml, nginx config, Dockerfiles, import.sh
  test/                   bats tests for import.sh
docs/
```

Dependencies: `domain` ← `db` ← `api`, `cli`. `domain` has no effect or DB dependencies. `testkit` is a test-only dependency of `db`, `api` and `cli`.

## History

- **Phase 0, scaffold** (commit `3e88e2e`): sbt modules, tpolecat, scalafmt and scalafix, `/health` through guardrail, frontend type generation. Done.
- **Phase 1, day-1 spike**: plugin, menus, adapter, search and CSP checked on a dummy track. Passed with one partial: JBrowse 4.3.0 shows widgets as a modal, so the thread panel is our own (D30). Done. Results in `docs/spike-results.md`. Its follow-ups are the tasks below.

## Test strategy

Summary; the decision and the critical cases are in D29.

| Layer | How |
|---|---|
| Domain | munit and scalacheck properties |
| Database | Testcontainers Postgres; doobie `check` on every query |
| HTTP | In-process app, generated test client, every request and response validated against `openapi.yaml` |
| CLI | Parsing and exit codes; services against Testcontainers |
| `import.sh` | bats in the CLI image, against `test/fixtures/tiny` served as a local NCBI mirror |
| Frontend | Vitest unit tests on pure modules; Testing Library component tests |
| e2e | Playwright on the Compose stack; 10–15 golden paths; Chromium on every PR; Firefox and WebKit nightly |

Assertions are on the DOM and the API, never on canvas pixels. Not tested: JBrowse's rendering, generated code, snapshots, styling.

---

## P: docs and housekeeping

- **P.1** Replace the time-based framing with "one maintainer, development by agents" across the HLD, system design and this plan.
- **P.2** Decision record D29 (test strategy and CI); reword the D17 and D23 rationale.
- **P.3** D27 (Markdown, supersedes D16), D28 (comment edit via PATCH), D30 (own side panel).
- **P.4** Move the returned items to [P] in the HLD scope table and the system design requirements.
- **P.5** Rewrite this plan.
- **P.6** Commit the spike once, so it stays in history as a reference.
- **P.7** Tighten the agent write-scope hook: block dev from `*.test.*` and `*.spec.*` files, `.claude/**` and `CLAUDE.md`; code review checks files written from the shell.

**Done when:** the docs match the approved re-plan; the spike is committed once (P.6); the hook is tightened (P.7).

## B: backend first

### B0 Backend foundation

- **B0.1** Shared fixtures: `test/fixtures/tiny` extended to NCBI shape (region lines, assembly report with aliases, `md5checksums.txt`, overlapping genes, two transcripts of one gene, a single-exon gene, a gene ending at the last base, minus strand); `.gitattributes` updated.
- **B0.2** Remove the spike code from the tree (kept in history by P.6).
- **B0.3** OpenAPI error model (`ApiError`, `ErrorCode`), `security` stated on every operation, 503 on `/health`, and `redocly lint` (`npm run lint:api`, ruleset in `api/redocly.yaml`). Other shared components are added with their first operation (system design §4).
- **B0.4** CI workflow and the local `check-all` script: backend, contract, and the existing frontend build and test jobs.
- **B0.5** `testkit` module: Testcontainers Postgres as a `Resource`, Flyway migrate once per JVM, transaction-rollback helper.
- **B0.6** `Main` as one resource graph: DB config, Hikari, Flyway on start, middleware (error mapping to the §4.2 body, request ID, request log line), then Ember.
- **B0.7** `/health` pings the database; 503 when it can't.

**Done when:** `check-all` is green; the API starts and migrates against a test DB.

### B1 Backend containers

- **B1.1** API image, built from the native-packager stage.
- **B1.2** CLI image: JRE, htslib, samtools, Node with `@jbrowse/cli`, the Scala CLI; bats in its test target.
- **B1.3** Compose with postgres, api and cli; the root README gets the start command (no web or nginx yet).

**Done when:** `docker compose up` gives a healthy API on localhost; the CLI image's tools run.

### B2 Catalog and import

- **B2.1** `domain` coordinate types (0-based half-open `Span`; the single 1-based display helper).
- **B2.2** Catalog migrations (`organism`, `assembly`, `sequence`, `annotation_set`), catalog domain types, the doobie read and write layer, and the registrar (`CatalogRegistrar`), with doobie checks.
- **B2.3** `GET /assemblies` and the contract response validator.
- **B2.4** `GET /assemblies/{asm}/jbrowse-config`.
- **B2.5** `register-assembly` CLI command over the registrar: reads an import directory, then registers it, all or nothing.
- **B2.6** `import.sh` file steps, with bats tests on the fixture mirror.
- **B2.7** Import registration and re-run rules (a new directory per set; refuse to overwrite).
- **B2.8** Culex import *(manual)*: files in `/data`, tabix queries work, `jbrowse-config` returns the set. Done 2026-12-06: GCF_015732765.1, release 100 → set `ncbi-refseq-100`; 57 sequences; import 1 m 18 s on a warm image; `sequence/` 165 MB, set 18 MB; 92k search-index entries (LOC and XM ids searchable).

**Done when:** HTTP, CLI and bats tests are green; *Culex* is imported and served by the API.

### B3 Accounts API

- **B3.1** Schema and the password-hashing seam (Argon2id through password4j).
- **B3.2a** Sessions (hashed IDs, 30-day idle expiry), the session cookie, login, logout, `/me`, `Origin` check.
- **B3.2b** Sign-up with an invite (`POST /signup`), terms acceptance.
- **B3.2c** Login rate limit (5 failures per 15 min per account; 429 with `Retry-After`).
- **B3.3** CLI: `invite create`, `reset-link create`, `user list`.
- **B3.4** Password reset (`POST /password-reset`) and password change (`POST /me/password`).
- **B3.5** Delete account (password re-entered): anonymise in one transaction, sessions removed.

**Done when:** HTTP and CLI tests are green, with contract validation; deleting an account leaves no personal fields.

### B4 Comments API

- **B4.1** Domain rules: thread visibility, body rules (1–10,000 characters).
- **B4.2** Thread, anchor and comment migrations (`int8range`, the gist index, the unique partial index).
- **B4.3a** Thread create and read in the database layer: idempotent create (same body replays, a different body conflicts), thread gone for deleted or hidden threads.
- **B4.3b** `GET` and `PUT /threads/{id}`: idempotent create, 409 on a different body, 410 for deleted or hidden threads.
- **B4.4** `PUT /threads/{id}/comments/{cid}` (reply) and `DELETE /comments/{cid}`.
- **B4.5** Markers: bins above 500 threads, past-end clamping, range edges.
- **B4.6** Per-user rate limit on new comments, counted in the DB.
- **B4.7** CLI `comment hide` and the `seed-e2e` command (users and tokens printed as JSON).
- **B4.8** Deleting an account anonymises its comments ("deleted user").
- **B4.9** Thread list per assembly: `GET /assemblies/{asm}/threads?cursor=`.

**Done when:** the critical cases in D29 pass at the domain, DB and HTTP layers; the doobie checker covers every query.

### B5 Comment enrichments API

- **B5.1a** Edit in the database layer: migration V4 (`comment.revision`, `edited_at`, append-only `comment_revision`), the edit service (stale revision conflicts, an unchanged body is a no-op), and replay checks for new threads and replies compare against the original body (D28).
- **B5.1b** Edit API: `PATCH /comments/{cid}` with `{body, expected_revision}`: 200, 409 when stale, 403 not the author, 410 removed (D28).
- **B5.2** Revisions endpoint: `GET /comments/{cid}/revisions`.
- **B5.3** Markdown-stripped plain-text previews for `/markers` (a pure function in `domain`, D27, D36).

**Done when:** HTTP tests cover the revision 409 and the revisions endpoint; unit tests cover the Markdown stripping.

### B6 Backend wrap-up

- **B6.1** Audit against the D29 critical cases, including the enrichments:
  - **B6.1a** Fix: a reply to a hidden or deleted thread answers 410 even when its id is taken by a different comment; the missing database-layer cases.
  - **B6.1b** The missing HTTP-layer cases, and an auth matrix over every operation.
- **B6.4** The server verifies a thread's feature context against the annotation and computes its label, exon numbering included, instead of storing the label the client sends (done before B6.2, which reuses its annotation reader):
  - **B6.4a** Domain: reading GFF3 lines, the annotation index, exon numbering from the 5′ end on both strands, resolving a feature claim to a label. No behaviour change.
  - **B6.4b** Reading annotation files and caching the index per set (`DATA_DIR`, warm-up at startup, read-only data mount in Compose).
  - **B6.4c** The contract change through every layer: `feature_context` is `{annotation_set_id, feature_id, part}`, and the server computes the label; migration V5 clears unchecked feature contexts; 400 on a mismatch, 503 when the annotation can't be read (D37).
- **B6.2** `seed-demo` with realistic example threads:
  - **B6.2a** The pure parts: gene picks, the script and the plan, built on the B6.4 annotation index.
  - **B6.2b** The seeder, the command and its database-backed tests.
- **B6.3** *Aedes albopictus* import *(manual)*, on AalbF5 (GCF_035046485.1). Local only; never in CI. Done 2026-12-10: `GCF_035046485.1_AalbF5`, release `RS_2024_01` → set `ncbi-refseq-rs_2024_01`; 1,497 sequences (HiC scaffolds); download ≈ 430 MB; `sequence/` 415 MB, set 25 MB; API index 25,332 genes and 39,328 transcripts (4.5 s); `seed-demo` seeded 8 threads and a second run reported "already there".

**Done when:** every critical case passes at the domain, DB and HTTP layers; the API is feature-complete for the prototype.

## F: frontend

### F0 Frontend foundation and e2e harness

- **F0.1** Frontend tooling: ESLint, Prettier, Vitest layout under `frontend/test/`.
- **F0.2** Web image: nginx serving the bundle.
- **F0.3** nginx headers and limits: the spike's CSP, HSTS, immutable `/data/` (dot-files under `/data` denied), body size limit, login `limit_req`; headers asserted by test.
- **F0.4** Playwright harness and smoke test.
- **F0.5** JBrowse probe: automated drag-select (rubber-band menu) and right-click on a gene, on the static fixture.
- **F0.6** e2e job in CI and in `check-all`.

**Done when:** the e2e smoke test is green over HTTPS with no CSP violations; the probe passes.

### F1 Genome view

- **F1.1** The frontend loads the browser config from the API.
- **F1.1d** A small genome switcher (moved forward from F5.1; maintainer, 2026-12-11).
- **F1.2** Gene search, with an e2e test ("search, then the view lands on the gene"). The URL follows the view (`?assembly=…&loc=ref:start..end`, 1-based like JBrowse's location box).
- **F1.2c** Hide alignment records (NCBI `cDNA_match`, `match` and kin) from the gene track: filtered in the API's JBrowse config, so existing imports render cleanly with no re-import, and dropped by `import.sh` for future imports. Found in the F1.3 manual check. Existing imports' search index still holds the alignment IDs (UUIDs), so searching one jumps to a region where nothing is drawn; a re-import under a new annotation set clears it.
- **F1.3** *Culex* searchable at https://localhost *(manual)*.

**Done when:** gene search e2e is green; *Culex* is searchable at https://localhost.

### F2 Account UI

- **F2.1a** `GET /session` (always 200: the signed-in user, or `{}`), so anonymous page loads make no 401 request.
- **F2.1b** Accounts API module, session context, header account menu with a Sign out button (POST).
- **F2.1c** Sign-in page (`/signin`, safe same-site return path).
- **F2.1d** Sign-up page (`/signup#invite=…`, as `invite create` prints) and terms page (`/terms`, CC BY 4.0; drafted text for the prototype, legal review before public hosting).
- **F2.2a** Reset-password page (`/reset-password#token=…`, as `reset-link create` prints).
- **F2.2b** Account page (`/account`): change password; delete account (password + a labelled "Delete my account" button).
- **F2.3** e2e account flow: invite, sign-up, sign-out, sign-in, reset link, change password, delete account; links minted by the real CLI.

**Done when:** the e2e account flow is green in CI.

### F3 Comments UI

- **F3.1** API seam: a `CommentsApi` interface injected through React context.
- **F3.2a** Marker data (pure): bins and labels from `getMarkers`.
- **F3.2b** Marker track plugin: a JBrowse plugin and adapter (`genome/commentsPlugin.ts`); markers show the server's `feature_label` and the comment count. No user text ever enters a JBrowse feature (JBrowse renders tooltips as HTML and auto-links).
- **F3.3a** Own side panel (D30, D40), read-only thread view: a right column (~24rem), always visible. The thread is fetched again when the id or the viewer changes; the refetch after writes (`threadVersion`) comes with F3.4b, in the comments context F3.4a adds.
- **F3.3b** "Comments in view" list in the panel when no thread is open (the keyboard path to markers). One markers request per settled region; the refetch after writes (`markersVersion`) comes with F3.4b.
- **F3.7** Permalink route `/t/{id}`: redirects to `/?assembly=…&loc=…&thread=…`; the open thread lives in the URL, Back closes it.
- **F3.9** Hover preview, rendered as a plain React text node (never as HTML or through a linkifier: a preview can hold raw HTML and link text verbatim, §4.4).
- **F3.4a** New-thread form and write plumbing: idempotent create with client ids, 409/410 rules; signed-out visitors are sent to sign in and the started comment is kept.
- **F3.4b** Rubber-band create ("comment on this range"); markers refresh after a write.
- **F3.5** Right-click create ("comment on this feature"). Sends the GFF3 ID (`feature.get('id')`, not `id()`) of the gene or transcript, the part (`gene`, `transcript`, `exon`, `intron`) and that part's span, and shows the server's label. The frontend numbers no exons and builds no labels (D37). Confirmed by the F0.5 probe tests on JBrowse 4.3.0: a right-click on a transcript row gives that mRNA, with its parent gene and child exons; a right-click on the gene's label gives the gene (`gene` is sent only then). JBrowse never says which exon was clicked, so exon or intron comes from the click coordinate (`view.pxToBp`) against the transcript's children. For F3: JBrowse draws each track in blocks, each with its own overlay, and a feature crossing a block edge is drawn in each block, so hover and click handling must resolve the block under the pointer.
- **F3.8** Coordinate-entry dialog ("Comment on ctgA:1,201–1,400"); a single base is allowed.
- **F3.6** Reply and delete own comment. Comment text is shown exactly as typed (plain text); the Markdown renderer is F4.1, next after F3. Editing is F4.2.
- **F3.12** Thread list per genome (FR17), newest first, linking to each thread.
- **F3.10** e2e create flows: rubber band, right-click, dialog.
- **F3.11** e2e reply, delete, permalink, anonymous read-only, deleted user.

**Done when:** all the e2e comment flows are green in CI.

### F4 Enrichments UI

- **F4.1** Markdown renderer: react-markdown and remark-gfm, raw HTML off, link allowlist (D27).
- **F4.2** Edit UI and history view, with "edited" shown.
- **F4.3** e2e: edit, then "edited" shows and history is visible; a script-injection payload renders inert.

**Done when:** the e2e edit and XSS tests are green; unit tests cover the link allowlist.

### F5 Demo readiness

- **F5.1** Assembly switcher polish (the basic switcher is F1.1d), CI-tested with the second tiny fixture. Split (2026-12-17):
  - **F5.1a** A second synthetic assembly in the tiny fixture (the spike's files stay byte-identical).
  - **F5.1b** The e2e stack imports both assemblies; e2e for switching genomes.
  - **F5.1c** Clearer genome labels, and each genome remembers its last place while the page is open (maintainer, 2026-12-17).
- **F5.2** Bytes-per-navigation measurement (`frontend/e2e/test/measure/`, local only), written into the system design §2.
- **F5.3** The nightly cross-browser and dependency-audit workflow (added in F0.6) is green. Locally on 2026-12-17 at 1096a1e: Firefox e2e 110 passed, WebKit e2e 110 passed (Windows WebKit; GitHub uses the Linux build), audit 0 vulnerabilities. Neither workflow has run on GitHub yet. Maintainer checklist after pushing `main`:
  - If the GitHub repo is a fork, enable Actions in its Actions tab first (scheduled runs are off until then).
  - Run Nightly by hand: Actions, Nightly, "Run workflow" (or `gh workflow run nightly.yml`). Expect `e2e (firefox)`, `e2e (webkit)` and `audit` green. CI (`backend`, `frontend`, `fixtures`, `images`, `e2e`) must be green too.
  - Known risk: each e2e job builds the images from scratch. If a cold build on a 2-core runner hits the build timeout in `frontend/e2e/support/stack.ts`, raise it in a follow-up commit.
  - The audit job can turn red any night when a new advisory is published; that is its job, not a defect.
- **F5.4** Root README: the three-command demo (start, import, seed), through a new `deploy/demo.sh`; `import` with no argument downloads both mosquitoes (maintainer, 2026-12-17). Done after F5.1, before F5.2.
- **F5.5** Clean-checkout dry run *(manual)*.

**Done when:** a clean checkout runs the demo with three commands (start, import, seed), verified by the maintainer; the nightly run is green.

### F6 Follow-ups from the dry run (maintainer, 2026-12-17)

- **F6.1** A "Chromosome" dropdown next to the Genome dropdown, listing the chromosomes only (RefSeq `NC_` sequences); choosing one shows the whole chromosome. Scaffolds stay reachable through the location box.
- **F6.2** The New comment form's single Location field becomes Sequence (dropdown, chromosomes first), Start and End, wide enough for 9-digit positions; the rubber band fills all three; the same checks as today.

---

## Trade-offs of backend first

- The API is built before its consumer. Mitigation: the spike already fixed the endpoint shapes (markers, ranges, feature labels). Small contract changes are allowed during F milestones, each as its own task.
- The JBrowse automation risk (F0.5) is found late. If the probe fails, only the browser-test approach changes, not the backend.
- Nothing visible until F1. Backend progress is shown by tests and `curl`.
- The CSP and nginx headers are verified in F0, not at the start.

## Order and review load

B0 is mostly a chain. After B2.1, B2 and B3 can run side by side, and B2.6 (import) runs alongside the B2 API chain. Shared files (`openapi.yaml`, `build.sbt`, `Main.scala`, the CI workflow) force some tasks to run one after another. F milestones start after B6. The maintainer's review is the limit, so tasks stay small.

## Not in this plan

- Hosting [H]: domain, server, backups, HA. Triggered when the pilot lab wants hands-on access.
- [v2]: resolving threads (not recommended for the prototype), annotation-label refresh on a new release, mentions and notifications, moderation tools, public sign-up (gated on a named moderator), ORCID and other SSO, liftover, attachments, user tracks, admin UI, web-worker rendering, scheduled annotation sync.
