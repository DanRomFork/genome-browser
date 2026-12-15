import type { Page } from '@playwright/test'
import { apiAs, createThread, deleteComment, type CreatedThread } from '../support/comments.ts'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

const ASSEMBLY = 'GCF_000000001.1'
// Its own gap: NC_000002.1 1-based 401..500, apart from markers.spec (NC_000001.1) and permalink.spec (2,501..2,600).
const SEQUENCE = 'NC_000002.1'
const THREAD = { assembly: ASSEMBLY, sequence: SEQUENCE, start: 400, end: 500 }
const URL_AT = `/?assembly=${ASSEMBLY}&loc=${SEQUENCE}:1..1000`
const BODY = '<b>bold</b> <img src=x onerror="window.__xss=1"> https://evil.example'

const markers = (page: Page) => new LinearGenomeView(page, { trackId: 'comments' })

test.describe('marker hover preview', () => {
  test.setTimeout(120_000)
  let created: CreatedThread | undefined

  // One comment per browser project, as alice (writes are rate limited per user, see apiAs).
  test.beforeAll(async () => {
    const api = await apiAs('alice')
    created = await createThread(api, THREAD, BODY)
    await api.dispose()
  })

  test.afterAll(async () => {
    if (!created) return
    const api = await apiAs('alice')
    await deleteComment(api, created.commentId)
    await api.dispose()
  })

  test('hovering a marker shows its preview as literal text, and moving away hides it', async ({
    page,
    pageProblems,
  }) => {
    await page.goto(URL_AT)
    const view = markers(page)
    await view.waitForFeatures()
    await view.waitForBlocks()
    await expect(page.locator('[role="tooltip"].marker-preview')).toHaveCount(0)

    const row = (await view.rowsAt(450))[0]
    const x = await view.bpToX(450)
    const y = row.y + row.height / 2
    // The preview appears with the first pointer move after JBrowse reports the hover.
    await page.mouse.move(x, y)
    await page.mouse.move(x + 2, y + 1)
    const tip = page.locator('[role="tooltip"].marker-preview')
    await expect(tip).toBeVisible()
    await expect(tip).toContainText(BODY)
    await expect(tip).toContainText('1 comment')
    await expect(tip.locator('img, script, a, b')).toHaveCount(0)
    await expect(page.locator('img[src="x"]')).toHaveCount(0)
    expect(await page.evaluate(() => (window as unknown as { __xss?: number }).__xss)).toBeUndefined()

    // Along the same track to empty space: the preview goes.
    const away = await view.bpToX(800)
    await page.mouse.move(away, y)
    await page.mouse.move(away + 3, y)
    await expect(tip).toHaveCount(0)
    await page.mouse.move(0, 0)
    expect(pageProblems).toEqual([])
  })

  test('leaving the workspace hides the preview', async ({ page }) => {
    await page.goto(URL_AT)
    const view = markers(page)
    await view.waitForFeatures()
    await view.waitForBlocks()
    const row = (await view.rowsAt(450))[0]
    const x = await view.bpToX(450)
    const y = row.y + row.height / 2
    await page.mouse.move(x, y)
    await page.mouse.move(x + 2, y + 1)
    await expect(page.locator('[role="tooltip"].marker-preview')).toBeVisible()
    await page.mouse.move(x, 1)
    await expect(page.locator('[role="tooltip"].marker-preview')).toHaveCount(0)
  })

  test('moving up to another track hides the preview', async ({ page }) => {
    await page.goto(URL_AT)
    const view = markers(page)
    await view.waitForFeatures()
    await view.waitForBlocks()
    const row = (await view.rowsAt(450))[0]
    const x = await view.bpToX(450)
    const y = row.y + row.height / 2
    await page.mouse.move(x, y)
    await page.mouse.move(x + 2, y + 1)
    const tip = page.locator('[role="tooltip"].marker-preview')
    await expect(tip).toBeVisible()
    const box = await view.tracksContainer.boundingBox()
    if (!box) throw new Error('no tracks container')
    await page.mouse.move(x, box.y + 2)
    await page.mouse.move(x + 3, box.y + 2)
    await expect(tip).toHaveCount(0)
  })
})
