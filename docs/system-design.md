# Genome Browser: System Design

Draft v0.63 · 2026-12-17 · Status: ready to build; spike done, results in `docs/spike-results.md` · Builds on `docs/high-level-design.md` (HLD v0.6)

Legend: **[P]** = in the prototype · **[H]** = when hosted (the pilot lab wants hands-on access, or v2) · **[v2]** = designed now, built later · **[open]** = undecided

**Changes in v0.63:**
- F6.2: the New comment form's Location field is now three: Sequence (chromosomes first with their first alias, then "Other sequences"), Start and End (1-based inclusive, commas allowed, 9-digit positions fit), Sequence on its own row and Start and End beside each other. The checks are the same as the server's, each message on its own field, focus on the first bad one; Start and End are checked together, so editing either clears both messages. The rubber band fills all three. A draft kept in the old single-field form is converted when read (a malformed old location keeps only its sequence). Maintainer request after the dry run.

**Changes in v0.62:**
- F6.1: a "Chromosome" dropdown beside the Genome dropdown lists the assembly's RefSeq chromosomes (`NC_` names, with their first alias, e.g. "NC_051861.1 (Chr1)"); choosing one shows the whole chromosome, keeps an open thread, and adds no history entry (the URL follows by replace, as for a pan). On a scaffold it shows "Other sequence"; with no `NC_` sequences it is hidden. Scaffolds stay reachable through the location box (maintainer request after the dry run). Fixed with it: moving the view to another sequence (this list, and "Show in view" for a thread on a different sequence) failed silently, because JBrowse's `navTo` only searches the sequence shown; the shared helper now uses `navToLocations`.

**Changes in v0.61:**
- F5.3: the Nightly jobs pass locally (Firefox and WebKit e2e, 110 tests each; dependency audit clean). The first run on GitHub waits for the maintainer's push; the checklist is in the implementation plan under F5.3.

**Changes in v0.60:**
- F5.2: bytes and requests per navigation measured (`frontend/e2e/test/measure/`, `npm run measure`, local only, never in CI). §2 now uses the measured figures: nearby moves come from cache, a jump is one 260–510 KB range request, markers are 2–5 small requests per navigation, the app bundle is ≈ 1 MB. The genome-file, marker and egress rows are redone; the planning figure for outbound traffic rises to ≈ 2 TB/month.

**Changes in v0.59:**
- F5.4: `deploy/demo.sh start | import [culex|aedes|all] | seed` runs the demo from a clean checkout in three commands. `start` creates `deploy/.env` with a random database password if there is none (never changes an existing one), creates `./data`, builds all images including the cli, and starts the stack. `import` with no argument imports Culex then Aedes with pinned releases (about 600 MB; files already in `./data` are only registered), stopping at the first failure with its exit code. `seed` runs `seed-demo`. Compose project, ports and origins come from the environment or `deploy/.env`, so a second copy can run beside the first. Tested without Docker by `deploy/test/smoke/demo-script.sh` (in `check-all.sh images`) and for real on a separate project. The root README opens with "Demo in three commands" (maintainer decisions 1 and 2 on the F5 design).

**Changes in v0.58:**
- F5.1c: the genome switcher's options read "organism assembly-name (accession)", for example "Aedes albopictus AalbF5 (GCF_035046485.1)". Switching to a genome returns to the last place the view showed in it while the page is open (not persisted; a never-visited genome opens at its default view); the open thread is still dropped (maintainer decision 3 on the F5 design).

**Changes in v0.57:**
- F5.1b: the e2e stack imports both fixture assemblies (a reused stack listing only one is rebuilt). The switcher e2e, on all three browsers, covers two options with the spike first; switching opens the other genome from its start (no `loc` or `thread` kept) with its heading, title and features; Back and Forward restore each genome's URL and place; gene search on the second genome; a thread opened on the wrong genome links to its own; and switching away and back remounts the view with no console errors and the markers back.

**Changes in v0.56:**
- F5.1a: the tiny test fixture holds a second synthetic assembly, `GCF_000000002.1_tiny2` ("Tinyus secundus": `NC_000011.1` with genes `tinA` and `tinB`, scaffold `NW_000012.1`, no alignment record), so tests can switch genomes. Its organism sorts after the spike's, so the catalog's first entry and the default page stay the spike. The generator is data-driven; the spike's files are unchanged. Nothing imports the second assembly yet (F5.1b).

**Changes in v0.55:**
- F4.3: e2e for editing on all three browsers (`comments-edit.spec.ts`, one throwaway user): an edit renders its Markdown (line break, bold, a link opening in a new tab with the safe rel), shows "edited" and a two-version history, and the previews show the new text with the Markdown stripped; a visitor sees all of it but no Edit. A script-injection payload in a comment and in its history stays inert in the thread, history, tooltip and in-view list: no scripts, images, frames or event attributes, only http(s) and mailto links, nothing runs, no request leaves the origin, no CSP violation. A conflicting edit keeps the typed text, shows the current version, and saves on the second try. F4 complete.

**Changes in v0.54:**
- F4.2b: an author edits a visible comment of their own inline (one editor per thread; unchanged text sends nothing; the same body rules as posting). Save sends the revision of the version on screen, so a change made elsewhere gives a 409: the typed text stays, the current version is fetched and shown, and the next Save replaces it knowingly. A retry after a lost response is safe (a same-body re-save is a no-op). If the comment is removed or stops being the author's while the editor is open, it closes with a notice. A 401 keeps the open edit (and any typed reply) through sign-in; sign-out clears it. An edited comment shows "· edited" with the time and "Show history (N versions)", every version rendered as Markdown, oldest first.

**Changes in v0.53:**
- F4.2a: `CommentsApi` gains `editComment` (PATCH with `expected_revision`; a same-body re-save is a 200 with no write, so a lost response can be retried) and `listCommentRevisions` (oldest first, public).

**Changes in v0.52:**
- F4.1b: a visible comment's body renders as Markdown (`Markdown.tsx`: GFM plus `remark-breaks`, an element allowlist, every URL through `safeHref`, rejected links and images as text, headings as bold paragraphs so comments add nothing to the page outline, footnotes degraded to text without ids). Raw HTML stays literal text, as in the server's previews. Placeholders, previews, names and labels stay plain text. The demo seed is unwrapped to one line per paragraph (D41). The genome chunk grows by about 50 KiB gzip; the shell is unchanged.

