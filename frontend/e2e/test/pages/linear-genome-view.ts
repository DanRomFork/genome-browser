import { expect, type Locator, type Page } from '@playwright/test'

/** A highlight rectangle JBrowse draws over the hovered feature, in page coordinates (px). */
export interface Row {
  x: number
  y: number
  width: number
  height: number
  /** A gene rectangle spans the transcript rows above its label; a transcript contains no other row. */
  kind: 'gene' | 'transcript'
}

export interface Region {
  refName: string
  /** 0-based, half-open, like the API. */
  start: number
  end: number
}

type Rect = Omit<Row, 'kind'>

// JBrowse paints the hovered feature with this background; it is an internal detail the probe spec exists to watch.
const HIGHLIGHT = 'rgba(0, 0, 0, 0.2)'
// Transcript rows are about 10 px tall with a 2 px gap; stop scanning after this much empty space.
const GAP_LIMIT_PX = 20
// Smaller than a transcript row, so no row is stepped over. A hover in the gap between rows highlights the gene.
const SCAN_STEP_PX = 4

/**
 * DOM-only page object for an embedded JBrowse linear genome view. It uses test ids, roles and the hover
 * highlight, never JBrowse internals.
 *
 * JBrowse renders each track in blocks (about 800 px wide each) and draws one feature overlay per block, so
 * the overlay for a base position is the block that contains its x coordinate.
 */
export class LinearGenomeView {
  readonly page: Page
  /** The track (an index from the top, or a track id) that the overlay methods work on. */
  private readonly which: number | { trackId: string }

  /**
   * `track` is the index from the top (the probe page) or `{ trackId }` (the app, where index 0 is the sequence
   * track, which has no feature overlay). The id form matches `trackRenderingContainer-genome-view-<trackId>`.
   */
  constructor(page: Page, track: number | { trackId: string } = 0) {
    this.page = page
    this.which = track
  }

  private get trackLabel(): string {
    return typeof this.which === 'number' ? `index ${String(this.which)}` : this.which.trackId
  }

  get track(): Locator {
    return typeof this.which === 'number'
      ? this.page.getByTestId(/^trackRenderingContainer-/).nth(this.which)
      : this.page.getByTestId(`trackRenderingContainer-genome-view-${this.which.trackId}`)
  }

  /** The rendering container of a track by id, to check it is present. */
  trackById(trackId: string): Locator {
    return this.page.getByTestId(`trackRenderingContainer-genome-view-${trackId}`)
  }

  /** All overlay blocks of the track, left to right. */
  get overlays(): Locator {
    return this.track.getByTestId('canvas-feature-overlay')
  }

  get tracksContainer(): Locator {
    return this.page.getByTestId('tracksContainer')
  }

  get rubberband(): Locator {
    return this.page.getByTestId('rubberband_controls')
  }

  get locationBox(): Locator {
    return this.page.getByRole('combobox', { name: 'Search for location' })
  }

  async waitForFeatures(): Promise<void> {
    await this.overlays.first().waitFor({ state: 'visible' })
  }

  /** The displayed region, from the location box ("NC_000001.1:1..5,000", 1-based) as 0-based half-open. */
  async region(): Promise<Region> {
    const text = (await this.locationBox.inputValue()).trim()
    if ((text.match(/\.\./g) ?? []).length !== 1) {
      throw new Error(`expected a single displayed region, the location box shows '${text}'`)
    }
    const match = /^(\S+):([\d,]+)\.\.([\d,]+)$/.exec(text)
    if (!match?.[1] || !match[2] || !match[3]) throw new Error(`cannot parse the location '${text}'`)
    return {
      refName: match[1],
      start: Number(match[2].replaceAll(',', '')) - 1,
      end: Number(match[3].replaceAll(',', '')),
    }
  }

  /** Navigate with the location box ("NC_000001.1:2701..3700", 1-based) and wait until the blocks are drawn. */
  async goTo(location: string): Promise<void> {
    await this.locationBox.fill(location)
    await this.locationBox.press('Enter')
    const start1 = /:([\d,]+)\.\./.exec(location)?.[1]?.replaceAll(',', '')
    if (!start1) throw new Error(`cannot parse the location '${location}'`)
    await expect.poll(async () => (await this.region()).start).toBe(Number(start1) - 1)
    await this.waitForBlocks()
  }

  /** Type into the location box and press Enter; the caller waits for what it expects (region, suggestions). */
  async search(text: string): Promise<void> {
    await this.locationBox.fill(text)
    await this.locationBox.press('Enter')
  }

  /** The autocomplete suggestion (listbox option) with this name. */
  suggestion(name: string | RegExp): Locator {
    return this.page.getByRole('option', { name })
  }

  /** Poll until the displayed region satisfies the predicate. */
  async waitForRegion(pred: (region: Region) => boolean): Promise<Region> {
    let last: Region | undefined
    await expect
      .poll(async () => {
        try {
          last = await this.region()
        } catch {
          return false
        }
        return pred(last)
      })
      .toBe(true)
    if (!last) throw new Error('no region')
    return last
  }

  /** Wait until every drawn block overlaps the displayed region (old blocks gone) and is done drawing. */
  async waitForBlocks(): Promise<void> {
    // Blocks are aligned to their own grid, not to the view start: wait until every block on the page overlaps the
    // new region (old blocks gone) and is done drawing.
    await expect
      .poll(async () => {
        // The location box is empty while the view starts up (Firefox shows overlays a moment before it fills): not
        // ready yet, so poll again instead of failing.
        let region: Region
        try {
          region = await this.region()
        } catch {
          return false
        }
        const { start, end } = region
        const ids = await this.page.evaluate(() =>
          Array.from(document.querySelectorAll('[data-testid^="prerendered_canvas_"]')).map(
            (e) => e.getAttribute('data-testid') ?? '',
          ),
        )
        return (
          ids.length > 0 &&
          ids.every((id) => {
            const m = /:(\d+)\.\.(\d+)-\d+(_done)?$/.exec(id)
            return !!m?.[3] && Number(m[2]) > start && Number(m[1]) <= end
          })
        )
      })
      .toBe(true)
  }

