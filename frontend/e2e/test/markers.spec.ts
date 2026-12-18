import type { Page } from '@playwright/test'
import { apiAs, createThread, deleteComment, type CreatedThread } from '../support/comments.ts'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

const ASSEMBLY = 'GCF_000000001.1'
const SEQUENCE = 'NC_000001.1'
// 0-based, half-open; the view below shows 501..2,500, so the marker sits inside it.
const THREAD = { assembly: ASSEMBLY, sequence: SEQUENCE, start: 1000, end: 1400 }
const URL_AT = `/?assembly=${ASSEMBLY}&loc=${SEQUENCE}:501..2500`
// A user text that must never reach the page's markup through a marker.
const HOSTILE = '<img src=x onerror="document.title=\'pwned\'"> [x](javascript:alert(1)) **bold**'

/** Asserts `absent` stays true for about 1.5 s, so something that opens a moment late is still caught. */
async function staysAbsent(absent: () => Promise<boolean>, what: string): Promise<void> {
  for (let i = 0; i < 10; i++) {
    expect(await absent(), what).toBe(true)
    await new Promise((resolve) => setTimeout(resolve, 150))
  }
}

const markers = (page: Page) => new LinearGenomeView(page, { trackId: 'comments' })

test.describe('comment markers', () => {
  test.describe.configure({ mode: 'serial' })
  let created: CreatedThread | undefined

  // One thread for the whole describe: writes are rate limited (see apiAs).
  test.beforeAll(async () => {
    const api = await apiAs('alice')
    created = await createThread(api, THREAD, HOSTILE)
    await api.dispose()
  })

  test.afterAll(async () => {
    if (!created) return
    const api = await apiAs('alice')
    await deleteComment(api, created.commentId)
    await api.dispose()
  })

  test('a thread is drawn on the comments track at its span, without a feature modal, and a click does no harm', async ({
    page,
    pageProblems,
  }) => {
    await page.goto(URL_AT)
    const view = markers(page)
    await view.waitForFeatures()
    await view.waitForBlocks()

    const rows = await view.rowsAt(1200)
    expect(rows.length).toBeGreaterThanOrEqual(1)
    const x0 = await view.bpToX(THREAD.start)
    const x1 = await view.bpToX(THREAD.end)
    const marker = rows[0]
    expect(Math.abs(marker.x - x0)).toBeLessThanOrEqual(6)
    expect(Math.abs(marker.x + marker.width - x1)).toBeLessThanOrEqual(15)

    // Click it: the comments panel shows the thread, and JBrowse's own feature modal never opens.
    await page.mouse.click(await view.bpToX(1200), marker.y + marker.height / 2)
    await staysAbsent(async () => (await page.getByRole('dialog').count()) === 0, 'a dialog opened after the click')
    await staysAbsent(
      async () => (await page.getByText('Feature details').count()) === 0,
      'JBrowse feature details opened after the click',
    )
    await staysAbsent(async () => (await page.title()) !== 'pwned', 'the title was changed by comment text')
    // The raw tag is in the panel as literal text, the javascript: link is plain text and **bold** is rendered
    // as Markdown; nothing was injected from the body.
    const panel = page.getByRole('complementary', { name: 'Comments' })
    await expect(panel.locator('.comment-body')).toHaveText('<img src=x onerror="document.title=\'pwned\'"> x bold')
    await expect(panel.locator('.comment-body strong')).toHaveText('bold')
    await staysAbsent(
      async () =>
        (await page.locator('img[src="x"]').count()) === 0 &&
        (await panel.locator('.comment-body img, .comment-body a').count()) === 0,
      'comment text became markup',
    )
    await page.waitForLoadState('load')
    expect(pageProblems).toEqual([])
  })

  test('the right-click menu of a marker offers only "Open thread"', async ({ page }) => {
    await page.goto(URL_AT)
    const view = markers(page)
    await view.waitForFeatures()
    await view.waitForBlocks()
    const row = (await view.rowsAt(1200))[0]
    await page.mouse.click(await view.bpToX(1200), row.y + row.height / 2, { button: 'right' })
    const items = page.getByRole('menuitem')
    await expect(items).toHaveCount(1)
    await expect(items.first()).toHaveText('Open thread')
    await staysAbsent(async () => (await page.getByRole('menuitem').count()) === 1, 'the menu changed after it opened')
    await staysAbsent(async () => (await page.getByRole('dialog').count()) === 0, 'a dialog opened with the menu')
  })

  test('an anonymous visitor sees the markers too', async ({ page }) => {
    // Anonymous: the seeded session cookie is dropped before the page loads.
    await page.context().clearCookies()
    await page.goto(URL_AT)
    const view = markers(page)
    await view.waitForFeatures()
    await view.waitForBlocks()
    expect((await view.rowsAt(1200)).length).toBeGreaterThanOrEqual(1)
    await expect(page.getByRole('navigation', { name: 'Account' }).getByRole('link', { name: 'Sign in' })).toBeVisible()
  })

  test('outside the thread span there is no marker row', async ({ page }) => {
    // Six hover scans down the track; on a slow runner (WebKit on CI) that exceeds the default 30 s.
    test.slow()
    // Positive control: in a view that contains the thread, the same scan finds its row, so an empty scan below means
    // something (not a page that never drew).
    await page.goto(URL_AT)
    const view = markers(page)
    await view.waitForFeatures()
    await view.waitForBlocks()
    expect((await view.rowsAt(1200)).length).toBeGreaterThanOrEqual(1)

    // Move to a view left of which the thread lies, and wait for its markers answer and the drawn blocks.
    const answered = page.waitForResponse((r) => r.url().includes('/markers?') && r.status() === 200)
    await view.goTo(`${SEQUENCE}:2001..4000`)
    await answered
    await view.waitForBlocks()
    // The thread (1,001..1,400) lies left of the view, but JBrowse also renders blocks beyond the edges (their number
    // depends on the browser's layout), so count what the visible part of the track shows, not the overlays in the DOM:
    // hovering across the view finds no highlight. A position no block holds an overlay for has no row either (an
    // empty track draws no overlay).
    for (const bp of [2200, 2600, 3000, 3400, 3800]) {
      const rows = await view.rowsAt(bp).catch((error: unknown) => {
        if (error instanceof Error && error.message.startsWith('no overlay block')) return []
        throw error
      })
      expect(rows, `rows at ${String(bp)}`).toEqual([])
    }
  })
})
