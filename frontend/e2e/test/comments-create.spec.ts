import type { Page } from '@playwright/test'
import { apiAs, deleteComment } from '../support/comments.ts'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

const ASSEMBLY = 'GCF_000000001.1'
const SEQUENCE = 'NC_000002.1'
// Its own gap, apart from the other specs' threads: NC_000002.1 is 3,000 bases long; marker-preview.spec uses 401..500
// and permalink.spec 2,501..2,600 (1-based). The drag aims at 1,501..1,800 (1-based); the view is wider than that.
const AIM = { start: 1500, end: 1800 }
const TOLERANCE_BP = 10
const URL_AT = `/?assembly=${ASSEMBLY}&loc=${SEQUENCE}:1001..2000`
const BODY = 'Drawn with the rubber band.'

const panelOf = (page: Page) => page.getByRole('complementary', { name: 'Comments' })
const markers = (page: Page) => new LinearGenomeView(page, { trackId: 'comments' })
const threadParam = (page: Page) => new URL(page.url()).searchParams.get('thread')

/** Selects the aimed range with the rubber band and chooses our item from its menu. */
async function commentOnRange(page: Page): Promise<void> {
  const view = markers(page)
  await expect(view.tracksContainer).toBeVisible()
  await expect(view.locationBox).toHaveValue(/\.\./)
  await view.waitForBlocks()
  await view.dragSelect(AIM.start, AIM.end)
  await view.menuItem('Comment on this range').click()
}

/**
 * Writes are limited to 20 new comments an hour per user (see apiAs): this spec creates one thread per browser project
 * as alice, through the form.
 */
test.describe('creating a comment', () => {
  test.setTimeout(120_000)
  // Every thread the page tried to create, noted from the request itself, so a failure after the post but before
  // thread= is in the URL still cleans up.
  const attempted = new Set<string>()

  test.beforeEach(({ page }) => {
    attempted.clear()
    page.on('request', (request) => {
      const id = /\/api\/v1\/threads\/([0-9a-f-]{36})$/.exec(new URL(request.url()).pathname)?.[1]
      if (id && request.method() === 'PUT') attempted.add(id)
    })
  })

  test.afterEach(async () => {
    if (attempted.size === 0) return
    const api = await apiAs('alice')
    for (const id of attempted) {
      const response = await api.get(`/api/v1/threads/${id}`)
      if (!response.ok()) continue
      const thread = (await response.json()) as { comments: { id: string }[] }
      for (const comment of thread.comments) await deleteComment(api, comment.id)
    }
    await api.dispose()
    attempted.clear()
  })

  test('a rubber-band range becomes a thread: the form shows the range, Post opens the thread and a marker appears', async ({
    page,
    users,
    signedIn,
    pageProblems,
  }) => {
    await signedIn(users.alice)
    await page.goto(URL_AT)
    const panel = panelOf(page)
    await commentOnRange(page)

    // The form: the exact selection, 1-based, within the aimed range.
    const heading = panel.getByRole('heading', { name: new RegExp(`^Comment on ${SEQUENCE}:[\\d,]+\\.\\.[\\d,]+$`) })
    await expect(heading).toBeVisible()
    const shown = /:([\d,]+)\.\.([\d,]+)$/.exec((await heading.textContent()) ?? '')
    if (!shown?.[1] || !shown[2]) throw new Error('no range in the form heading')
    const start1 = Number(shown[1].replaceAll(',', ''))
    const end1 = Number(shown[2].replaceAll(',', ''))
    expect(Math.abs(start1 - 1 - AIM.start)).toBeLessThanOrEqual(TOLERANCE_BP)
    expect(Math.abs(end1 - AIM.end)).toBeLessThanOrEqual(TOLERANCE_BP)
    expect(end1).toBeGreaterThan(start1)
    const location = `${SEQUENCE}:${start1.toLocaleString('en-US')}..${end1.toLocaleString('en-US')}`
    await expect(heading).toHaveText(`Comment on ${location}`)
    expect(threadParam(page)).toBeNull()

    await panel.getByRole('textbox', { name: 'Comment' }).fill(BODY)
    await panel.getByRole('button', { name: 'Post' }).click()

    // The thread opens: heading, URL, body.
    await expect.poll(() => threadParam(page)).not.toBeNull()
    await expect(panel.getByRole('heading', { level: 4 })).toHaveText(`Comment on ${location}`)
    await expect(panel.locator('.comment-body')).toHaveText([BODY])
    await expect(panel.getByRole('textbox', { name: 'Comment' })).toHaveCount(0)

    // The server stored exactly the range the form showed (0-based, half-open).
    const api = await apiAs('alice')
    const stored = (await (await api.get(`/api/v1/threads/${threadParam(page) ?? ''}`)).json()) as {
      sequence: string
      start: number
      end: number
    }
    await api.dispose()
    expect(stored).toMatchObject({ sequence: SEQUENCE, start: start1 - 1, end: end1 })

    // The marker appears on the comments track without a reload, at the range.
    const view = markers(page)
    await view.waitForFeatures()
    await view.waitForBlocks()
    const mid = Math.floor((start1 - 1 + end1) / 2)
    expect((await view.rowsAt(mid)).length).toBeGreaterThan(0)
    // A refresh aborts the in-flight markers request on purpose (AbortController), which the browser reports as failed.
    expect(pageProblems.filter((p) => !(p.includes('/markers?') && p.endsWith('(net::ERR_ABORTED)')))).toEqual([])
  })

  test('the new thread is also in the in-view list after closing it', async ({ page, users, signedIn }) => {
    await signedIn(users.alice)
    await page.goto(URL_AT)
    const panel = panelOf(page)
    await commentOnRange(page)
    await panel.getByRole('textbox', { name: 'Comment' }).fill(BODY)
    await panel.getByRole('button', { name: 'Post' }).click()
    await expect.poll(() => threadParam(page)).not.toBeNull()
    await panel.getByRole('button', { name: 'Close' }).click()
    const list = panel.getByRole('list', { name: 'Comments in view' })
    await expect(list.getByRole('button')).toHaveCount(1)
    await expect(list).toContainText(BODY)
  })

  test('Cancel closes the form without creating anything', async ({ page, users, signedIn }) => {
    await signedIn(users.alice)
    await page.goto(URL_AT)
    const panel = panelOf(page)
    await commentOnRange(page)
    await panel.getByRole('textbox', { name: 'Comment' }).fill('never posted')
    await panel.getByRole('button', { name: 'Cancel' }).click()
    await expect(panel.getByRole('textbox', { name: 'Comment' })).toHaveCount(0)
    expect(threadParam(page)).toBeNull()
    await expect(panel.getByText('No comments in view.')).toBeVisible()
  })

  test('a signed-out visitor is asked to sign in, with a link back to this page', async ({ page }) => {
    await page.context().clearCookies()
    await page.goto(URL_AT)
    const panel = panelOf(page)
    await commentOnRange(page)
    const link = panel.getByRole('link', { name: 'Sign in to comment' })
    await expect(link).toBeVisible()
    await expect(panel.getByRole('textbox', { name: 'Comment' })).toHaveCount(0)
    // The link carries the current page (the URL may still be settling after the drag).
    await expect
      .poll(async () => {
        const href = new URL((await link.getAttribute('href')) ?? '', page.url())
        const here = new URL(page.url())
        return [href.pathname, href.searchParams.get('next')]
          .join(' ')
          .startsWith(`/signin ${here.pathname}${here.search}`)
      })
      .toBe(true)
  })
})
