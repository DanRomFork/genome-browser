# Genome Browser: High-Level Design

Draft v0.7 · 2026-12-17 · Status: for review

Legend: **[P]** = in the prototype · **[v2]** = designed now, built later · **[open]** = undecided · **[H]** = when hosted

**Changes in v0.7:** the organisms table notes that the prototype imports *Culex quinquefasciatus* (GCF_015732765.1, implementation plan B2.8), not the *C. pipiens pallens* assembly listed.

**Changes in v0.6:** one maintainer, with development done by AI agents, replaces the "two weeks, one developer" framing (section 1, section 11, Risk 5). The time-based plan is replaced by a pointer to `docs/implementation-plan.md`. Scope: Markdown, comment editing with history, thread list, coordinate-entry dialog, password change, request logs and health check, and *Aedes albopictus* with an assembly switcher are now [P]. Decisions D27–D30 are in `docs/system-design.md`.

**Changes in v0.5:** the API service is written in Scala instead of TypeScript (system design D24); the build plan is in `docs/implementation-plan.md`.

**Changes in v0.4:** the prototype runs locally in containers; public hosting is decided when the pilot lab needs hands-on access, or in v2. Settled: mosquito genomes (Risk 1), CC BY 4.0 for comments, moderation deferred to v2, how several annotation sources appear. VEuPathDB comparison updated. No open design questions remain.

**Changes in v0.3:** daily backups replaced by continuous WAL archiving (details in `docs/system-design.md`, D10); *Aedes albopictus* assembly updated to AalbF5 (NCBI RefSeq); Hetzner Singapore traffic and datacenter facts filled in; answered open questions closed.

**Changes in v0.2:** prototype organisms set to the pilot lab's species (*Culex pipiens pallens*, *Aedes albopictus*); VEuPathDB comparison filled in; moderation approach; deleted users' comments stay; new risk about the pilot lab's research focus.

---

## 1. Purpose and scope

**Problem.** Labs find things about specific stretches of genome sequence and keep them to themselves. One reason is that there is no shared place to post them.

**Product.** A public genome browser. Anyone can browse genes down to single bases and read comments. Registered scientists can leave threaded comments anchored to any range of sequence.

**Operator.** One lab in Japan runs the site. Anyone can contribute; contributors own their comments, which are published under CC BY 4.0.

**Prototype goal.** A working demo for the pilot lab (the brief was "show us anything"). One maintainer; the code is written by AI agents, so the bottleneck is the maintainer's review and verification and outside feedback, not coding time. It runs on the maintainer's machine in containers and is shown by the maintainer. If the lab wants to try it themselves afterwards, it gets hosted then (section 7).

| In the prototype [P] | Later [v2] | Not planned |
|---|---|---|
| Mosquito assemblies of the pilot lab's species, one annotation release each | Automatic sync of annotation releases from sources | Editing gene models (that's what Apollo does) |
| Linear genome view in the standard gene style | Several releases side by side in the UI | Analysis pipelines |
| Threaded comments on any base range | Moving comments to a new assembly, with history | Storing patient or human-sample data |
| Reading without login | User-uploaded annotation tracks (BED/GFF) | Genome comparison (synteny) views |
| Invite-only sign-up, own accounts | ORCID sign-in, other SSO | |
| Runs locally (Docker Compose) | Public hosting; CDN in front of genome files | |
| Markdown in comments (no raw HTML); editing with history; thread list per assembly; coordinate-entry dialog; password change; request IDs, request log and health check with DB ping; *Aedes albopictus* with an assembly switcher | | |
| | Mentions, notifications, resolve, attachments | |
| | Moderation tools; public sign-up | |

## 2. Users and roles

- **Reader**: anonymous. Can browse and read comments. [P]
- **Contributor**: signed in. Can create threads and reply. [P]
- **Moderator**: can hide or delete comments and ban accounts. [v2]; must exist before public sign-up opens (see section 8).
- **Admin**: the operating lab. Loads assemblies and annotation releases, manages invites. [P], via scripts.

## 3. Core user journeys

1. **Find**: search a gene by name or ID and jump to its region. [P]
2. **Browse**: zoom from chromosome to gene, transcripts, exons, bases and translation. [P]
3. **Read**: comment markers show as a track; clicking one opens its thread in a side panel. [P]
4. **Comment**: drag across the ruler to select a range, or right-click a feature, then write. Replies go into the thread. [P]
5. **Load data**: an admin imports an assembly and an annotation release. [P] by hand with a script; [v2] as scheduled sync.

## 4. Domain model