  /** Page x of a base position (0-based), for a view showing one region across the tracks container. */
  async bpToX(bp: number): Promise<number> {
    const region = await this.region()
    const box = await this.tracksContainer.boundingBox()
    if (!box) throw new Error('tracks container is not visible')
    return box.x + ((bp - region.start) / (region.end - region.start)) * box.width
  }

  /** The overlay block whose horizontal extent contains the base position, with its box. */
  async overlayAt(
    bp: number,
  ): Promise<{ overlay: Locator; box: { x: number; y: number; width: number; height: number } }> {
    const x = await this.bpToX(bp)
    const count = await this.overlays.count()
    for (let i = 0; i < count; i++) {
      const overlay = this.overlays.nth(i)
      const box = await overlay.boundingBox()
      if (box && x >= box.x && x < box.x + box.width) return { overlay, box }
    }
    throw new Error(`no overlay block of track ${this.trackLabel} contains x=${String(x)} (bp ${String(bp)})`)
  }

  /** Pan by dragging the tracks container horizontally by `dx` pixels (positive drags content right, so the view moves left). */
  async pan(dx: number): Promise<void> {
    const box = await this.tracksContainer.boundingBox()
    if (!box) throw new Error('tracks container is not visible')
    const x = box.x + box.width / 2
    const y = box.y + box.height / 2
    await this.page.mouse.move(x, y)
    await this.page.mouse.down()
    await this.page.mouse.move(x + dx / 2, y, { steps: 5 })
    await this.page.mouse.move(x + dx, y, { steps: 5 })
    await this.page.mouse.up()
  }

  /** Drag on the rubber band from one base position to another; the rubber-band menu opens. */
  async dragSelect(fromBp: number, toBp: number): Promise<void> {
    const box = await this.rubberband.boundingBox()
    if (!box) throw new Error('rubber band is not visible')
    const y = box.y + box.height / 2
    await this.page.mouse.move(await this.bpToX(fromBp), y)
    await this.page.mouse.down()
    await this.page.mouse.move(await this.bpToX((fromBp + toBp) / 2), y, { steps: 5 })
    await this.page.mouse.move(await this.bpToX(toBp), y, { steps: 5 })
    await this.page.mouse.up()
  }

  /**
   * The highlight rectangles found by hovering down the block at a base position, top to bottom. Features
   * are laid out in rows, so the scan steps down in small increments, until a run of empty space follows the last rectangle. Rectangles that contain another one vertically are genes; the others are transcript rows.
   */
  async rowsAt(bp: number): Promise<Row[]> {
    const x = await this.bpToX(bp)
    const { overlay, box } = await this.overlayAt(bp)
    const found: Rect[] = []
    let lastHitBottom = -1
    for (let y = 1; y < box.height; y += SCAN_STEP_PX) {
      if (lastHitBottom >= 0 && y - lastHitBottom > GAP_LIMIT_PX) break
      await this.page.mouse.move(x, box.y + y)
      // Two animation frames let React apply the hover state; no fixed sleep.
      const hit = await overlay.evaluate(async (el, color) => {
        await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)))
        for (const d of Array.from(el.querySelectorAll('div'))) {
          if (getComputedStyle(d).backgroundColor !== color) continue
          const r = d.getBoundingClientRect()
          if (r.width > 0 && r.height > 0) {
            return { x: Math.round(r.x), y: Math.round(r.y), width: Math.round(r.width), height: Math.round(r.height) }
          }
        }
        return undefined
      }, HIGHLIGHT)
      if (!hit) continue
      if (!found.some((f) => f.y === hit.y && f.height === hit.height)) found.push(hit)
      lastHitBottom = Math.max(lastHitBottom, hit.y + hit.height - box.y)
    }
    return found.map((r) => {
      const containsOther = found.some(
        (o) => o !== r && o.y >= r.y && o.y + o.height <= r.y + r.height && o.height < r.height,
      )
      return { ...r, kind: containsOther ? ('gene' as const) : ('transcript' as const) }
    })
  }

  /** Right-click the i-th transcript row (top to bottom) at a base position. */
  async rightClickRow(bp: number, i: number): Promise<void> {
    const rows = (await this.rowsAt(bp)).filter((r) => r.kind === 'transcript')
    const row = rows.at(i)
    if (!row) throw new Error(`no transcript row ${String(i)} at ${String(bp)} (${String(rows.length)} found)`)
    await this.page.mouse.click(await this.bpToX(bp), row.y + row.height / 2, { button: 'right' })
  }

  /**
   * Right-click the label area of the first gene at a base position, just above its bottom edge. This relies
   * on JBrowse's hover rectangle for a gene including the label strip below its transcripts (observed in
   * 4.3.0); if a JBrowse bump changes that, this is the method that breaks.
   */
  async rightClickGeneLabel(bp: number): Promise<void> {
    const gene = (await this.rowsAt(bp)).find((r) => r.kind === 'gene')
    if (!gene) throw new Error(`no gene at ${String(bp)}`)
    await this.page.mouse.click(await this.bpToX(bp), gene.y + gene.height - 3, { button: 'right' })
  }

  menuItem(name: string | RegExp): Locator {
    return this.page.getByRole('menuitem', { name })
  }
}
