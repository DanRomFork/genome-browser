# Day-1 spike results

2026-12-05 · Phase 1 of `docs/implementation-plan.md`, checklist from `docs/system-design.md` §12.

**Verdict: go.** Items 1–3 and 5–7 are a yes. Item 4 is a partial: widgets open as a modal, not a drawer, and the fallback React panel works. D1 stands.

## Setup

- `@jbrowse/react-linear-genome-view2`, `@jbrowse/core`, `@jbrowse/plugin-linear-genome-view` **4.3.0** (v4 `latest`; v5 is the `next` beta), pinned exactly. React 19.3.1 works; JBrowse's only peer dependency is `react >=18`.
- `@jbrowse/mobx-state-tree` 5.6.0, `mobx` 6.15.3, `mobx-react` 9.2.1 pinned to the versions JBrowse uses, so there is one copy of each.
- Main-thread RPC (no web worker).
- Fixtures in `frontend/public/spike/`: two made-up contigs (ctgA 3000 bp, ctgB 1500 bp) and three genes, one on the minus strand, from `frontend/spike/make-fixtures.mjs` (`npm run spike:fixtures`). bgzip/tabix are deferred to the phase 2 CLI image; the spike uses the plain `Gff3Adapter`.
- Test endpoint: `/spike-api/features` (GET by overlap, POST), in-memory, served by a Vite plugin in dev and preview. Outside `openapi.yaml` on purpose: it is throwaway.
- Verified in Chrome against `npm run build` + `vite preview`, with the CSP sent as a response header.

## Results

| # | Item | Answer |
|---|---|---|
| 1 | Plugin loads in the pinned embedded view | Yes |
| 2 | Rubber-band menu item gets the region(s), 0-based | Yes |
| 3 | Right-click menu item on a gene gets the feature and subfeatures | Yes, with notes |
| 4 | Custom widget opens in the drawer | Partial: modal; fallback panel works |
| 5 | Custom adapter fetches and refetches after a write, no reload | Yes |
| 6 | Gene search with a `jbrowse text-index` index | Yes |
| 7 | Runs under the planned CSP | Yes, with `style-src 'unsafe-inline'` and `img-src data:` |

### 1. Plugin loads

`useCreateViewState({ ..., plugins: [SpikePlugin] })`. The plugin registers an adapter type and a widget type, and extends `LinearGenomeView` and `LinearBasicDisplay` through the `Core-extendPluggableElement` extension point. Sequence, genes and markers tracks all render.

**Gotcha:** a custom adapter whose config equals all its schema defaults is serialized as `{}` (JBrowse strips default-valued slots, `type` included), and fails with "could not determine adapter type". Give config slots a default that real configs never use (here `endpoint` defaults to `''`).

### 2. Rubber band

Override `rubberBandMenuItems()` and call `getSelectedRegions(leftOffset, rightOffset)`. A selection shown as `ctgA:419..906` returned `{ refName: 'ctgA', start: 418, end: 906 }`: 0-based half-open, the same convention as the API. A selection across two displayed regions returned two entries, each clipped to its sequence (`ctgA 2871–3000`, `ctgB 0–230`), so "spans two regions" can be detected from the array length.

The values observed were integers, but `getSelectedRegions` can return fractional bp at some zoom levels; the spike floors `start` and ceils `end` before using them, and phase 4 must do the same before sending them to the API.

### 3. Feature context menu

Override `contextMenuItems()` on `LinearBasicDisplay` and read `self.contextMenuFeature` while the menu is built (it is cleared when the menu closes).

- Right-clicking an exon of spkB delivered the **mRNA** (`type: 'mRNA'`, `name: 'spkB-RA'`), not the exon and not the gene. `parent()` gives the gene; `children()` gives exons and CDS.
- Children come in **ascending genomic order on both strands**. Exon numbering from the 5′ end (phase 4) must reverse the order on the minus strand.
- `id()` is an adapter-generated ID (`adp-…-ctgA-1-0`), not the GFF3 `ID` attribute. Use `get('name')` or the GFF attributes for labels.

### 4. Widget

`session.addWidget` + `showWidget` works and renders our React component, but in 4.3.0 the embedded view shows widgets in a **modal dialog** (`ModalWidget` from `@jbrowse/embedded-core`), not a side drawer. The fallback, an ordinary React panel beside the view fed by a MobX store that the menu handlers write to, works. A custom container that shows `session.visibleWidget` in a side column (option 4b in the spike design) was not tried; decide in phase 4 between the modal and our own panel.