```
Organism 1──* Assembly 1──* Sequence (chromosome / contig)
                  │
                  1──* AnnotationSet (one release from one source; immutable)
                          1──* Gene 1──* Transcript 1──* Exon / CDS

Thread 1──* AnchorVersion   (assembly, sequence, start, end, how: original | liftover, when)
Thread 1──* Comment         (author, body, created_at)
Thread 0..1 FeatureContext  (annotation set, feature ID, label such as "exon 3 of X"); a label, never the location
Thread: status = visible | hidden | deleted   (from the start, even before moderation exists)
User *──0..1 Lab (affiliation)
```

**Rules**

- **Comments are anchored to coordinates, not to genes or exons.** Gene names, exon numbers and IDs change between releases; coordinates on a given assembly don't.
- **The current anchor is the newest AnchorVersion.** Older versions are history. A new *annotation release* on the same assembly doesn't touch anchors; only FeatureContext gets refreshed. A new *assembly* adds a liftover version [v2]. (The system design refines this to one current anchor per thread *and assembly*, so a thread stays visible on the old assembly after liftover.)
- **Annotation sets are immutable.** A new release becomes a new set next to the old one. Several sources on one assembly are just several sets.
- **Several annotation sets on one assembly appear as separate tracks**, labelled "source · release" (e.g. "NCBI RefSeq · RS_2024_01"). The newest release of the assembly's main source is shown by default; the others are in the track list. [P] has one set per assembly, so this matters from v2.
- **Everything can overlap.** Genes, transcripts and comments are intervals; never assume a position belongs to only one feature.
- **Internal coordinates are 0-based, half-open.** Files are converted on import (GFF3 is 1-based, inclusive). The UI shows 1-based coordinates, as other browsers do.
- **Comments outlive their authors' accounts.** When a user deletes their account, their comments stay; the author is shown as "deleted user" (see section 8).

## 5. Architecture

```
                     ┌──────────────────── Browser ─────────────────────┐
                     │ Web app (React)                                  │
                     │  └─ JBrowse 2 linear genome view                 │
                     │      └─ Comments plugin                          │
                     │          • adapter → comments API (marker track) │
                     │          • ruler-selection and right-click items │
                     │          • thread panel (side panel, D30)        │
                     └───────┬───────────────────────────────┬──────────┘
          byte-range GETs    │                               │ JSON / HTTPS
                     ┌───────▼─────────┐            ┌────────▼─────────┐
                     │ Static genome   │            │ API service      │
                     │ files           │            │ comments, auth,  │
                     │ FASTA (indexed) │            │ data catalog     │
                     │ GFF3 (tabix)    │            └────────┬─────────┘
                     │ text-search idx │                     │
                     └───────▲─────────┘            ┌────────▼─────────┐
                             │ writes               │ PostgreSQL       │
                     ┌───────┴─────────┐  registers │ users, threads,  │
                     │ Import pipeline ├───────────►│ comments,        │
                     │ [P] CLI script  │            │ anchors, catalog │
                     │ [v2] sync job   │            └──────────────────┘
                     └─────────────────┘
```

| Component | What it does |
|---|---|
| **Web app plus JBrowse 2** | Draws genes in the standard style (exon boxes, intron lines, strand arrows, thick coding parts). JBrowse is embedded, not rebuilt. |
| **Comments plugin** | Shows comment markers as a track, adds "comment on this" to range selection and right-click menus, and opens a thread panel. Built on JBrowse's adapter and menu plugin APIs; the thread panel is our own React side panel (system design D30). |
| **Static genome files** | Assembly and annotation as indexed files that JBrowse reads in chunks over HTTP. No database involved. |
| **API service** | Comments (threads, replies, markers for a region), accounts and invites, and a catalog of which assemblies and annotation sets exist. Written in Scala (Cats Effect, http4s), spec-first from an OpenAPI file (system design D24–D25). |
| **PostgreSQL** | All live data. Anchors are stored as integer ranges with a range index, so "comments overlapping this region" is one indexed query. |
| **Import pipeline** | Downloads from the source, validates, sorts, compresses and indexes, builds the search index, and registers the set in the catalog. |
| **Auth** | [P] email and password, invite-only. [v2] ORCID (OAuth 2.0 / OpenID Connect; ORCID itself lets people sign in with institutional accounts) plus other SSO. |

## 6. Key flows

- **Show a region.** JBrowse fetches byte ranges of the FASTA and GFF3 files. The comments adapter calls the comments API for the visible region and draws markers.
- **Post a comment.** The user selects a range; the plugin sends the anchor, text and optional feature context; the API stores the thread and its first AnchorVersion; the marker track refreshes.
- **New annotation release.** It is imported as a new AnnotationSet and appears as a new track. Comments stay where they are; FeatureContext labels are recomputed by overlap [v2].
- **New assembly** [v2]. A liftover job writes a new AnchorVersion for each thread. Threads that can't be mapped are flagged "needs attention" and stay visible on the old assembly.