**Changes in v0.51:**
- F4.1a: `react-markdown` 10.1.0, `remark-gfm` 4.0.1 and `remark-breaks` 4.0.0 added (exact pins, all MIT); the link allowlist (`safeHref`: absolute `http`, `https`, `mailto` only, parsed by the browser's URL parser) with table-driven tests. D41 records the maintainer's rendering decisions.

**Changes in v0.50:**
- F3.11: e2e for reading: a signed-out visitor reads a thread from a marker, the in-view list and a permalink, with "Sign in to reply" leading back; a deleted user's comment keeps its body under "deleted user" in the list, the hover preview and the thread; a comment hidden with the real CLI (`comment hide`) shows `[removed by a moderator]` with the reply still readable, and a thread whose only comment is hidden disappears from the list and the markers. Passes on Chromium, Firefox and WebKit. F3 is complete.

**Changes in v0.49:**
- F3.10: the e2e create flows (rubber band, right-click on exon, minus-strand exon, intron and gene label, the "New comment…" dialog, signed-out "Sign in to comment" and the started comment coming back after sign-in) pass on Chromium, Firefox and WebKit, each project on its own stack. Console problems in e2e carry their source location; the navigation-abort noise each browser reports (Firefox's bare "Error" from a JBrowse chunk, WebKit's cancelled module and fetch wording) is filtered by shape and source, never by a bare word.

**Changes in v0.48:**
- F3.12: the Comments panel lists either the comments in view or all comments on the genome (FR17), newest activity first, 50 at a time with "Load more" (the `listThreads` cursor). A thread that gets a reply while someone pages moves before the cursor and is skipped until the list is shown again (the keyset trade-off, §4); an expired or rejected cursor starts the list again from the top. The list loads fresh each time it is shown.

**Changes in v0.47:**
- F3.6: reply and delete. A signed-in reader replies under the thread (same client-id and retry rules as a new thread); signed-out readers see "Sign in to reply". An author deletes a visible comment of their own after an inline confirm; the thread refetches, showing `[deleted]` when others follow, or "This thread has been removed." when it was the last. While a thread refetches after a write, the previous one stays on screen (marked busy), so messages, focus and typed text survive; a failed refetch keeps it with a Retry. A reply 410 is told apart by the refetch: the thread gone, or the reply itself removed by a moderator (the text is then cleared, so a resubmit can't duplicate it). A 401 on any write keeps the typed reply through sign-in; a sign-out, account deletion or password reset clears kept drafts, so the next person in that tab doesn't see them.

**Changes in v0.46:**
- F3.8: a "New comment…" button in the Comments panel opens the form with a Location field (`ref:start..end`, `ref:start-end`, or `ref:pos` for one base; 1-based, commas allowed, aliases resolve to the canonical name). It is checked as the server does (a known sequence, 1 ≤ start ≤ end ≤ its length) before anything is sent, with a message naming the problem. The rubber band fills the same field. Editing the location after a failed post takes a new client id, as editing the text does.

**Changes in v0.45:**
- F3.5: right-clicking a feature on an annotation track adds "Comment on this exon / intron / transcript / gene" after JBrowse's own items. The menu offers only claims the server accepts (D37): a transcript is a feature with a parent and exon children; a gene is a top-level feature of a type the server indexes; exon and intron need exon children and a strand, and come from the clicked base (`pxToBp` on the right-click's offset in the tracks area) against the de-duplicated, sorted exons, an intron being the gap between consecutive exons. GFF ids outside `[!-~]{1,255}` get no items. A keyboard-opened menu has no click point and offers only the transcript or gene. The form shows the claim (part, GFF id, location); the label comes from the server after posting.

**Changes in v0.44:**
- F3.4b: "Comment on this range" in JBrowse's selection menu (after a drag on the ruler) opens the new-thread form with the exact selection; a selection across two sequences shows the item disabled ("Select within one sequence"). After a successful post the app opens the new thread and refreshes: the summary cache is cleared, the comments track reloads, and the in-view list and the open thread fetch again.

**Changes in v0.43:**
- F3.4a: the new-thread form and write plumbing (no entry point yet; the rubber band comes in F3.4b). Body rules are checked in the browser as `CommentBody` does on the server. Each draft gets a client id: a retry of the same text reuses it (so a lost response replays as 200, never a second thread), an edit after a failure or a 409/410 gets a new one. A signed-out visitor sees "Sign in to comment"; the started comment is kept in `sessionStorage` (one slot, up to an hour) through sign-in, and through a 401, and comes back on the same genome. While a draft is open it stays in the panel; a thread opened meanwhile waits behind it, with a notice.

**Changes in v0.42:**
- F3.9: hovering a thread marker shows a preview next to the pointer (feature label, preview, author, count) as plain text, from the app's own summary cache; JBrowse passes only the marker's id (D39). The preview hides when the pointer moves off the comments track (JBrowse does not always report leaving a marker), leaves the view, or the wheel moves the view. It is a visual aid only; the in-view list is the keyboard and screen-reader path.

**Changes in v0.41:**
- F3.7: the permalink `/t/{id}` loads the thread and replaces itself with `/?assembly=…&loc=…&thread=…`, so Back skips it (routes in §4.4).

**Changes in v0.40:**
- F3.3b: with no thread open, the Comments panel lists the comments in view: one `/markers` request per settled region (the same debounce as the URL), aborted when the view moves on. Each entry is a button showing the feature label, the preview, the author and the count, and opens the thread; it is the keyboard and screen-reader path to the canvas-only markers. When the server answers with bins: "{n} comments in view. Zoom in to list them." While the next region loads, the previous list stays (marked busy), so it doesn't jump and focus is kept.

**Changes in v0.39:**
- F3.3a: a Comments panel to the right of the genome view, always shown. `?thread=<id>` opens a thread in it, read-only: heading (the feature label, else the location), "Show in view", a permalink, and the comments oldest first as plain text, with `[deleted]` and `[removed by a moderator]` placeholders. Opening and closing push history, so Back closes the thread (routes in §4.4, D40).

**Changes in v0.38:**
- F3.1–F3.2b: the comments client module, marker data, and a "Comments" track on the genome view (a JBrowse plugin in `genome/commentsPlugin.ts`). Markers show the server's feature label and the comment count, or a count per bin when the server sends bins; a click opens the thread in the app (the panel comes in F3.3a), a bin click zooms to it. No user text ever enters JBrowse (D39). Each genome view gets its own marker adapter and frees its tracks' adapters when it unmounts (JBrowse 4.3.0 never frees its adapter cache, so each remount used to keep the previous view's whole state).

**Changes in v0.37:**
- F2.1b–d, F2.2a–b: session context and account menu, sign-in, sign-up, terms, reset-password and account pages, one-off notices (routes in §4.4).
- F2.1a: `GET /session` (always 200: `{user}` when the cookie is a live session, `{}` otherwise) so the app shell can show who is signed in without a 401 on every anonymous page load (browsers log 401 fetches as console errors). The accounts resource now also omits optional fields instead of printing `null` (§4.2, D35).

**Changes in v0.36:**
- F1: the genome view is the app's home page, with a genome switcher and gene search through JBrowse's location box; the URL carries the assembly and the place (routes in §4.4, search and URL sync in §11).
- F1.2c: NCBI alignment records (`cDNA_match` and the other SO match types) are hidden from the gene track by a filter in the API's JBrowse config, skipped by the gene index, and dropped by `import.sh`; one list (`AlignmentTypes`), with a test keeping `import.sh` in step.

**Changes in v0.35:**
- F1.1c: the genome view renders the real JBrowse 4.3.0 view, lazy-loaded from its own chunk, with main-thread RPC and a default session (reference sequence track, then the API's `default_track_ids`); §11 updated.

**Changes in v0.34:**
- F0.6: `check-all.sh e2e` and `audit`; CI runs the Chromium browser tests, a nightly workflow runs Firefox, WebKit and the npm audit.

**Changes in v0.33:**
- F0.5: the JBrowse probe (e2e only) confirmed the right-click rules on JBrowse 4.3.0: JBrowse gives the transcript or gene, never the exon, so §11 finds exon or intron from the click position.

**Changes in v0.32:**
- F0.4: the Playwright harness (§13, D29) boots a throwaway Compose stack per run on `https://localhost:8443`, with a tmpfs database, the tiny fixture and seeded users, and fails any test on a CSP violation.

**Changes in v0.31:**
- F0.3: nginx security headers (CSP with the WebAssembly additions, HSTS from `HSTS_MAX_AGE`), cache rules, dot-file 404s, a 128 KB body limit and a per-IP login limit (§6.4, §8).

**Changes in v0.30:**
- F0.2: the web image (nginx on Alpine, serving the built app and proxying `/api/`) is the Compose `web` service on `https://localhost`, with a self-signed certificate made at start unless `deploy/certs/` has `tls.crt` and `tls.key` (§3.1).

**Changes in v0.29:**
- F0.1: frontend tooling: ESLint flat config (typescript-eslint strict type-checked, react-hooks, react-refresh, Prettier last), Prettier, unit tests under `frontend/test/` (Vitest, jsdom per file), and `scripts/check-all.sh frontend` runs lint and format checks as well as typecheck, test and build.

**Changes in v0.28:**
- B6.2b: `genome-browser seed-demo` as built (§6.6): every registered assembly by default, the whole plan checked before any write, re-runs safe, and the seed design recorded as D38. The command and its `Main` wiring are in; `SiteUrl.threadLink` builds the printed permalinks.

**Changes in v0.27:**
- B6.2a: `cli` plans the demo seed (`genomebrowser.cli.demo`): a deterministic gene pick per scenario from the annotation index, a fixed script of fictional `@demo.test` users and Markdown threads, and a plan checked in full before any write (placeholders, allowed links, timelines, authorship, feature claims resolved as the API would). Not yet a command (B6.2b).

**Changes in v0.26:**
- B6.4c: the server verifies a thread's feature context (D37). `PUT /threads/{id}` takes `feature_context` as `{annotation_set_id, feature_id, part}`; the server finds the feature in the set's annotation index and computes the label (§4.3, §5.3). A mismatch is 400; an unreadable annotation file is 503 for requests with a feature context. Migration V5 clears feature contexts stored before and renames `feature_type` to `feature_part`.

**Changes in v0.25:**
- B6.4b: the API reads annotation files from `DATA_DIR` (§3.1), builds one annotation index per set on first use and warms them in the background at startup; it starts with no files present. Nothing uses the index yet (B6.4c).

**Changes in v0.24:**
- B6.4a: `domain` reads GFF3 lines into an annotation index and resolves a feature claim (set, feature id, part) to a label, numbering exons and introns from the 5′ end on both strands. Pure code, not yet used by the API (B6.4b, B6.4c).

**Changes in v0.23:**
- B6.1b: the D29 audit's HTTP-layer cases are tested, with an auth matrix (`AuthMatrixHttpSuite`) that has one row per operation in `openapi.yaml` and fails when an operation has none. Previews may hold raw HTML verbatim (§4.4), so the UI shows them as plain text (plan F3.9).

**Changes in v0.22:**
- B6.1a: a reply to a hidden or deleted thread is 410 even when its comment id is taken by different content (was 409; §4.3). The D29 audit's database-layer cases are now tested.

**Changes in v0.21:**
- B5.3: `/markers` previews are Markdown-stripped as built (§4.4, D27, D34, D36), with commonmark-java as the first pure library in `domain`.

**Changes in v0.20:**
- B5.2: `GET /comments/{cid}/revisions` as built (§4.3): a public read, one snapshot for all versions, and 410 for removed comments, even to their author.

**Changes in v0.19:**
- B5.1b: `PATCH /comments/{cid}` as built (§4.2, §4.3): the request `{body, expected_revision}`, the outcome order (403 before 410, same body is 200 with no write), and no rate limit. `revision` and `edited_at` are omitted when absent, as for the other optional comment fields.

**Changes in v0.18:**
- B5.1a: comment edits in the database (§5, §5.3, D28): `comment.revision` and `edited_at`, the append-only `comment_revision` history, the edit lock order and outcomes, and the create replay checks against the original body.

**Changes in v0.17:**
- B4.9: the thread list as built (§4.3, §5.1): cursor paging and its order, the 400 and 404 rules, and the trade-off when a thread moves to the front while someone pages.

**Changes in v0.16:**
- B4.7: CLI `comment hide` (§6.6, satisfies FR12) and `seed-e2e` as built: exit codes, the `E2E_SEED` guard, the JSON output, and the lock order for hide.

**Changes in v0.15:**
- B4.6: the per-user comment limit as built (§4.4); `PUT /threads/{id}` and `PUT /threads/{id}/comments/{cid}` answer 429 when it is reached.

**Changes in v0.14:**
- Marker query as built in B4.5 (§4.3, §5.1): the region clamping, half-open overlap, the 500-thread cap with at most 100 bins, `ThreadSummary` fields, and the stale-bins trade-off.

**Changes in v0.13:**
- Reply and comment delete as built in B4.4 (§4.3, §5.3): the status codes for `PUT /threads/{id}/comments/{cid}` and `DELETE /comments/{cid}`, and the lock order for comment writes.

**Changes in v0.12:**
- `GET` and `PUT /threads/{id}` as built in B4.3b (§4.2, §4.3): reads are public, a create needs a session, and the 200/201/409/410 rules with the definition of "same" (D35). Optional response fields in comments responses are omitted, never `null` (§4.2, D35).

**Changes in v0.11:**
- Comment tables as built in B4.2 (§5, §5.1, §5.3): feature context in four columns instead of `jsonb`, stored `preview` and `preview_author_id`, `anchor_version.thread_visible` kept by a trigger, and comment `seq`, `hidden_at` and `deleted_at`. Decision D34.

**Changes in v0.10:**
- Admin account commands as built in B3.3 (§6.6): `invite create`, `reset-link create`, `user list`, and their exit codes. Links are built from `SITE_URL` (§8).

**Changes in v0.9:**
- Session auth as built in B3.2a (§4.1, §4.2): cookie attributes, the Origin rule, `COOKIE_SECURE` and `ALLOWED_ORIGINS`, and guardrail's `Simple` auth mode (D33).

**Changes in v0.8:**
- The account tables (§5) match the B3.1 migration. `app_user` has only `active` and `deleted` (no `role`, `lab` or `banned`; v2), emails are lowercase ASCII `text` rather than `citext`, and deletion is irreversible.
- `DELETE /me` requires the current password. Invite and reset tokens travel in the URL fragment (§4.3, §8).
- Argon2id parameters are fixed (§4.1).

**Changes in v0.7:**
- The catalog data model (§5) matches the B2.2 migration: database-generated identities that are never exposed, a public annotation set slug, no `files` column, immutable sets.
- Import layout (§6.3): one shared `sequence/` directory per assembly plus one directory per annotation set. `manifest.tsv` is written last and marks a set complete. Registration is idempotent.
- `NotFound` moves to B2.4 (§4.2). nginx denies dot-files under `/data` (F0.3).

**Changes in v0.6:**
- One maintainer, with development done by AI agents. The "two weeks, one developer" framing, the time budget and the day-based build order (old §13) are removed; the plan is `docs/implementation-plan.md`.
- Scope moved to [P]: Markdown (D27, supersedes D16; FR16), comment edit with history (D28; FR15), thread list per assembly (FR17), coordinate-entry dialog (FR18), password change (FR19), *Aedes albopictus* with an assembly switcher (FR20), request IDs, request log and a DB-backed health check (NFR8). FR13 keeps only the [v2] parts.
- Thread panel: our own React side panel, not JBrowse's modal widget (D30).
- Test strategy and CI are in D29; the test list in old §13 moved there.

**Changes in v0.5:**
- Day-1 spike (section 12) passed with one partial: in JBrowse 4.3.0 widgets open as a modal, not a drawer. Sections 3.1, 8, 11 and 12 updated; the React side panel fallback works. JBrowse pinned to 4.3.0. CSP updated to what the spike ran under.

**Changes in v0.4:**
- API in Scala 2.13 (with `-Xsource:3`) on Cats Effect and http4s, replacing TypeScript (D24). The web app and plugin stay TypeScript.
- The API contract is a hand-written `openapi.yaml`: guardrail generates the Scala server, openapi-typescript the frontend types (D25).
- Database access with doobie; migrations as plain SQL run by Flyway on start.
- Admin CLI split: a shell script does the file processing, a Scala CLI does every database write (D26).
- Build plan: `docs/implementation-plan.md`.

**Changes in v0.3:**
- The prototype runs locally with Docker Compose and is shown by the maintainer. Server, domain, TLS, backups and monitoring move to a new stage **[H]**, triggered when the pilot lab wants hands-on access, or in v2.
- Decided: API in TypeScript (superseded in v0.4); mosquito genomes; comments under CC BY 4.0; genome-browser.net as the domain when hosting is needed (or a Let's Encrypt IP certificate if there's no domain yet); several annotation sets shown as separate tracks (D22).
- No open design items remain.

**Changes in v0.2:** JBrowse package pinned and coordinates confirmed; API conventions; one-sequence and strand rules; NCBI import steps; security and privacy details; implementation notes, spike checklist, build order and tests.

**Design horizon.** This document designs the public service the prototype grows into. The prototype is its first slice: the same schema, API, data layout and containers, run locally.

**Organisms.** Mosquito genomes (decided). Section 10 lists what would change if the pilot lab turns out to need human loci.

---

## 1. Requirements

### 1.1 Functional

| # | Requirement | Stage |
|---|---|---|
| FR1 | Search a gene by name or ID and jump to its region | [P] |
| FR2 | Browse from chromosome down to single bases, with transcripts and translation | [P] |
| FR3 | Comment markers appear as a track for the visible region; hovering shows a preview; clicking opens the thread | [P] |
| FR4 | Start a thread on any base range within one sequence (ruler drag or right-click on a feature), with an optional feature label | [P] |
| FR5 | Reply in a thread | [P] |
| FR6 | Authors can delete their own comments; deleted comments show as "[deleted]" if they have replies | [P] |
| FR7 | Every thread has a permanent link that opens the browser at its range with the thread open | [P] |
| FR8 | Reading works without an account | [P] |
| FR9 | Invite-only sign-up with email and password; sign-up terms state the CC BY 4.0 licence | [P] |
| FR10 | Admin imports an assembly and an annotation release with a CLI | [P] |
| FR11 | Users can delete their account; comments stay, author shown as "deleted user" | [P] |
| FR12 | Admin can hide a comment from the CLI (safety net before moderation exists) | [P] |
| FR13 | ORCID sign-in; mentions and notifications; moderation (report, hide, ban, approval queue for new accounts); public sign-up | [v2] |
| FR14 | Liftover of comments to a new assembly; scheduled annotation sync; user-uploaded tracks | [v2] |
| FR15 | Authors can edit their own comment; each edit is kept, the history is viewable, and an edited comment shows "edited" (D28) | [P] |
| FR16 | Comment text is Markdown with raw HTML off and a link-scheme allowlist (D27) | [P] |
| FR17 | Thread list per assembly, newest activity first, linking to each thread's permalink | [P] |
| FR18 | Start a thread from a coordinate-entry dialog, without dragging | [P] |
| FR19 | Signed-in users can change their password | [P] |
| FR20 | *Aedes albopictus* loaded alongside *Culex*, with an assembly switcher that remounts the view with the other assembly's config | [P] |

Resolving threads stays [v2] (not recommended for the prototype). Not in the prototype: outbound email (invites and password resets are links generated by the admin CLI).

### 1.2 Non-functional

| # | Requirement | Prototype [P], local | Hosted [H] / public service [v2] |
|---|---|---|---|
| NFR1 | Scale | One presenter, seed data, 1–2 assemblies | [H] ≤ 50 invited users. [v2] ≈ 10 assemblies, ≈ 5,000 registered users, a few hundred concurrent readers, ≈ 100 new comments/day (estimates, not data) |
| NFR2 | Latency | Not a target (local) | Comment markers for a region in < 300 ms for users in Asia, measured in the browser; server-side p95 < 50 ms |
| NFR3 | Availability | Not a target | 99.5% (≈ 3.6 h downtime per month); [v2] with automatic failover |
| NFR4 | Durability (max data loss, RPO) | Not a target: demo data is reproducible with `seed-demo` | [H] ≤ 5 min; [v2] under a second in a typical failure (async replication) |
| NFR5 | Recovery time (RTO) | Not a target | [H] manual, maintainer alerted, tested runbook, ≈ 1–2 h once started; [v2] minutes, automatic |
| NFR6 | Clients | Desktop browsers, current versions of Chrome, Firefox, Safari, Edge. No mobile layout | Same |
| NFR7 | Security and privacy | Same code paths as hosted (HTTPS locally, hashed passwords, sanitised output) | HLD §8: plus rate limits, APPI and GDPR; moderation, privacy policy before public sign-up |
| NFR8 | Operations | Request IDs; one request log line per request; `/health` pings the database (503 if it can't) | One maintainer. Alerts go to the maintainer; no on-call rota |
| NFR9 | Cost | None | **[H]** small (one server, domain, object storage). **[v2]** decided after pilot feedback; section 9 lists what each step adds |

---

## 2. Capacity estimates (at the v2 horizon)

All inputs are assumptions. The purpose is to find which resource matters, not to predict exact numbers.

| Quantity | Assumption | Result |
|---|---|---|
| Comment writes | 100/day | ≈ 0.001 writes/s on average. Even 100× bursts are trivial |
| Comment storage | ≈ 1 KB per comment including indexes | 36,500 comments ≈ 36 MB per year. The whole database fits in RAM |
| Marker queries | 300 peak readers, one navigation every 10 s, 2–5 marker requests per navigation (measured, mean 3.3; first assumed 1–2) | ≈ 100 requests/s at peak (150 at most), each one indexed range query of ≈ 0.45 KB |
| Genome file requests | Measured (below): nearby moves are served from the browser's cache; a jump to another sequence or a distant place is 1 range request of ≈ 260 KB (Culex) to ≈ 510 KB (Aedes). Planning figure: one such request every other navigation, ≈ 250 KB per navigation on average (first assumed 5 × 30 KB) | ≈ 15 requests/s, ≈ 7.5 MB/s (≈ 60 Mbit/s) at peak; ≈ 15 MB/s if every navigation is a jump |
| Monthly egress | Average concurrency 10% of peak (30 readers); plus ≈ 500 visits/day × ≈ 1 MB app bundle (measured 1.04 MB, first assumed 5 MB) and ≈ 0.4–1.1 MB of genome index on the first open | ≈ 2 TB/month genome data at the planning figure (0.4–4 TB between the measured mean of a local session and a jump every navigation) + ≈ 30 GB/month bundles and first opens |
| Genome files on disk | ≈ 10 assemblies at 0.5–1.4 Gb each, plus compressed annotations and search indexes | ≈ 15–20 GB |

**Conclusions**

- **CPU, RAM and database are not the constraint.** One small server handles the API and database load with a wide margin.
- **Outbound traffic is the only number worth watching.** Hetzner's Singapore plans include 0.5–5 TB of outbound traffic per month depending on the plan, with extra TB billed at $8.49 (Hetzner Singapore page, checked 2026-12-05). At ≈ 2 TB/month (measured in F5.2, below) the overage is a few dollars, so this is a cost item, not a design problem. The CDN [v2] moves most of it off the server.
- **Measured in the prototype (F5.2, 2026-12-17, Chromium 1280×720, anonymous, HTTP cache on, 50 kb windows; `npm run measure` in `frontend/`, three runs, stable):** over six moves (three pans, zoom out to 500 kb, zoom in elsewhere on the same sequence, jump to the second sequence), genome-file requests averaged 0.17 per navigation (at most 1): 43 KB mean and 257 KB maximum on Culex, 86 KB mean and 513 KB maximum on Aedes. All of it was the jump: pans and zooms near a place already read cost no genome request, because the first read covers about half a megabase. Markers were 2–5 requests per navigation (≈ 1.5 KB), and no other API calls. The first open costs ≈ 1.04 MB of app (262 requests) plus 0.38 MB (Culex) to 1.1 MB (Aedes) of genome index and first read. A six-step local session flatters the mean; a reader hopping between distant genes pays about one 260–510 KB read per hop, so the table plans for one every other navigation. The planning figure for outbound traffic rises from ≈ 1.3 to ≈ 2 TB/month.

---

## 3. Architecture

### 3.1 Prototype [P]: local

```
Developer's machine (Docker Compose)
┌────────────────────────────────────────────────────────────────┐
│  web (nginx)  https://localhost (self-signed or mkcert)        │
│   ├─ /            → web app bundle (React + JBrowse LGV + plugin)
│   ├─ /data/...    → genome files (FASTA, GFF3, indexes)        │
│   └─ /api/v1/...  → API service (Scala)                        │
│  API ─────────► PostgreSQL (Docker volume)                     │
│  Admin CLI (import, invites, seed-demo, …) ─► /data and DB     │
└────────────────────────────────────────────────────────────────┘
```

| Part | Choice | Notes |
|---|---|---|
| Process layout | Docker Compose: web (nginx, serves the built app from the image and `../data` read-only under `/data/`), api, postgres; the admin CLI runs as a one-off container with the import tools (samtools, htslib, JBrowse CLI) | The same images are used when hosted; only environment settings differ |
| API data mount | Compose mounts `../data` at `/data` read-only; the API reads `DATA_DIR` (default `/data`) for `<accession>/<set>/genes.gff.gz`, which needs the import's `manifest.tsv`. Each set's index is built on first use and kept; a failed read is not cached, so fixing the mount needs no restart. Startup logs one line per set and never fails on missing files | Sets are immutable (D4), so a cached index never goes stale |
| Local HTTPS | The `web` container serves HTTPS only, on `127.0.0.1:${WEB_PORT:-443}`. At start it uses `deploy/certs/tls.crt` and `tls.key` if both are present (mkcert files, optional), else generates a self-signed certificate for `localhost` valid 365 days (a warning is logged if only one file is present) | Same HTTPS origin as hosted, so `Secure` cookies behave as they will there. Each restart makes a new self-signed certificate, so the browser warns unless mkcert files are mounted |
| API | Scala 2.13 (`-Xsource:3`) on JDK 21: Cats Effect, http4s (Ember), circe, doobie; server code generated by guardrail from `openapi.yaml` | D24, D25 |
| Web app | React + `@jbrowse/react-linear-genome-view2`, **pinned to an exact version**: 4.3.0, the current stable major (v4; v5 is in beta under the `next` tag) | Stable release only; no beta in the prototype |
| Database | PostgreSQL 18 (image `postgres:18.7-trixie`, the newest major Flyway supports; same tag in tests and Compose), extension `btree_gist`; schema migrations as plain SQL files, run on start | Migration tool: Flyway, run by the API on start |
| Data safety | None beyond the Docker volume | Demo data is rebuilt with `import` + `seed-demo` |
| Machine | Needs ≈ 20 GB free disk for both mosquito assemblies and import scratch space | |

### 3.2 Hosted [H]: one server (when the lab wants hands-on access, or as the start of v2)

```
                         Internet (HTTPS)
                                │
┌──────────── one cloud server (proposal: Hetzner, Singapore) ─────────┐
│  same Docker Compose stack as 3.1, plus pgbackrest                    │
│  nginx: TLS from Let's Encrypt                                        │
└──────────────────────────────────────────────┬────────────────────────┘
                                               ▼
                         Object storage (proposal: Hetzner, EU; S3 API)
                         • pgBackRest repository, encrypted (base backups + WAL)
                         • copy of processed genome files
```

| Part | Choice | Notes |
|---|---|---|
| Server | One shared-CPU cloud server, ≈ 4 vCPU / 8 GB / 160 GB disk. Proposal: Hetzner Cloud, Singapore (nearest Hetzner region to Japan) | Decided when hosting is triggered; nothing else depends on the provider |
| Domain | genome-browser.net (checked free to register) | Register at this stage, not before |
| TLS | Let's Encrypt via nginx, HSTS on. **Without a domain**, Let's Encrypt also issues certificates for a bare IP address; these are always short-lived (≈ 6 days), so renewal must be automated | The IP option works for a short trial; links break if the server's IP changes |
| Backups | pgBackRest to object storage, repository encryption on | Section 7.1 |
| Monitoring | Section 8 | |

**Not an option: plain HTTP by IP.** Passwords would cross the network unencrypted, and `Secure` session cookies aren't sent over HTTP, so sign-in would break.

**Not recommended: exposing the maintainer's machine through a tunnel** for a multi-day trial. The lab works in Japan's daytime (UTC+9), which is night in Helsinki (UTC+2), so the machine would have to stay on and awake overnight; and real comments would sit on a laptop without backups.

### 3.3 Public service [v2]

```
             CDN ──► Object storage (genome files, app bundle)
              │
Users ────────┤
              └──► Load balancer ──► API ×2 ──► PostgreSQL primary ──async──► standby
                                       │                │                        │
                                outbox worker     WAL archive ◄── base backups from standby
                                                  (object storage)
                               etcd ×3 (2 DB servers + 1 small witness), managed by Patroni
```

- Genome files and the app bundle move to object storage behind a CDN. Their URLs are already immutable (section 6.4), so nothing else changes.
- Two API instances behind a load balancer. They are stateless: sessions and rate-limit counts live in PostgreSQL, and per-IP limits are applied in front of them (section 8).
- PostgreSQL: primary plus one **asynchronous** standby, with automatic failover (section 7.2).
- An **outbox worker** delivers events (notifications, later search indexing and liftover jobs) from the outbox table (section 5, D11).

---

## 4. API

REST over HTTPS, JSON, prefix `/api/v1`. **Coordinates in the API are 0-based, half-open**, the same as storage and the same as JBrowse 2 adapters, which return features with 0-based half-open positions (JBrowse 2 developer guide, custom adapters). Only the UI shows 1-based coordinates.

### 4.1 Authentication

- Session cookie `gb_session=<token>`. The token is 32 random bytes, base64url (43 characters); the `session` table stores only its SHA-256 digest. Attributes: `Path=/api` (keeps it off `/data`), `Max-Age=34560000` (400 days, Chrome's cap, so the server's idle expiry decides), `SameSite=Lax`, `HttpOnly`, and `Secure` unless `COOKIE_SECURE=false`.
- Clearing the cookie (logout, account deletion) sends `Max-Age=0` with an epoch `Expires`. Browsers honour `Max-Age` over `Expires`, so an `Expires`-only clear would leave the cookie in place.
- Sessions expire after 30 days without use. Expiry and `last_used_at` are written at most once an hour per session. Logging out deletes that session at once; deleting the account or (v2) banning deletes all of the user's sessions.
- A successful login rehashes the password if its hash uses outdated Argon2 parameters. The update applies only if the stored hash is still the one that was checked.
- Writes (POST, PUT, PATCH, DELETE) need exactly one `Origin` header that exactly matches an entry in `ALLOWED_ORIGINS`. This is checked before routing and before any database access; otherwise the response is 403 `forbidden`. This is CSRF protection on top of `SameSite`, and it also covers login. Browsers send `Origin` on these requests; other clients must add it.
- Environment: `COOKIE_SECURE` (default `true`) and `ALLOWED_ORIGINS` (comma-separated; the API defaults to `https://localhost`). Compose defaults `ALLOWED_ORIGINS` to `https://localhost` (the `web` service; browsers omit `:443` in `Origin`), so a write sent with any other origin gets 403. Set both in `deploy/.env` (see `.env.example`).
- Passwords hashed with Argon2id, m = 19456 KiB, t = 2, p = 1 (the OWASP baseline). Minimum 12 and maximum 256 code points after NFKC normalisation; no composition rules.

### 4.2 Conventions

- **Sequence names.** `seq` is the sequence name as it appears in the FASTA file (for NCBI assemblies, the RefSeq accession such as `NC_…`). The server also accepts any alias from the catalog. The comments adapter reports the catalog names as its refNames, so JBrowse passes the same names back.
- **Errors.** Every error body is the `ApiError` schema: `{"error": {"code": ErrorCode, "message": "…"}}`. `ErrorCode` and status: `invalid_request` 400, `unauthenticated` 401, `forbidden` 403, `not_found` 404, `conflict` 409, `gone` 410 (thread deleted), `rate_limited` 429 (with `Retry-After`), `internal` 500, `unavailable` 503.
- **Idempotent creates.** The client generates the UUID and sends `PUT`. If a row with that ID exists with the same origin (D35), the server returns 200 with the existing row; if it differs, 409.
- **Omitted, not null.** Optional response fields are left out when absent (`feature_context`, a placeholder's `body`, `author`, `revision` and `edited_at`, an unedited comment's `edited_at`, `next_cursor`), never sent as `null`. The comments and accounts resources do this (accounts since F2.1a, for `Session.user`): `ApiRoutes` overrides `defaultPrinter` with `dropNullValues`, because guardrail prints `None` as `null`, the response schemas are closed, and `nullable` breaks generation and lint (D35). A resource with optional response fields added later does the same.
- **Malformed path ids.** A path id that is not a UUID (or a query value of the wrong type) gets the unknown-route 404, which is not documented, because guardrail does not match the route.
- **Timestamps.** ISO 8601 in UTC.
- **Request IDs.** Every response carries an `X-Request-ID` header, set by middleware (B0.6) rather than declared per operation in the spec, and the request log line for each request includes it. Logs only; no metrics stack.
- **Shared OpenAPI components.** A component (schema, parameter, response, security scheme) is added together with the first operation that uses it, because the lint rejects unused components. Every operation states `security` explicitly (`[]` for public ones such as `/health`). Fixed shapes for later:
  - `securitySchemes.sessionCookie`: apiKey in cookie `gb_session` (B3.2). Required auth `security: [{sessionCookie: []}]`; optional auth `[{}, {sessionCookie: []}]`. Guardrail runs it with `authImplementation = Simple` (D33).
  - `parameters`: `AssemblyId` (path `asm`, the assembly accession, B2.4); `Cursor` (query `cursor`, opaque, B4.9).
  - `responses` (ApiError body): `NotFound` (B2.4); `BadRequest`, `Unauthorized` and `Forbidden` (B3.2a); `Conflict` (B3.2b); `TooManyRequests` with a `Retry-After` header (B3.2c); `Gone` (410, first used by `GET` and `PUT /threads/{id}`, B4.3b; also `PUT /threads/{id}/comments/{cid}`, B4.4).
  - Response headers such as `Set-Cookie` and `Retry-After` are declared inline with `required: true`. Guardrail drops `required` on a `$ref` to `components/headers`, which would make the generated field optional.

### 4.3 Endpoints

**Catalog and browser config**

| Method | Path | Purpose |
|---|---|---|
| GET | `/assemblies` | Organisms, assemblies, sequences (name, length, aliases), annotation sets |
| GET | `/assemblies/{asm}/jbrowse-config` | The `assembly` and `tracks` configuration for one embedded view, generated from the catalog. One track per annotation set (D22). The catalog is the single source of truth; nobody edits JBrowse config by hand. Switching assembly remounts the view with the other config |

Gene search (FR1) needs no API: JBrowse reads a static text-search index built at import time.

**Comments**

| Method | Path | Purpose |
|---|---|---|
| GET | `/assemblies/{asm}/markers?seq=&start=&end=` | Public read. `seq` is a sequence name or alias. Visible threads overlapping `[start, end)`, ordered by start, end and id. The region is clamped to the sequence (a negative start becomes 0; an end past the sequence end becomes its length), so a region empty after clamping has no threads. Ranges that only touch the region are excluded. Up to 500 threads: `{threads, bins: []}`. More: `{threads: [], bins}` with at most 100 equal-width bins, each thread counted in the bin of max(start, region start). Each thread is `ThreadSummary`: `{id, sequence, start, end, comment_count, created_at, last_activity_at, preview, author, feature_label?}`, where `preview` is the first visible comment as plain text (§4.4), `author` is `{display_name, deleted}` (`deleted user` for a deleted account), and `feature_label` is omitted when absent. 400 when start > end; 404 for an unknown assembly or sequence |
| GET | `/threads/{id}` | Thread, current anchor, feature context, comments oldest first. Public; with a session, `mine` marks the caller's visible comments (a missing or invalid cookie reads as anonymous). A deleted or hidden comment is a placeholder without `body` or `author`, shown only if a visible comment follows it. Deleted authors show as "deleted user". 404 for an unknown id; 410 if the thread is hidden or deleted |
| PUT | `/threads/{id}` | Create a thread with its opening comment: `{assembly, sequence, start, end, body, feature_context?}`. `feature_context` is `{annotation_set_id, feature_id, part}`: `feature_id` is the GFF3 ID of the gene (part `gene`) or of the transcript (parts `transcript`, `exon`, `intron`), and the thread's sequence and span must equal that part's span exactly. The server resolves the claim against the set's annotation index and computes the label (`gene G`, `transcript T (gene G)`, `exon n of …`, `intron n of …`; D37). Needs a session. The client sends the thread id; the server generates the opening comment's id. 201 when created; 200 when the same origin already exists (a repeated request); 400 `invalid_request` when the request names something that is not there or does not match: an unknown set, feature or sequence, a feature of the wrong kind, or a span that differs from the part (the message says which); 503 `unavailable` when the annotation file of a set named in `feature_context` can't be read, including on a repeat; 409 when the id is taken by a different origin; 410 when the thread is hidden or deleted, whatever the body. The 400 and 503 checks come first, so 410 and 409 apply to requests that pass them. "Same origin" means the same author, assembly, canonical sequence name (an alias resolves to the FASTA name), original span, exact body (no trimming or normalisation) and feature claim (set, feature id, part). The label is derived from those and not compared, so a later change of label wording doesn't turn a repeat into 409. Timestamps and ids are not compared |
| PUT | `/threads/{id}/comments/{cid}` | Reply. Needs a session. The client sends the comment id. 201 when created; 200 when the same author, thread and exact body already exist (a repeated request); 409 when the id is taken by different content; 410 when the thread is hidden or deleted (checked before the replay and conflict checks, so 410 wins over 409, as for `PUT /threads/{id}`), or a repeated request matches a removed comment in a visible thread; 404 for an unknown thread; 400 for body rules (§4.4) |
| DELETE | `/comments/{cid}` | Author deletes own comment (status → `deleted`). 204, and 204 again when repeated; 403 for another user's comment; 404 for an unknown id; 401 without a session |
| PATCH | `/comments/{cid}` | Author edits own comment: `{body, expected_revision}`. Needs a session; Origin-checked. 200 with the comment; a body equal to the current one is 200 with no write, whatever `expected_revision` says. 400 for body rules (§4.4) or `expected_revision` below 1; 401 without a session; 403 for another user's comment, checked before 410 so a non-author learns nothing about moderation; 404 for an unknown id; 409 when `expected_revision` is not the current revision (D28); 410 when the comment or its thread is removed. Not rate-limited (§4.4) |
| GET | `/comments/{cid}/revisions` | Public read; no session, and a cookie changes nothing. Edit history of a comment (D28): 200 with every version, oldest first, the current one last, each `{revision, body, created_at}` (`created_at` is when that version was written). All versions come from one statement, so they share one snapshot. 404 for an unknown id; 410 for a deleted or hidden comment, for everyone including the author, so removed history never leaks (a comment in a removed thread is itself removed, since thread status follows its comments) |
| GET | `/assemblies/{asm}/threads?cursor=` | Public read. Visible threads whose current anchor is on the assembly, newest activity first (`last_activity_at`, ties by id), 50 per page. Each item is `ThreadSummary`. `cursor` is opaque (last activity and id); `next_cursor` is omitted on the last page. A malformed cursor gets 400 `invalid_request` "Invalid cursor", checked before the assembly lookup; 404 for an unknown assembly. A thread replied to while someone pages moves to the front, so that reader won't see it on a later page |

**Accounts**

| Method | Path | Purpose |
|---|---|---|
| POST | `/signup` | `{invite_token, email, display_name, password, accept_terms}`. The email must match the invite's email; `accept_terms` covers the CC BY 4.0 licence |
| POST | `/login`, `/logout` | |
| GET | `/session` | Always 200: `{"user": Me}` for a live session, `{}` for none, an invalid or an expired cookie. No side effects; for the app shell (F2) |
| GET | `/me` | Current user |
| DELETE | `/me` | Delete account: anonymise (section 5.3). The body carries the current password; a wrong one gives 403 `forbidden` ("Current password is incorrect", as on `POST /me/password`) and counts toward the login limit |
| POST | `/me/password` | `{current_password, new_password}` → 204. Keeps the current session and ends the others; ends unused reset links; clears the email's login failures. A wrong current password is 403 `forbidden` "Current password is incorrect" and counts toward the login limit (429 when blocked); a policy failure is 400 and counts nothing |
| POST | `/password-reset` | `{reset_token, new_password}` → 204, no cookie; the admin CLI prints the link `/reset-password#token=…` in the prototype. Ends all the user's sessions and other unused reset links; clears login failures. Unknown, used, expired, malformed and deleted-user tokens give one identical 400; a policy failure is 400 and leaves the token usable |
| GET | `/health` | 200 if the API can query the database, 503 if not; used by the uptime check when hosted |

**Admin [P]: CLI only**, no admin UI: `import`, `invite create`, `reset-link create`, `user list`, `comment hide`, `seed-demo`.

### 4.4 Validation and limits

- `0 ≤ start < end ≤ sequence length` (length from the catalog). One sequence per thread: a selection that spans two displayed regions is rejected in the plugin with a message, and by the API.
- **Anchors have no strand.** A comment covers bases on the reference; the strand of a commented feature belongs in its feature label.
- Comment body: Markdown (D27), 1–10,000 characters. Stored as typed; rendered with raw HTML off and link schemes limited to `http`, `https` and `mailto`. `/markers` previews (`ThreadSummary.preview`, stored per D34) are plain text, produced by the server:
  - Markdown is removed: link and image text kept, link destinations dropped, code text kept, raw HTML kept as literal text, ordered-list numbers kept, table cells joined by spaces (rules in D27, library in D36).
  - Whitespace is collapsed, then the result is cut to 140 code points, ending in `…` when cut.
  - A body that strips to nothing (e.g. `---`) falls back to its raw text, so a visible thread always has a preview.
  - Known divergence: GFM footnotes are not modelled, so `[^1]` shows as `^1`. Invalid numeric entities become U+FFFD.
- Rate limits [H]: 20 new comments per rolling hour per user, counted from `comment` by author and `created_at` (threads and replies together; deleted and hidden comments still count). The check runs under the author's row lock, after the replay check, so replays, 409 and 410 never use or wait on the allowance; blocked writes get 429 `rate_limited` with `Retry-After` (B4.6). Comment edits are not counted and have no limit of their own in the prototype; revisit when hosted. 5 failed logins per 15 minutes per submitted email, whether or not an account exists (database) and per IP (nginx `limit_req`). Built in the prototype, harmless locally. Account writes share one lock order: the per-email advisory lock, then the `app_user` row, then `password_reset` rows. Login, change and reset re-check under those locks that the stored hash is still the one they verified, so a login can't outlive a password change and a change can't overwrite a reset. Cleanup of expired sessions and login failures skips rows locked elsewhere. Login throttle as built (B3.2c): each attempt with a well-formed email is recorded before the password check, under a per-email advisory lock, so parallel requests can't exceed the limit; the 6th attempt in the window gets 429 `rate_limited` with an integer `Retry-After` (seconds until the oldest counted failure leaves the window), runs no hash and records nothing, even with the right password; a successful login clears that email's failures. Inputs that can't be a stored email (domain rules: 3–254 printable ASCII, one `@`) skip the throttle and get the normal 401. Trade-offs: six simultaneous correct logins for one email trip the limit, and anyone can lock an email out for 15 minutes; the per-IP nginx limit [H] is the mitigation. Expired rows are pruned on each attempt, skipping rows locked by other transactions.
- Permalink: the web app route `/t/{thread_id}` loads the thread, moves the view to its range with some padding, and opens the thread panel (as built in F3.7: see the routes below).
- **Web app routes** (F1, as built; `react-router`, declarative mode):
  - `/`: the genome view. `?assembly=<accession>` picks the assembly; no value (or an empty one) means the first in catalog order (organism, then accession); an unknown accession shows a message and a link back to `/`.
  - `?loc=<ref>:<start>..<end>`: 1-based inclusive, as JBrowse's location box shows it. Commas and `-` as separator are accepted; reference aliases resolve to the canonical name; the end is clamped to the sequence. A location off the assembly opens the default view with a notice. Selecting a genome in the switcher pushes `?assembly=` with the `loc` last shown for that genome on this page, if any (F5.1c).
  - `/t/{id}` (F3.7): the shareable link to a thread. It loads the thread (a public read), then replaces itself in history with `/?assembly=<its assembly>&loc=<padded span>&thread=<id>`; the padding is the same as "Show in view" below, and the genome view clamps the end. A malformed id (no request) and 404 show "This thread does not exist.", 410 "This thread has been removed.", each with a link to `/`; other failures offer Retry. A thread whose assembly has left the catalog lands on the "not available" message, without the thread.
  - With no `thread`, the panel lists the comments in the visible region (F3.3b).
  - `&thread=<id>` (F3.3a): the thread open in the Comments panel. A marker click sets it and Close removes it, each as a new history entry (Back closes the thread); location updates keep it and the genome switcher drops it. A malformed or unknown id shows "This thread does not exist.", a removed thread "This thread has been removed.", and a thread on another assembly a link to its permalink. "Show in view" moves the view to the span plus its own length on each side (at least 1,000 bp in total), clamped to the sequence. The thread is fetched again when the viewer signs in or out.
  - `/signin?next=<path>` (F2.1c): sign-in; `next` is followed only if it is a same-site path that is not an auth page (compared as the router matches: any case, trailing slash). Empty fields are checked in the browser so they never spend a slot of nginx's login limit.
  - `/signup#invite=<token>` (F2.1d), as `invite create` prints it: sign-up; the token stays in the fragment (never sent to the server in the URL or a Referer) and is dropped from history on success. Field checks mirror the domain rules (Java `strip()` whitespace, emails lower-cased, NFC/NFKC code-point lengths).
  - `/reset-password#token=<token>` (F2.2a), as `reset-link create` prints it: one new-password field; on success the browser shows signed out at once (the server ended that account's sessions), re-checks `GET /session` (a visitor signed in as another account stays signed in), and lands on `/signin` with a notice. A bad, used or expired link says to ask an administrator for a new one.
  - `/account` (F2.2b): display name, email (shown only here) and member-since; change password (keeps this session, ends the others; a wrong current password is marked on its field and counts toward the per-email limit) and delete account (password plus a labelled "Delete my account" button, no dialog; lands on `/` with a one-off notice). Only a visitor who arrives without a session is redirected to sign-in; when the session ends on the page, the action that ended it navigates (sign out to `/`, a 401 to sign-in with "Your session has ended").
  - One-off notices travel in `location.state.notice`; a banner above the routes shows them once and removes them from the history entry, so a reload or Back does not repeat them (the sign-in page shows its own).
  - `/terms` (F2.1d): the draft terms (version `cc-by-4.0-v1`, the value of `Terms.CurrentVersion` that sign-up records; a test keeps them equal).
  - The header shows "Sign in" or the display name and a Sign out button (POST), from `GET /session` (F2.1a–b).
  - Any other path shows the not-found page. `/t/{id}` shows it until F3.7.

---

## 5. Data model (PostgreSQL)

Implements HLD §4. Columns abbreviated. All timestamps `timestamptz`.

```sql
organism       (id, scientific_name, taxon_id unique)
assembly       (id, organism_id, accession unique, name, source, created_at)  -- e.g. GCF_015732765.1
sequence       (id, assembly_id, ordinal, name, length, aliases text[])       -- RefSeq NC_… names plus chromosome names
annotation_set (id, assembly_id, slug, source, release, is_default bool, imported_at)  -- immutable

app_user (id, email text unique null, display_name null, password_hash null,
          status (active|deleted), terms_version, terms_accepted_at, created_at, deleted_at)
invite   (id, token_hash, email, expires_at, used_at, used_by)
password_reset (id, token_hash, user_id, expires_at, used_at)
session  (id_hash, user_id, created_at, last_used_at, expires_at)
login_failure (id, email_key, attempted_at)     -- rate limit; rows pruned after 15 min

thread (id uuid, created_by, created_at, last_activity_at,
        status (visible|hidden|deleted), comment_count, preview null, preview_author_id null,
        feature_set_id null, feature_id null, feature_part null, feature_label null)
anchor_version (id, thread_id, assembly_id, sequence_id, span int8range,
                method (original|liftover), created_at, is_current bool, thread_visible bool)
comment (id uuid, seq bigint identity, thread_id, author_id, body,
         revision int default 1, edited_at null,
         status (visible|hidden|deleted), created_at, hidden_at null, deleted_at null)
comment_revision (comment_id, revision, body, created_at, PK (comment_id, revision))  -- earlier versions only

outbox (id bigserial, event_type, payload jsonb, created_at, processed_at)   -- [v2]
```

The derived thread columns (`status`, `comment_count`, `preview`, `preview_author_id`, `last_activity_at`) are rewritten in the same transaction as each comment write (§5.3), so the marker query needs no aggregation. `comment.seq` orders a thread's comments and is never exposed.

Feature context is four columns, all or none, not `jsonb`: `feature_set_id` references `annotation_set`, and `feature_part` is CHECKed to `gene`, `transcript`, `exon` or `intron` (V5). Columns let threads be looked up by annotation set and feature without parsing JSON (index `thread_feature`). `anchor_thread_id` serves the status trigger, which the partial unique indexes can't.

`annotation_set.is_default` marks the set shown by default (D22); a partial unique index allows at most one per assembly.

Account rules in the schema (`V2__accounts.sql`): emails are lowercase printable ASCII `text` with a CHECK, not `citext`. Secrets (session ids, invite and reset tokens) are stored only as SHA-256 digests. An active user has every personal field and a deleted user has none. A trigger rejects any change to a deleted row. `role`, `lab`, `invite.created_by` and `banned` wait for v2.

`comment.revision` is 1 until the comment is edited, and `edited_at` is set iff `revision` > 1. `comment` holds the current text. `comment_revision` holds only the earlier versions: each edit copies the version it replaces into it, and a trigger makes the table append-only (D28). Each row's `created_at` is when that version was written.

### 5.1 The region query

```sql
CREATE INDEX anchor_region ON anchor_version
  USING gist (sequence_id, span) WHERE is_current AND thread_visible;   -- needs btree_gist

SELECT t.id, s.name, lower(a.span), upper(a.span), t.comment_count, t.created_at, t.last_activity_at,
       t.preview, u.status, u.display_name, t.feature_label
FROM anchor_version a
JOIN thread t ON t.id = a.thread_id
JOIN sequence s ON s.id = a.sequence_id
JOIN app_user u ON u.id = t.preview_author_id
WHERE a.is_current AND a.thread_visible AND a.sequence_id = $1
  AND a.span && int8range($2, $3)          -- overlap, half-open on both sides
ORDER BY lower(a.span), upper(a.span), t.id
LIMIT 501                                  -- one more than the cap: more means bins
```

- `thread_visible` replaces `t.status = 'visible'`: the filter reads a column on the anchor, so the index can cover it without a join (D34).
- PostgreSQL integer ranges are stored as `[start, end)`, which matches our coordinates exactly.
- `int8range` instead of `int4range`: it costs almost nothing and removes any limit on chromosome length.
- The thread list (`/assemblies/{asm}/threads`) pages by keyset on `(last_activity_at, id)`, served by the partial index `thread_activity`. It filters by assembly through the current anchor, so a small assembly beside a large one scans other assemblies' threads; fine at prototype scale.
- The bins query uses the same filter and groups by `(greatest(lower(span), $2) - $2) / width`, so each thread falls in the bin of max(start, region start).
- **Accepted trade-off:** the threads and the bins are two statements under READ COMMITTED, so a thread hidden or deleted between them can leave the bins slightly stale (even summing to fewer than 500).

### 5.2 Refinement of the HLD anchor rule

HLD: "the current anchor is the newest AnchorVersion". After a liftover [v2], a thread should still be visible on the **old** assembly too. So the rule here is: **at most one current anchor per (thread, assembly)**, enforced by a unique partial index on `(thread_id, assembly_id) WHERE is_current`. In the prototype every thread has exactly one anchor, so nothing changes yet.

### 5.3 Rules that live in the schema

- **Thread visibility:** a thread is shown while it has at least one visible comment. When its last visible comment is deleted or hidden, the thread becomes `hidden` if hidden comments remain and `deleted` otherwise; the trigger then hides its anchors.
- **Comment writes:** a reply, edit or delete locks the author's `app_user` row, then the thread row, then the comment row. Account writes never touch comment tables, so the two lock orders cannot form a cycle. After every comment write the derived columns below are recomputed under the thread lock. `last_activity_at` moves only when a new comment is added, not on delete or edit.
- **Comment edits:** an edit with the same body as the current one is a no-op (200, nothing written), whatever `expected_revision` says, so retries are safe. Otherwise a stale revision conflicts. Otherwise the replaced version is archived in `comment_revision` and the body is updated, with `revision` incremented and `edited_at` moved forward only. The preview may change; `last_activity_at` does not. Edits are not rate-limited in the prototype (maintainer decision; revisit when hosted). The create replays for threads and replies compare the original body (revision 1), so a replayed PUT still matches after an edit and PUT stays create-only.
- **Denormalised thread state:** `anchor_version.thread_visible` equals `thread.status = 'visible'` on every anchor of the thread. The trigger `thread_status_to_anchors` keeps it, and fires only when `status` changes. `status`, `comment_count`, `preview`, `preview_author_id` and `last_activity_at` are rewritten in the same transaction as each comment write, so they always agree with the comments. Display names are not copied: the author is joined at read time (D34).
- **Account deletion (FR11):** `DELETE /me` with the current password in the body; after the password check and a re-check under the per-email lock and the user row lock, in one transaction, clear `email`, `display_name` and `password_hash`; set `status = deleted` and `deleted_at`; delete the user's sessions, password resets and invites, and the login failures for the old email. The row stays, so `comment.author_id` still points to it and the UI shows "deleted user".
  - When hosted, personal data remains in **backups** until they expire (30 days, section 7) and in **logs** until they rotate (14 days, section 8). The privacy policy has to say so.
- **Feature context is verified by the server** [P] (D37): the API finds the feature in the set's annotation index (§6.3), checks the thread's sequence and span against the named part, and stores `feature_set_id`, `feature_id`, `feature_part` and the computed `feature_label` (§5). Annotation lives in files, not the database (HLD D5), so this check is in the API, not a schema constraint; the schema only limits `feature_part` to the four values. Clients never supply a label.
- **Catalog ids:** the `id` columns are database identities and never leave the server. The public ids are the accession and `annotation_set.slug`: a slug is unique per assembly, is the set's public id, its data directory name and `feature_context.annotation_set_id`, and is never `sequence`.
- **Catalog immutability:** an annotation set is written once; nothing updates or deletes it. `sequence.ordinal` keeps FASTA order. Alias uniqueness across an assembly is enforced by the domain, not the schema.
- **Outbox** [v2]: any write that must trigger something else (a mention, a notification) inserts an outbox row in the same transaction. A worker processes rows and marks them done; consumers must be idempotent, since a row can be delivered twice after a crash.

---

## 6. Key flows

### 6.1 Show a region

1. JBrowse asks each track's adapter for features in the visible blocks.
2. Gene and sequence tracks: byte-range GETs to `/data/...` (indexed FASTA, tabix-indexed GFF3).
3. Comment track: the plugin's adapter calls `GET /markers` for the region. If it receives bins, it draws a density row instead of individual markers.

### 6.2 Post a comment

1. The user selects a range (or right-clicks a feature); the plugin checks the selection is within one sequence, generates a UUID and sends `PUT /threads/{id}`.
2. The API checks session, range, any feature context (§4.3) and the rate limit, then inserts `thread`, `anchor_version` and `comment` in one transaction ([v2]: plus an outbox row).
3. The plugin makes the comment track fetch again (mechanism confirmed in the spike, section 12).
   - Locally and in [H] there's one database, so the author always sees their own comment.
   - In v2 **all reads go to the primary** as well. The load is tiny, and it means no one ever reads stale data from the async standby.

### 6.3 Import an assembly and annotation release [P]

A shell script (`import.sh`, in the CLI image) runs steps 1–5 and then calls the Scala CLI for step 6 (D26); any failure stops it before the catalog changes:

1. Download the FASTA, GFF3 and assembly report from NCBI and verify checksums.
2. FASTA: compress with bgzip and index with `samtools faidx`.
3. GFF3:
   - Drop the `region` features NCBI adds for each whole sequence; otherwise every chromosome shows up as one giant feature in the gene track.
   - Sort, bgzip and index with tabix.
   - Build the gene text-search index with the JBrowse CLI (`jbrowse text-index`).
4. Read sequence names and lengths from the FASTA index; read chromosome names (e.g. "1", "2", "3") from the NCBI assembly report and store them as aliases.
5. Write everything to new directories (layout below). A finished directory is never modified.
6. `cli register-assembly <set-dir>`: in one transaction, register the assembly, sequences and annotation set in the catalog. The first set on an assembly becomes its default. The CLI runs Flyway first, so an import needs no running API. Registration is idempotent: a registered set is reported and nothing is written. If registration fails, the files are kept and re-running the same command retries it.
7. [H] Upload the processed files to object storage (backup; CDN origin in v2).

Both prototype assemblies (*Culex* GCF_015732765.1 and *Aedes* AalbF5, GCF_035046485.1) come from NCBI RefSeq, so this one path covers both.

Layout (written by `import.sh`, read by the CLI and the config builder):

```
/data/<accession>/sequence/        genomic.fna.gz(.fai, .gzi)  aliases.txt  assembly.tsv  assembly_report.txt
/data/<accession>/<set-id>/        genes.gff.gz(.tbi)  trix/genes.gff.gz.ix(.ixx)  manifest.tsv
/data/.import.lock, /data/.import-tmp/   dot-files: import lock and scratch space, never served
```

- **Shared FASTA.** `sequence/` is shared by every annotation set of an assembly, so a second release copies only the annotation files.
- **Set id:** lowercase `<source>-<release>`, with each run of characters outside `[a-z0-9._]` replaced by `-` and the ends trimmed. `NCBI RefSeq` + `RS_2024_01` gives `ncbi-refseq-rs_2024_01`. It is unique per assembly and is also the folder name and the public annotation set id.
- **Track id:** `annotations-<set-id>`. JBrowse's text index bakes this id in, so the import and the config builder share the rule.
- **Manifests:** `aliases.txt` has one line per FASTA sequence, in index order: `name<TAB>alias…`. `assembly.tsv` and `manifest.tsv` are key-value TSV (the CLI image has no JSON tooling). `manifest.tsv` is written last, so its presence means the set is complete.
- **Read by the API:** the api mounts `/data` read-only (`DATA_DIR`, Compose `../data:/data:ro`) to check feature contexts. It reads a set's `genes.gff.gz` on first use and keeps the index in memory (sets are immutable), warming all sets in the background at startup; a missing or unreadable file gives 503 only for feature PUTs (D37).
- **Inputs:** `import.sh` accepts GCF accessions only. `--annotation-release` is required; `--annotation-source` defaults to `NCBI RefSeq`. `--mirror` selects the NCBI mirror (tests use a local copy of the fixture).

### 6.4 Caching genome files

Annotation sets are immutable (HLD D4) and every set gets its own directory, so a URL's content never changes. nginx serves `/data/` and `/assets/` with `Cache-Control: public, max-age=31536000, immutable`; the app shell (`/`) is `no-cache`. Imports are written once and never change in place, so the long lifetime is safe. Error responses carry no `Cache-Control`, so a 404 is never cached. Browsers re-use cached ranges on later visits, and in v2 the CDN can cache everything without an invalidation step. nginx answers 404 for dot-files and dot-directories under `/data/` (import locks and temp files), so their existence is not revealed.

### 6.5 Account deletion

`DELETE /me` → the anonymisation transaction in section 5.3 → the session cookie is cleared.

### 6.6 Account admin commands [P]

The Scala CLI (D26) runs these and prints one link on stdout: `invite create --email E` gives `${SITE_URL}/signup#invite=<token>`, and `reset-link create --email E` gives `${SITE_URL}/reset-password#token=<token>`. Both expire after 7 days. An invite is refused (exit 3) if an active account uses the email. A reset link is refused (exit 4) if none does; a new one replaces the account's unused reset link. Exit 2 is an invalid email and 1 a failure. `user list` prints users as TSV.

Moderation (B4.7): `comment hide --id <uuid>` hides one comment (FR12). It locks the thread row, then the comment row, and takes no user lock. That is a suffix of the comment-write order in §5.3 (user, thread, comment), so the two orders cannot form a cycle. The thread leaves the track when no visible comment is left (§5.3). Hiding a hidden comment is a no-op. Exit 0 hidden or already hidden; 1 failure; 2 invalid id; 3 the author deleted the comment, which stays deleted; 4 unknown id.

Test seeding (B4.7): `seed-e2e` creates two fixed users (alice and bob, `@e2e.test`) with generated passwords and sessions, and prints them as JSON on stdout. It refuses unless `E2E_SEED=1` is set (exit 2) and the database has no users, deleted ones included (exit 3). The check and the inserts run under a table lock, so two parallel runs cannot both seed. Exit 0 seeded; 1 failure. Compose never sets `E2E_SEED`.

Demo seeding (B6.2b): `seed-demo [--assembly ACC]... [--data-dir DIR]` fills each target assembly (default: every registered one) on its default annotation set. It adds six fictional `@demo.test` users, eight scenarios and about 30 comments per assembly, spread over the 28 days before the run. It reads each set's `genes.gff.gz` once (`--data-dir`, default `/data`; needs the import's `manifest.tsv`) and checks the whole plan (gene picks, script, every feature claim as the API would resolve it) before writing anything. Writes go through the API's services, so the invariants, the rate limit and the server-computed feature labels all apply. Demo accounts get random passwords that are never printed; `reset-link create` signs in as one. Re-runs are safe: ids are deterministic per accession and scenario, a re-run reports "already there" and changes nothing, and a half-finished run is completed. Each assembly has its own departed user, shown as "deleted user". Exit 0 seeded or already there; 1 failure (malformed file, plan error); 2 bad accession; 3 a demo id taken by different content, or a demo thread removed (the other scenarios are still seeded); 4 no assembly registered, unknown assembly, or missing annotation file or manifest. stdout has one TSV line per seeded thread, `<SITE_URL>/t/<id>\t<accession>\t<locus>\t<title>` (none for conflicted threads); stderr has each scenario's outcome and a summary per assembly. No guard variable (D38).

---

## 7. Durability and recovery

**[P] local:** none needed. The demo database is rebuilt from scratch with `import` and `seed-demo`. Everything below starts at [H].

### 7.1 Hosted [H]

- **Continuous WAL archiving** with pgBackRest to object storage (proposal: Hetzner Object Storage, EU).
  - `archive_timeout = 5 min`, which bounds data loss at about 5 minutes (NFR4).
  - Base backups: weekly full, daily differential. Retention: 30 days.
  - Repository encryption on (the backups hold personal data and sit with a third party); bucket private.
  - Why not 1 minute: PostgreSQL archives full 16 MB segments even when it closes them early. Worst case, uncompressed: 1 min ≈ 23 GB/day (≈ 0.7 TB/month of outbound traffic from Singapore to the EU); 5 min ≈ 4.6 GB/day (≈ 0.14 TB/month). Compression should cut both by a lot; measure once hosted (section 13).
- **Genome files:** copied to object storage at import time. They could also be rebuilt from NCBI, but a copy restores faster.
- **Recovery runbook** (practised once, right after hosting starts):
  1. Create a new server from the setup script.
  2. Restore PostgreSQL with pgBackRest to the latest point (or to a chosen time, to undo a bad delete or migration).
  3. Restore `/data/` from object storage.
  4. Point DNS at the new server.

### 7.2 Public service [v2]

- **Primary plus one asynchronous streaming standby** in the same region, plus the same WAL archive.
  - Typical data loss on failover: under a second (PostgreSQL docs put typical replication delay under one second if the standby keeps up).
  - The archive stays: replication copies a bad `DELETE` or migration to the standby within a second, so undoing one needs point-in-time recovery from the archive.
  - Base backups are taken from the standby, so the primary carries no backup load.
- **Automatic failover with Patroni**, using etcd on three nodes (both database servers plus one small witness), so a majority can always decide which server is primary.
  - Set Patroni's `maximum_lag_on_failover` so a standby that has fallen far behind isn't promoted automatically.
  - The API finds the primary through a floating IP moved by Patroni, or through a multi-host connection string (the PostgreSQL JDBC driver supports these with `targetServerType=primary`). Check when v2 starts.
- **Rejected for now:** synchronous replication. With one standby, writes stop when the standby is down; avoiding that needs two standbys (three database servers). Reconsider only if losing a second of comments in a rare failure becomes unacceptable.
- **Site failure is not covered by the standby** if the provider has one datacenter in the region. That's the case for Hetzner Singapore, so primary and standby would share a site. The EU archive still allows a restore elsewhere, at manual-recovery speed. Hetzner offers geo-redundant setups across its regions on request; consider it only if site-level availability becomes a requirement.

---

## 8. Security, privacy, operations

**Security** (built in [P], enforced the same way locally and when hosted)

- HTTPS only. `Strict-Transport-Security: max-age=${HSTS_MAX_AGE}` on every response: the web image defaults to 31536000 and Compose to 0 locally (which also clears a browser's stored HSTS). The web container refuses to start unless `HSTS_MAX_AGE` is a whole number of seconds. No `includeSubDomains` or `preload`.
- Response headers, set by nginx on every response (errors, 404s, 413, 429 and proxied API responses included): `Content-Security-Policy: default-src 'self'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'self' data:; worker-src 'none'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer` (thread URLs never leak to linked sites). `server_tokens off`.
- The CSP keeps scripts to the site itself (no JavaScript `eval`, no off-site connections). JBrowse's UI library (emotion) injects styles at runtime, so `style-src 'unsafe-inline'` is needed (nonces would not cover emotion's inserted `<style>` elements without extra work). JBrowse also uses a data-URI image, so `img-src 'self' data:`. Its bgzip/tabix decoder is WebAssembly, loaded from a `data:` URL: `'wasm-unsafe-eval'` lets the page compile it and `connect-src data:` lets it fetch the URL. The day-1 spike CSP lacked both because its files were uncompressed (`docs/spike-results.md` section 7). `worker-src 'none'` holds with main-thread RPC; web-worker rendering would need `worker-src 'self'` and `connect-src blob:`.
- Comment text is Markdown with raw HTML off and a link-scheme allowlist (D27); previews are plain text.
- Invite and reset tokens: random, stored hashed, single use, expire after 7 days. An invite works only for the email address it was issued to. They sit in the URL fragment (`/signup#invite=…`, `/reset-password#token=…`), so they never reach server logs or `Referer`.
- `SITE_URL` (CLI environment, default `https://localhost`) is the origin the printed links use. Set it in `deploy/.env` to the public origin the web app is served from.
- Rate limits as in section 4.4, plus a per-IP login limit in nginx: `POST /api/v1/login` (with or without a trailing slash) allows 10 a minute with a burst of 10. A blocked request gets 429 `rate_limited` with `Retry-After: 6`, in the same `ApiError` shape as the API's own 429. Local clients reach nginx from the Docker gateway address, so they share one bucket.
- Request bodies over 128 KB get 413 from nginx, as its own HTML page rather than the API's JSON error. Accepted because the largest valid request is under 60 KB.
- Dependency override in the CLI image: `@jbrowse/cli` 4.3.0 depends on `decompress` (≤ 4.2.1, no patched release; GHSA-mp2f-45pm-3cg9 critical, GHSA-h39j-r5qq-r9mm, GHSA-jwp9-9v96-94mx: archive extraction can write outside the target directory). `deploy/cli/jbrowse/package.json` overrides it with the maintained fork `npm:@xhmikosr/decompress@11.1.4` (also past GHSA-hrh2-vp3x-79xf). Only `jbrowse create`/`upgrade` extract archives; we run only `jbrowse text-index`, which never loads `decompress` and which the CLI smoke test exercises (so the fork itself is untested; it only matters for create/upgrade). If a jbrowse command fails with a `decompress` import error, this override is the first suspect; drop it once JBrowse ships a fix. Details in `deploy/cli/Dockerfile`.
- [H] PostgreSQL listens only inside the Docker network. SSH by key only; firewall allows ports 22, 80 and 443.

**Privacy** [H]

- As in HLD §8. Added here: 30-day backup retention and 14-day log retention define how long erased personal data can survive. IP addresses in logs count as personal data under GDPR.
- The privacy policy has to name where data is stored (proposal: Singapore for live data, the EU for backups).
- Sign-up terms state that comments are published under CC BY 4.0.

**Operations** [H]

| What | How | Alert |
|---|---|---|
| Site up | External uptime check of `/api/v1/health` every minute | Maintainer (push or email) |
| WAL archiving working | Check `pg_stat_archiver` (last failure, time since last archived segment) | Maintainer |
| Disk usage | > 80% | Maintainer |
| TLS certificate | < 14 days to expiry (< 2 days if using a short-lived IP certificate) | Maintainer |
| Marker latency | p95 of `/markers` from API logs | Weekly review |
| Restore | Restore drill when hosting starts, then monthly | — |

---

## 9. What each step adds (for the budget decision after feedback)

| Step | Adds | Buys |
|---|---|---|
| Local prototype [P] | Nothing | A demo the maintainer presents |
| Hosted [H] | 1 server + object storage + domain | The lab can use it themselves; RPO ≈ 5 min, manual recovery |
| Async standby + Patroni [v2] | +1 database server, +1 small witness | RPO < 1 s typical, automatic failover |
| Second API server + load balancer [v2] | +1 server, +1 load balancer | API survives one server failing; deploys without downtime |
| CDN for genome files [v2] | CDN service | Faster loading in Europe and the US; most egress leaves the server |
| Synchronous replication (not planned) | +1 more database server | Zero loss of acknowledged comments |

Prices aren't filled in: read them off the provider's current price list when the step is taken.

---

## 10. If the pilot lab needs human loci (not designed, only flagged)

The design is for mosquito genomes. If the demo shows the lab's interest is human DNA:

- **Genome:** human GRCh38 (≈ 3.1 Gb) instead of mosquito assemblies; the data layout and API don't change.
- **Data class:** comments about specific people's genotypes would be genetic data, which GDPR treats as a special category. Expect: no public read access, explicit consent and a legal basis, encryption and access logging, and a review of where it may be hosted. This would change sections 4.1, 7 and 8 substantially.

---

## 11. Implementation notes (plugin)

- **Embedding.** The genome view is a lazy-loaded chunk, so the app shell stays small (`npm run check:bundle` enforces the budget). It renders `@jbrowse/react-linear-genome-view2` with JBrowse's RPC on the main thread, passes the comments plugin in, and takes its config from `/assemblies/{asm}/jbrowse-config`. The default session shows the reference sequence track, then the API's `default_track_ids`.
- **Comment track.** A custom feature adapter (extends JBrowse's base feature adapter): `getRefNames` returns the catalog sequence names; `getFeatures(region)` calls `/markers` and emits one feature per thread, or density bins.
- **Ruler selection.** Adds "Comment on this range" to the LinearGenomeView rubber-band menu. If the selection covers more than one region, the item shows why it's unavailable instead.
- **Right-click on a feature.** Adds "Comment on this feature" to the feature track's context menu. The client sends the GFF3 ID of the gene or transcript, the part clicked (`gene`, `transcript`, `exon` or `intron`) and that part's span, and shows the label the server returns (e.g. "exon 3 of transcript XM_… (gene LOC…)"). The client builds no labels. JBrowse reports only the transcript or gene, so the exon or intron comes from the click position matched against the transcript's children (F0.5 probe; `docs/spike-results.md`).
  - **Exon numbers are computed by the server, from the transcript's 5′ end** (D37). On a minus-strand transcript, exon 1 is the rightmost exon. Numbering left to right on the screen gets every minus-strand label wrong, so the plugin must not number exons itself.
- **Thread panel.** Spike result: in `@jbrowse/react-linear-genome-view2` 4.3.0 a JBrowse widget opens as a modal (`ModalWidget` from `@jbrowse/embedded-core`), not a side drawer. The fallback works: an ordinary React panel in our app next to the view, fed by a store the menu handlers write to. Decided in D30: our own side panel, not the modal; see `docs/spike-results.md` section 4.
- **Search and URL sync (F1).** Gene search is JBrowse's own location box, fed by the config's text-search adapters: Enter resolves gene and transcript names and reference names and aliases; GFF IDs are found through the suggestion list only. The URL's `loc` follows the view 300 ms after it settles (history replace, other parameters kept); the view reads `loc` only when it mounts (a new assembly remounts it).
- **Coordinates in the UI.** Every displayed position is `start + 1 … end` (1-based, inclusive). Conversion happens in one helper used everywhere.

---

## 12. Spike checklist (go/no-go, done)

Each item is a yes/no on a dummy track with hard-coded data. If any of the first four is a no, stop and rethink D1 (embed JBrowse).

1. The plugin loads in the pinned embedded view.
2. A rubber-band menu item appears, and its handler receives the selected region(s) in 0-based coordinates.
3. A right-click menu item appears on a gene feature, and its handler receives the feature and its subfeatures.
4. A custom widget opens in the drawer with our React content (otherwise use the fallback panel in section 11). **Result: partial.** Widgets open as a modal in 4.3.0; the fallback panel works. See `docs/spike-results.md`.
5. A custom adapter fetches from a test endpoint, and the track can be made to fetch again after a write without reloading the page.
6. Gene name search works in the embedded view with a text index built by `jbrowse text-index`.
7. The app runs under the planned Content Security Policy (note which `style-src` / `worker-src` it needs).

---

## 13. Build order, tests, measurements

**Build order and tests.** The milestones and their "done when" gates are in `docs/implementation-plan.md`. The test layers and the critical cases are in D29. The browser tests live in `frontend/e2e/` and run against their own Compose project (`gb-e2e`), so they never touch the dev stack.

**When hosting is triggered [H]:** register the domain, create the server, deploy the same Compose stack with Let's Encrypt, set up pgBackRest and the uptime checks, run the restore drill, send invites.

**Measurements**

- [P] Bytes and requests per navigation: done in F5.2 (section 2), with `npm run measure` against a local stack.
- [H] Real monthly egress; daily WAL archive size with compression (lower `archive_timeout` if it's cheap); p95 latency of `/markers` from Japan.

---

## 14. Decisions (continuing HLD numbering)

| # | Decision | Alternatives | Why |
|---|---|---|---|
| D10 | [H] One server with continuous WAL archiving (pgBackRest → object storage). [v2] Primary + async standby + WAL archive, automatic failover with Patroni | Daily database dump (HLD v0.2); Kafka with tiered storage; synchronous replication | Archiving bounds loss to minutes at almost no cost; replication brings it under a second when v2 needs a second server anyway. Kafka's tiered storage only uploads completed segments, so a single broker has the same gap as WAL archiving, and closing it needs three brokers. Synchronous mode needs three database servers to avoid blocking writes |
| D11 | [v2] Events through an outbox table in PostgreSQL | Kafka or another broker | Same transaction as the write, no extra system. Revisit when many independent consumers read the same events at volume |
| D12 | Client-generated UUIDs for threads and comments, created with `PUT` | Server IDs plus an idempotency-key table | Retries can't create duplicates; nothing extra to store |
| D13 | Genome files at immutable, versioned paths with year-long caching | Mutable paths with cache invalidation | Follows from D4; makes the v2 CDN a configuration change |
| D14 | Zoomed-out marker queries return bins above 500 threads | Always return every thread | Keeps the response small at chromosome zoom |
| D15 | Sessions stored in PostgreSQL, cookie holds a random ID | Stateless tokens (JWT) | Logout, account deletion and bans take effect at once |
| D16 | **Superseded by D27.** Plain-text comments in the prototype | Markdown from the start | No sanitiser to get right yet; Markdown later |
| D17 | Admin actions (invites, resets, hiding a comment) through a CLI; no outbound email in the prototype | Admin UI, transactional email | One admin and a smaller auth surface to get right; invited users get their links from the CLI. An admin UI stays [v2] |
| D18 | `int8range` anchors, one current anchor per (thread, assembly) | `int4range`; a single current anchor per thread | No length limit; a thread stays visible on the old assembly after liftover |
| D19 | Embedded `@jbrowse/react-linear-genome-view2`, exact version pinned, current stable major | Latest beta; full JBrowse app | Stable API for the prototype; the embedded view is what HLD D1 assumes |
| D20 | Rate limits counted in PostgreSQL (per user) and nginx (per IP) | In-process counters; Redis | Works unchanged with two API instances in v2, no extra system |
| D21 | Anchors have no strand; one sequence per thread | Stranded anchors; multi-sequence anchors | A comment is about reference bases; strand belongs to the feature label. Multi-sequence ranges have no meaning on one assembly |
| D22 | Each annotation set is its own track labelled "source · release"; one default set per assembly is shown, the rest are in the track list | Merge sets into one track; show all by default | Sets are immutable and can disagree; separate tracks keep each source's models intact, and one default keeps the first view uncluttered |
| D23 | [P] Runs locally with Docker Compose and local HTTPS; hosting [H] is triggered when the lab wants hands-on access, otherwise in v2 | Host from the start | Keeps server, domain, backup and monitoring work out of the prototype until the lab wants to use it; the same containers deploy unchanged. Trade-off: a presented demo can't test whether scientists would actually post (HLD Risk 4) |
| D24 | API in Scala 2.13 (`-Xsource:3`) on Cats Effect + http4s, JDK 21 (replaces "API in TypeScript", v0.3) | TypeScript on Node.js; Scala 3 | The maintainer's stack. Scala 2.13 because guardrail (D25) only generates 2.13 code, and mixing 2.13 and Scala 3 builds of http4s/circe in one app clashes |
| D25 | Spec-first contract: hand-written `openapi.yaml`; guardrail generates the http4s server and a typed Scala test client; openapi-typescript generates the frontend types, and openapi-fetch makes the typed calls | Tapir (code-first); hand-written types on both sides | One contract across the Scala/TypeScript split; a change to the spec breaks the compile on whichever side is out of date; tests and the app use the same generated shapes |
| D26 | Admin CLI split: a shell script runs the file steps of an import (download, bgzip, faidx, tabix, text-index); a Scala CLI (`decline`) does every database write (register assembly, invites, reset links, user list, comment hide, seed-demo) | All in Scala; all in shell/TypeScript | The genomics tools are shell-native; the DB rules (ranges, token hashing, thread visibility) live once, in the Scala domain shared with the API |
| D27 | Comments are Markdown (GFM, via `react-markdown` and `remark-gfm`) with raw HTML disabled and link schemes limited to `http`, `https` and `mailto`; links get `rel="nofollow noopener"`. Raw text is stored. `/markers` previews are plain text, with Markdown stripped on the server by a pure function in `domain` (D36; rules in §4.4). CSP is the second layer | Plain text only (D16); allow HTML and sanitise it (DOMPurify) | With raw HTML never reaching the DOM there is nothing to sanitise, and the scheme allowlist blocks `javascript:` links. Supersedes D16 |
| D28 | Comment edit: `PATCH /comments/{cid}` with `{body, expected_revision}`; a stale revision returns 409, and an unchanged body returns 200 with no write, so retries are safe. The replaced version is copied into an immutable `comment_revision` row (earlier versions only; the current text stays in `comment`), and the history is read at `GET /comments/{cid}/revisions`, a public read that returns 410 for removed comments, even to their author. A deleted comment keeps its revisions, hidden. Edits don't move `last_activity_at` and aren't rate-limited in the prototype. `PUT` stays create-only, so D12 is unchanged | Edit through `PUT` (same ID with a different body is a 409 under D12); no edit history | An expected revision stops two edits silently overwriting each other, and idempotent create is unchanged. History keeps the record honest and lets the UI show "edited" |
| D29 | Test strategy and CI. Layers: domain munit and scalacheck properties; Testcontainers Postgres with doobie `check` on every query; in-process HTTP tests with the generated client, every exchange validated against `openapi.yaml`; CLI; `import.sh` in bats against a local NCBI mirror of `test/fixtures/tiny`; frontend Vitest and Testing Library with an injected fake API; Playwright e2e on the full Compose stack over HTTPS (about 10–15 golden paths). e2e asserts on DOM and API, never canvas pixels. Critical cases: single-base, last-base and touching ranges; exon numbering on both strands (domain, DB and HTTP tests, B6.4c); idempotent PUT (same → one row, different → 409); account deletion leaves no personal fields; only the author deletes; anonymous reads work and anonymous writes fail. GitHub Actions runs the same jobs as a local `check-all` script: on every PR, Chromium e2e; nightly, Firefox, WebKit and a dependency audit. Real Culex and Aedes imports and the bytes measurement run locally only. Each task passes the local check before its commit; CI must be green once `main` is pushed | Manual checks only; Cypress; MSW for component tests | Agent-written code needs checks at every layer, because the maintainer's review time is the scarce resource |
| D30 | The thread panel is our own React side panel next to the view, fed by a store the menu handlers write to, not JBrowse's `ModalWidget` | The JBrowse modal widget (the 4.3.0 default for widgets) | The modal covers the view and its markers, and our own DOM is simpler to test with Testing Library and Playwright. Spike evidence: `docs/spike-results.md` section 4 |
| D31 | Import layout: one `sequence/` directory per assembly shared by its annotation sets, plus one directory per set. The public set id is a slug from source and release; internal ids are never exposed | One directory per set with its own FASTA (v0.6 §6.3); bigint ids in URLs | A second release doesn't copy the genome. Deterministic folder names make a retry target the same directory. Private ids can change without breaking URLs |
| D32 | The CLI runs Flyway itself, and registration is idempotent. Failed registration is retried by re-running the same import command | The API runs migrations on start; registration as a separate manual step | Imports work with the API stopped, and a crash between writing files and registering loses nothing |
| D33 | Session auth: an opaque random token in an `HttpOnly` cookie, with only its SHA-256 stored in PostgreSQL (D15). Cookie auth uses guardrail's `authImplementation = Simple`, with one `Authenticator` adapter for all resources. Writes are also checked against an `Origin` allowlist before routing (§4.1) | Guardrail `Native` (auth context on every operation, public ones included); guardrail `Custom` (cannot type optional auth apart from required); `customExtraction` (synchronous, so it cannot query the database); an http4s auth library (TSec is unmaintained) | `Simple` types optional and required auth separately and lets the handler query the database. `Native` would put auth on public routes too. The Origin check covers login CSRF, which `SameSite` does not |
| D34 | Denormalised visibility and preview. `anchor_version.thread_visible` is kept by the trigger `thread_status_to_anchors`; `thread.preview` and `preview_author_id` are rewritten with the counters in the same transaction as each comment write. Display names stay joined at read time | Join `thread.status` in the region and bin queries (the planner chose a parallel seq scan of `thread` with a hash join) | Measured on 200k threads: a 2 Mb region with 1,000 threads takes 210 ms with the join and 6 ms without it; the whole chromosome with 100k visible threads takes ≈ 75 ms. Cost: the trigger. B5.3 changed the stored preview to the Markdown-stripped form; previews written before it keep the old form until their thread's next comment write, so recreate the local database if that matters. Chosen by the maintainer |
| D35 | Optional response fields are omitted when absent, never `null`. The comments resource prints with `dropNullValues` (a `defaultPrinter` override in `ApiRoutes`), scoped to those resources (accounts added in F2.1a) | `nullable: true` on the optional fields (with `allOf` `$ref`, guardrail generates duplicate nested classes and redocly fails with `nullable-type-sibling`); `null` values | Guardrail prints `None` as `null`, and the closed, non-nullable schemas reject it. Omitting the key keeps the schemas closed and the generated classes single. Scoped per resource (comments, accounts) because the JBrowse config passes free-form JSON where nulls may matter |
| D36 | `domain` may depend on pure libraries with no effects, I/O or database access. The first, and so far only, is commonmark-java 0.33.0 (BSD-2, no transitive dependencies; core plus the GFM tables, strikethrough and task-list-items extensions), used to strip Markdown from previews (D27, §4.4). Effect and DB libraries stay out of `domain` | A hand-written stripper, which keeps the rule but is ≈ 440 lines with known gaps (indented code, HTML blocks, the emphasis "rule of 3", link precedence, multi-line reference definitions); stripping in `db` or `api`, which would split a domain rule across layers | A maintained CommonMark parser matches what the UI renders and leaves less code for review (D29). Maintainer decision, 2026-12-07 |
| D37 | A thread's feature context is verified by the server. The client sends `{annotation_set_id, feature_id, part}` (`gene`, `transcript`, `exon`, `intron`); the server finds the feature in the set's annotation index, checks the thread's span against the part and computes the label. A mismatch is 400; an unreadable annotation file is 503 for requests with a feature context. The index is read from `/data` once per set and kept in memory | Client-supplied labels, kept as display-only user text; verifying later (when features are queryable server-side) | The maintainer did not want custom clients storing wrong labels or ids. One shared reader serves the API and `seed-demo` (B6.2), so seeded contexts pass the same check. Maintainer decision, 2026-12-09 |
| D38 | `seed-demo` (§6.6) fills assemblies by calling the API's own services with a scripted clock. Thread and comment ids are deterministic per accession and scenario (v3 UUIDs), so re-runs replay. Genes are picked from each default set's GFF by role and product preference, and `feature_id` is the GFF3 `ID`. Demo users are real accounts with random passwords that are never printed; sign-in is through `reset-link create`. No guard variable | SQL fixtures (faster, but they skip the invariants, triggers and rate limit the seed should exercise); a guard variable like `seed-e2e`'s `E2E_SEED`; printed demo passwords; accounts nobody can sign in to | Going through the services tests the real write paths and keeps feature labels server-computed (D37). Replays make the command safe to re-run. No printed credentials means nothing to leak. A guard would add a step to the three-command presenter setup, and the data is fictional. Maintainer decision, 2026-12-09 |
| D39 | No user-written text (comment bodies, previews, display names) ever enters a JBrowse feature or config. Marker features carry only ids, the span, the server's `feature_label` (computed from the annotation, D37), counts and a kind; previews and authors stay in the app's own summary cache and are shown by React as plain text. On the comments track JBrowse's tooltips are off and its "Show tooltips" menu item is removed, a marker click opens the app's panel instead of JBrowse's feature-details dialog, and the marker menu has only "Open thread" or "Zoom to bin" | Put previews in features and rely on JBrowse's tooltip; sanitise text before handing it to JBrowse | JBrowse 4.3.0 renders tooltips as HTML, turns URLs into links and shows every attribute in its feature dialog, so any user text there is an injection path we don't control. Keeping it out entirely is simpler to test (tests check the exact feature fields) than sanitising. Lead decision on the architect's design, 2026-12-11 (F3.2b) |
| D40 | The open thread is part of the genome view's URL (`/?assembly=…&loc=…&thread=<id>`), and the Comments panel is a right column that is always shown (with a hint, later the comments in view, when no thread is open). Opening and closing a thread push history entries. `/t/{id}` is the shareable link and redirects there (F3.7) | Keep `/t/{id}` in the address bar while a thread is open; show the panel only while a thread is open | Reload keeps both the place and the thread, and Back closes it, without a second route for the same view. A fixed column keeps the view's width, so the visible range and the URL don't shift when a thread opens, and the list in the panel is the keyboard path to the canvas-only markers. Maintainer decisions 1 and 3 on the F3 design, 2026-12-11 (F3.3a) |
| D41 | Comment rendering (refines D27): every newline in a comment is a line break (`remark-breaks`); only absolute `http`, `https` and `mailto` URLs become links, relative ones (`/t/…`) stay text; links open in a new tab with `rel="nofollow noopener noreferrer ugc"`, mailto links in place. The link allowlist is enforced only in the renderer: the server stores bodies as typed | Standard Markdown soft breaks (one newline is a space); allow same-site relative links; open links in the same tab | Writers expect what they type line by line; a copied permalink is already absolute; a new tab keeps the genome view and the open thread. The demo seed is unwrapped to one line per paragraph to suit line breaks. Maintainer decisions 1–3 on the F4 design, 2026-12-17 (F4.1) |

---

## 15. Open items

No open design items.

**Triggers** (decisions that wait for an event, not for more design):

- **Hosting [H]:** when the pilot lab wants to use it themselves. Then: register genome-browser.net, confirm the provider and region (proposal: Hetzner Singapore), follow section 13 "When hosting is triggered".
- **Budget for v2:** after pilot feedback (section 9).
- **Human loci:** only if the demo shows the lab needs them (section 10).

**Closed in v0.4**

- *API language:* Scala 2.13 on Cats Effect (D24), replacing TypeScript.
- *API contract and code generation:* OpenAPI + guardrail (D25).
- *Database library and migration tool:* doobie, Flyway.
- *Admin CLI language:* shell for file processing, Scala for DB writes (D26).

**Closed in v0.3**

- *API language:* TypeScript (D24), superseded in v0.4.
- *Domain:* genome-browser.net, free to register; registered at [H]. Without a domain, a short-lived Let's Encrypt IP certificate works for a short trial.
- *Mosquito or human DNA:* mosquito (decided).
- *Comment licence:* CC BY 4.0 (HLD §8).

**Closed in v0.2**

- *JBrowse 2 internal coordinates:* 0-based half-open, per the JBrowse 2 custom-adapter guide.
- *Does Hetzner Singapore have more than one independent site?* No: one datacenter per location, and Hetzner doesn't own its Singapore facility.
- *Bytes per navigation; WAL archive size:* measurements, not open questions (section 13).

## Sources checked

- PostgreSQL docs: continuous archiving (`archive_timeout`, early-closed segments are full size); log-shipping standby servers (async delay, synchronous commit, quorum); `pg_receivewal`.
- Hetzner: Singapore cloud page (0.5–5 TB included outbound traffic, $8.49 per extra TB); traffic docs; cloud locations docs (one datacenter per location, `sin-dc1`; no Hetzner-owned datacenter in Singapore); Object Storage pricing page (locations Falkenstein, Helsinki, Nuremberg).
- Let's Encrypt: IP address certificates generally available since January 2026; they must be short-lived (≈ 6 days).
- Apache Kafka: tiered storage docs and KAFKA-15047 (active segments are not copied to remote storage).
- JBrowse 2 docs: custom adapters (0-based half-open positions); widgets in the embedded linear genome view (4.3.0 shows them as a `ModalWidget` from `@jbrowse/embedded-core`, checked in the spike); embedded components (package `@jbrowse/react-linear-genome-view2`, `next` = v5 beta, `latest` = v4); storybook example of a rubber-band menu item added by a plugin.
- NCBI Gene / Ensembl Metazoa: *Aedes albopictus* RefSeq annotation RS_2024_01 is current on AalbF5 (GCF_035046485.1); the VectorBase genebuild for that assembly imports it.