### 5. Adapter and refetch

The adapter's `getFeatures` fetches `/spike-api/features?refName&start&end`. After a POST, calling `reload()` on the marker track's displays triggered new GETs and the new marker appeared. A React counter in the page kept its value, so there was no page reload. `clearAdapterCache()` was not needed.

**Note for phase 3:** JBrowse requests ranges past the end of the sequence (`end=5435` on a 3000 bp contig). `GET /markers` must accept or clamp them rather than reject them.

### 6. Gene search

`TrixTextSearchAdapter` in `aggregateTextSearchAdapters`, index built with `npx @jbrowse/cli@4.3.0 text-index --file genes.gff3 --fileId spike-genes`. Typing `spk` lists genes and transcripts; picking `spkC` moves the view to ctgB. `--fileId` must match the track ID. The generated `*_meta.json` holds an absolute local path and is deleted, not committed.

### 7. CSP

Policy that runs every flow above with no violations:

```
default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'self'; worker-src 'none'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'
```

- `style-src 'unsafe-inline'`: emotion (MUI) inserts `<style>` elements at runtime.
- `img-src data:`: JBrowse uses a data-URI image.
- No `unsafe-eval` needed.
- `worker-src 'none'` holds only with main-thread RPC. Web-worker rendering would need `worker-src 'self'`, `connect-src blob:` and a custom worker entry that registers our plugin; not needed for the prototype.
- The CSP must be checked on a production build; the Vite dev server injects inline scripts.

**Addendum, 2026-12-10 (F0.3):** this policy missed the WASM decoder. The spike used plain `Gff3Adapter` and an uncompressed FASTA, so it never loaded the bgzip decoder. With the real data path (`BgzipFastaAdapter`, `Gff3TabixAdapter`), the decoder's inlined `data:application/wasm` module was blocked and the gene and sequence tracks broke. The policy now adds `'wasm-unsafe-eval'` to `script-src` and `data:` to `connect-src`; no violations in Chromium, Firefox or WebKit. The current policy is in system design section 8.

## F0.5 probe

2026-12-10 · `frontend/probe/` and `frontend/e2e/test/probe.spec.ts`: JBrowse 4.3.0 in Chromium, Firefox and WebKit, against the real nginx headers and the tiny fixture (bgzip/tabix tracks).

- **CSP:** no violations with real JBrowse rendering of the bgzip/tabix tracks. The F0.3 policy holds unchanged.
- **Ids:** `feature.get('id')` is the GFF3 `ID` (e.g. `rna-XM_900001.1`). `feature.id()` is an internal id and differs.
- **Targets:** a right-click on a transcript row gives that mRNA, its parent gene and its child exons. A right-click just above the gene's bottom edge (the label strip) gives the gene, with no parent.
- **Exon or intron:** JBrowse never says which exon was clicked. Take the click coordinate (`view.pxToBp(clientX - tracksContainer.left)`) and match it against the transcript's children; at 5 bp/px this is within about 1 bp of the aim.
- **Child order:** children come in ascending start order on both strands. Minus-strand exon numbering must be computed, as the server does (D37).
- **Drag selection:** a drag aimed at 1000→2000 selected 996–1999. Selections are pixel-quantised, so show the exact range to the user before posting (F3).
- **Blocks:** JBrowse draws each track in blocks on its own grid (at 5 kb over 988 px, about 800 px and 187 px; blocks such as 1945..2916 and 2917..3888), each with its own `canvas-feature-overlay`. A feature crossing a block edge is drawn in each block, and hover highlights are per block.
- **Canary:** the probe at `/__probe/` exists only in the e2e stack. `dist-probe/` never reaches `dist/` or the production image. It stays as the upgrade check for the JBrowse pin.

## Follow-ups

- Docs: system design §11, §12 and "Sources checked" say "drawer widgets in the embedded LGV"; in 4.3.0 they are modal.
- Phase 2: nginx sends the policy above; add bgzip/tabix to the import.
- Phase 3: `/markers` tolerates ranges past the sequence end.
- Phase 4: modal vs own side panel; reverse exon order on the minus strand; floor/ceil selected regions. Remove the spike: `frontend/src/spike/`, `frontend/spike/`, `frontend/public/spike/`, the `App.tsx` swap, the `spikeApi()` plugin and preview CSP header in `vite.config.ts`, `spike/**` in `tsconfig.node.json`, the `spike:fixtures` script, `@types/node` (if nothing else needs it) and the `.gitattributes` line.