(Exact endpoints and flows are in `docs/system-design.md`.)

## 7. Data, storage, hosting

- **Genome data is static and read-only.** It scales by caching: served by nginx from disk; [v2] object storage plus a CDN so readers worldwide get nearby copies.
- **Live data is small.** Comments and accounts sit in one PostgreSQL database. Scale-ups, in order: caching reads, then read replicas. Multi-region only if real latency or availability numbers demand it.
- **Hosting.**
  - **[P]** On the maintainer's machine with Docker Compose. Nothing in the architecture depends on where it runs.
  - **When the pilot lab wants hands-on access, or in v2**: the same containers on one server, plus a domain and backups (system design §3.2 and §7). Current proposal: Hetzner Cloud in Singapore (the nearest Hetzner region to Japan), with continuous WAL archiving to Hetzner object storage, which exists only in EU regions.
  - Hetzner facts behind that proposal: Singapore plans include 0.5–5 TB of outbound traffic per month depending on the plan, and Hetzner has one datacenter in Singapore, so a standby there protects against a server failure, not a site failure.
  - Domain: genome-browser.net is free to register; register it when hosting is needed.

### Prototype organisms

The pilot lab's published work (Nagoya University, Graduate School of Medicine; PLOS ONE, press release 2017) uses two mosquito species. Load them in this order:

| Order | Species | Assembly | Size | Annotation source |
|---|---|---|---|---|
| 1 | *Culex pipiens pallens* (northern house mosquito) | NCBI RefSeq GCF_016801865.2, chromosome-level (3 chromosomes) | ≈0.56 Gb | NCBI RefSeq. The prototype imports *Culex quinquefasciatus* GCF_015732765.1 instead (implementation plan B2.8; `deploy/demo.sh import culex`) |
| 2 | *Aedes albopictus* (Asian tiger mosquito) | AalbF5, NCBI RefSeq GCF_035046485.1 (2024), chromosome-level | ≈1.34 Gb | NCBI RefSeq annotation release RS_2024_01. VectorBase's genebuild for this assembly imports the same RefSeq annotation |

*Culex* goes first: it's under half the size. Both assemblies and annotations come from NCBI RefSeq, so one import path covers both. Loading *Aedes* as well shows that the multi-assembly design works.

## 8. Cross-cutting concerns

- **Access.** Public read; writing requires an account; prototype sign-up is invite-only.
- **Moderation.**
  - *Prototype:* none. Invite-only sign-up makes that acceptable; the status field exists from the start, and the admin can hide a comment from the CLI.
  - *Before public sign-up [v2]:* the operating lab's staff moderate by default; a named person must own it before sign-up opens. Moderators handle spam, abuse, and personal or patient data posted by mistake. Scientific disagreement is handled with replies, not deletion.
  - *Proposed setup:* (1) the operating lab's staff act as moderators at first; (2) any reader can report a comment; (3) new accounts' first few comments wait for approval; (4) later, trusted long-standing contributors can be promoted to moderator.
- **Privacy and legal.** Accounts and signed comments are personal data: Japan's APPI applies for the operator, GDPR for EU users.
  - **Deleted accounts:** comments stay. Personal data (name, email, ORCID iD) is removed and the author is shown as "deleted user". Keeping the person's name after deletion would likely conflict with erasure rights.
  - **Content licence: CC BY 4.0.** Anyone can reuse comments with attribution, and the site keeps a lasting licence, so comments can stay after an account is deleted. The sign-up terms must say so.
  - **Also needed before public launch:** a privacy policy and a ban on posting patient or personal genetic data. Needs legal review.
- **Security.** HTTPS; hashed passwords; rate limits on writes; comment text sanitised before display (to prevent XSS).
- **Operations.** Request logs, an uptime check, and tested database restore, once hosted.

## 9. Key decisions

| # | Decision | Alternatives | Why |
|---|---|---|---|
| D1 | Embed JBrowse 2 and build comments as a plugin | Build our own renderer | Standard gene visuals for free. The plugin APIs cover data adapters, menus and side panels. Apollo is a JBrowse 2 plugin with a collaboration server, which shows the pattern works. |
| D2 | Anchor comments to assembly coordinates; features are context labels only | Anchor to gene/exon IDs | IDs and exon numbers change and are ambiguous between transcripts. |
| D3 | Internal coordinates 0-based, half-open | 1-based, inclusive | One convention avoids off-by-one errors; convert at the edges. |
| D4 | Annotation sets immutable and kept side by side | Overwrite on update | Old releases stay; several sources possible; history preserved. |
| D5 | [P] Annotation stays in indexed files, not in the database | Load all features into the DB | Zero ingestion code for the prototype; JBrowse reads the files directly. **Revisit** when server-side feature queries are needed (context refresh, liftover, search across organisms). |
| D6 | One region plus CDN | Multi-region from the start | Static data caches well; live data is small; multi-region DB is complexity without a current need. |
| D7 | PostgreSQL with range indexes for anchors | Specialised genomics store | Comment volume is small; overlap queries are a native index type. |
| D8 | Own accounts now, ORCID in v2 | ORCID-only | Fastest to build; ORCID adds verified researcher identity and credit later. |
| D9 | Comments stay when an account is deleted; author anonymised | Delete comments with the account | Threads stay readable; knowledge isn't lost. |

Decisions D10 onward are in `docs/system-design.md`.

## 10. Prior art and positioning

- **UCSC, Ensembl, JBrowse.** Share *views* (sessions, links), not discussions.
- **Apollo.** Collaborative *editing of gene models*; heavier than commenting.
- **VEuPathDB / VectorBase** (the main mosquito genomics resource):
  - **What its comments do:** users add comments on a **gene's record page**; the comments become searchable through site search. On some VEuPathDB sites (documented for TriTrypDB and PlasmoDB), gene comments are forwarded to curators, who may fold them into the official annotation.
  - **Ranges and threads:** VEuPathDB's 2026 update paper describes its comment system as gene-level comments on gene pages, now with AI-assisted summaries of user-supplied documents. Nothing found describes comments on arbitrary ranges or threaded replies. That's an absence of evidence, not a confirmed "no"; check by hand on VectorBase before the demo if the comparison matters there.
  - It also runs **Apollo** for community edits to gene models.

**How this service differs**

| | VEuPathDB comments | This service |
|---|---|---|
| Attached to | A gene (record page) | Any range of bases, inside or outside genes |
| Where | A page next to the browser | Inside the browser, at the exact position |
| Form | Notes, mainly as input for curators | Threaded discussion between scientists |
| Scope | VEuPathDB organisms | Any organism we load |
| Strength we lack | A path into the official annotation | n/a |

## 11. Prototype plan

The milestones and tasks are in `docs/implementation-plan.md`. This document does not schedule the work.

## 12. Risks

1. **The pilot lab may not work with mosquito genes.** Its published study genotypes **human** DNA recovered from mosquito blood meals (a forensic question). **Decision:** build for mosquito genomes. Ask at the demo whether mosquito genomes are what they'd comment on; if it's human loci, see system design §10.
2. **JBrowse plugin learning curve**: the spike passed with one partial (`docs/spike-results.md`); task F0.5 proves the drag and right-click mechanics in e2e.
3. **Overlap with VEuPathDB comments**: the demo needs a clear "why this, not VectorBase" (section 10).
4. **The sharing assumption is untested**: labs may hold back unpublished findings to avoid being scooped, regardless of tooling. A presented demo can't test this; hands-on use can. Ask at the demo.
5. **Maintainer review attention is the limit, not coding time.** Agents write code quickly; what runs short is the maintainer's review, verification of each task, and outside feedback. Mitigations: small tasks (one commit each, about 800 lines or less, each with its own "done when"), tests at every layer, and everything marked [v2] stays out.
6. **Moving comments to a new assembly is hard**: some regions don't map. This is [v2], and the AnchorVersion model is there so it doesn't need a redesign.

## 13. Questions for the pilot lab at the demo

No open design questions remain. These are for the lab:

- Are mosquito genomes what you'd comment on, or human loci? (Risk 1.)
- How do you share findings about specific regions today?
- Would you post before publication?
- What would you comment on first?
- Do you want to try it yourselves? (If yes, it gets hosted: section 7.)

**Closed in v0.4**

- *Mosquito or human DNA?* Decided: build for mosquito genomes; confirm at the demo.
- *Do VEuPathDB comments support arbitrary ranges or threads?* Its own 2026 description is gene-level comments on gene pages; no evidence of either. Section 10 updated.
- *Content licence:* CC BY 4.0.
- *Who moderates before public sign-up?* Deferred to v2; the operating lab's staff by default, with a named owner before sign-up opens.
- *How several annotation sources on one assembly appear:* separate tracks, newest release of the main source shown by default (section 4).

**Closed in v0.3**

- *Is AalbF2 still the current Aedes albopictus reference?* No. NCBI's current RefSeq annotation (RS_2024_01) is on AalbF5 (GCF_035046485.1), and VectorBase's genebuild for that assembly imports it.
- *Included traffic on Hetzner Singapore servers?* 0.5–5 TB of outbound traffic per month depending on the plan; extra traffic billed per TB.
