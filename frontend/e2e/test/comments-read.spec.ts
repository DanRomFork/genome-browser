import type { Page } from '@playwright/test'
import { hideComment } from '../support/admin.ts'
import {
  createThread,
  isAbortNoise,
  isMarkersAbort,
  reply,
  throwawayUser,
  type CreatedThread,
  type ThrowawayUser,
} from '../support/comments.ts'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

const ASSEMBLY = 'GCF_000000001.1'
// NW_000003.1 (800 bases) is used by no other spec. Three threads, 1-based: 101..200 (two comments), 301..400 (one,
// to be hidden), 501..600 (by an author who then deletes the account).
const SEQUENCE = 'NW_000003.1'
const URL_AT = `/?assembly=${ASSEMBLY}&loc=${SEQUENCE}:1..800`
const PAIR = { assembly: ASSEMBLY, sequence: SEQUENCE, start: 100, end: 200 }
const LONE = { assembly: ASSEMBLY, sequence: SEQUENCE, start: 300, end: 400 }
const DEPARTED = { assembly: ASSEMBLY, sequence: SEQUENCE, start: 500, end: 600 }
const PAIR_MID = 150
const LONE_MID = 350
const DEPARTED_MID = 550
// A token per run, so a thread leaked by a failed cleanup never matches the next run's locators.
const RUN = `${String(Date.now())}${Math.random().toString(36).slice(2, 6)}`
const FIRST = `First comment of the pair. [${RUN}]`
const SECOND = `Second comment of the pair. [${RUN}]`
const LONE_BODY = `The only comment, to be hidden. [${RUN}]`
const DEPARTED_BODY = `Written by someone who left. [${RUN}]`
// Matches either comment of the pair: which one the list previews depends on whether the first one is hidden.
const PAIR_ENTRY = new RegExp(`of the pair\\. \\[${RUN}\\]`)
const escaped = (text: string): RegExp => new RegExp(text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))

const panelOf = (page: Page) => page.getByRole('complementary', { name: 'Comments' })
const inView = (page: Page) => panelOf(page).getByRole('list', { name: 'Comments in view' })
const markers = (page: Page) => new LinearGenomeView(page, { trackId: 'comments' })

async function clickMarker(page: Page, bp: number): Promise<void> {
  const view = markers(page)
  await view.waitForFeatures()
  await view.waitForBlocks()
  const row = (await view.rowsAt(bp))[0]
  await page.mouse.click(await view.bpToX(bp), row.y + row.height / 2)
}

/**
 * Reading specs. Writes come from two throwaway users, so alice's and bob's budgets stay as they are: "w" makes 3
 * comments (a thread and a reply, then a lone thread), "d" makes 1 and then deletes the account. Readers are anonymous
 * or alice and bob, who only read.
 */
test.describe('reading comments', () => {
  test.setTimeout(180_000)
  test.describe.configure({ mode: 'serial' })
  let w: ThrowawayUser | undefined
  let d: ThrowawayUser | undefined
  let pair: CreatedThread | undefined
  let pairReply: string | undefined
  let lone: CreatedThread | undefined
  let departed: CreatedThread | undefined

  test.beforeAll(async () => {
    test.setTimeout(180_000)
    const writer = await throwawayUser('read-w')
    w = writer
    pair = await createThread(writer.api, PAIR, FIRST)
    pairReply = await reply(writer.api, pair.threadId, SECOND)
    lone = await createThread(writer.api, LONE, LONE_BODY)
    const leaver = await throwawayUser('read-d')
    d = leaver
    departed = await createThread(leaver.api, DEPARTED, DEPARTED_BODY)
    // The account goes; its comments stay.
    const gone = await leaver.api.delete('/api/v1/me', { data: { password: leaver.password } })
    if (gone.status() !== 204) throw new Error(`delete account: ${String(gone.status())}`)
  })

  test.afterAll(async () => {
    test.setTimeout(180_000)
    // Whatever the tests left. 204 is a delete; 404 is a comment that is already gone or hidden. Anything else is
    // logged, so a leak that could disturb the next run is visible.
    if (w) {
      for (const id of [pairReply, pair?.commentId, lone?.commentId]) {
        if (!id) continue
        const status = (await w.api.delete(`/api/v1/comments/${id}`)).status()
        if (status !== 204 && status !== 404) console.warn(`cleanup: delete ${id} answered ${String(status)}`)
      }
    }
    // The departed author cannot delete anything: a moderator hides the thread, as the CLI would. Hiding a hidden
    // comment succeeds (exit 0, "already hidden"); a real failure throws.
    if (departed) hideComment(departed.commentId)
    await w?.api.dispose()
    await d?.api.dispose()
  })

  test('a signed-out visitor opens a thread from its marker and reads it: Sign in to reply, no Delete, no form', async ({
    page,
    pageProblems,
  }) => {
    if (!pair) throw new Error('no thread')
    await page.context().clearCookies()
    await page.goto(URL_AT)
    await expect(page.getByRole('navigation', { name: 'Account' }).getByRole('link', { name: 'Sign in' })).toBeVisible()
    await clickMarker(page, PAIR_MID)
    const panel = panelOf(page)
    await expect(panel.locator('.comment-body')).toHaveText([FIRST, SECOND])
    await expect(panel.locator('.comment-author')).toHaveText(['Throwaway User', 'Throwaway User'])
    await expect(panel.getByRole('button', { name: 'Delete' })).toHaveCount(0)
    await expect(panel.getByRole('textbox')).toHaveCount(0)
    await expect(panel.getByRole('button', { name: 'Reply', exact: true })).toHaveCount(0)

    // The link goes to the sign-in page with next pointing back at this thread.
    const link = panel.getByRole('link', { name: 'Sign in to reply' })
    const href = (await link.getAttribute('href')) ?? ''
    expect(href).toMatch(/^\/signin\?next=/)
    const next = new URL(href, page.url()).searchParams.get('next') ?? ''
    expect(next).toContain(`thread=${pair.threadId}`)
    expect(next).toContain(`assembly=${ASSEMBLY}`)
    await link.click()
    await expect.poll(() => new URL(page.url()).pathname).toBe('/signin')
    expect(new URL(page.url()).searchParams.get('next')).toBe(next)
    expect(pageProblems.filter((p) => !isAbortNoise(p) && !isMarkersAbort(p))).toEqual([])
  })

  test('a signed-out visitor finds a thread in the in-view list and reads it', async ({ page }) => {
    await page.context().clearCookies()
    await page.goto(URL_AT)
    const item = inView(page).getByRole('button', { name: escaped(FIRST) })
    await expect(item).toBeVisible()
    await item.click()
    await expect(panelOf(page).locator('.comment-body')).toHaveText([FIRST, SECOND])
    await expect(panelOf(page).getByRole('link', { name: 'Sign in to reply' })).toBeVisible()
    await expect(panelOf(page).getByRole('button', { name: 'Delete' })).toHaveCount(0)
  })

  test('a permalink opened signed out lands on the thread with a way to sign in and come back', async ({
    page,
    pageProblems,
  }) => {
    if (!pair) throw new Error('no thread')
    await page.context().clearCookies()
    await page.goto(`/t/${pair.threadId}`)
    const panel = panelOf(page)
    await expect(panel.locator('.comment-body')).toHaveText([FIRST, SECOND])
    expect(new URL(page.url()).searchParams.get('thread')).toBe(pair.threadId)
    await expect(panel.getByRole('button', { name: 'Delete' })).toHaveCount(0)
    const href = (await panel.getByRole('link', { name: 'Sign in to reply' }).getAttribute('href')) ?? ''
    const next = new URL(href, page.url()).searchParams.get('next') ?? ''
    expect(next).toContain(`thread=${pair.threadId}`)
    // The view covers the span.
    await markers(page).waitForRegion((r) => r.refName === SEQUENCE && r.start <= PAIR.start && r.end >= PAIR.end)
    expect(pageProblems.filter((p) => !isAbortNoise(p) && !isMarkersAbort(p))).toEqual([])
  })

  test('a deleted user\'s comment stays, shown as written by "deleted user", in the thread, the list and the hover', async ({
    page,
    signedIn,
    users,
  }) => {
    await signedIn(users.alice)
    await page.goto(URL_AT)
    const panel = panelOf(page)

    const item = inView(page).getByRole('button', { name: escaped(DEPARTED_BODY) })
    await expect(item).toBeVisible()
    await expect(item.locator('.comment-author')).toHaveText('deleted user')
    await expect(item.locator('.comment-author')).toHaveClass(/muted/)

    // Hover on the marker: the preview names the placeholder author too.
    const view = markers(page)
    await view.waitForFeatures()
    await view.waitForBlocks()
    const row = (await view.rowsAt(DEPARTED_MID))[0]
    const x = await view.bpToX(DEPARTED_MID)
    const y = row.y + row.height / 2
    await page.mouse.move(x, y)
    await page.mouse.move(x + 2, y + 1)
    const tip = page.locator('[role="tooltip"].marker-preview')
    await expect(tip).toBeVisible()
    await expect(tip).toContainText(DEPARTED_BODY)
    await expect(tip).toContainText('deleted user')

    await item.click()
    await expect(panel.locator('.comment-body')).toHaveText([DEPARTED_BODY])
    await expect(panel.locator('.comment-author')).toHaveText(['deleted user'])
    await expect(panel.locator('.comment-author')).toHaveClass(/muted/)
    // Not hers to delete, and the personal name appears nowhere.
    await expect(panel.getByRole('button', { name: 'Delete' })).toHaveCount(0)
    await expect(panel).not.toContainText('Throwaway User')
  })

  test('a moderator-hidden first comment shows [removed by a moderator] when a reply follows; the reply stays readable', async ({
    page,
    signedIn,
    users,
  }) => {
    if (!pair) throw new Error('no thread')
    hideComment(pair.commentId)
    await signedIn(users.bob)
    await page.goto(`${URL_AT}&thread=${pair.threadId}`)
    const panel = panelOf(page)
    await expect(panel.getByText('[removed by a moderator]', { exact: true })).toBeVisible()
    await expect(panel.locator('.comment-body')).toHaveText([SECOND])
    await expect(panel.getByText(FIRST)).toHaveCount(0)
    // The placeholder names no author, and the thread is still on the marker track.
    await expect(panel.locator('.comment-author')).toHaveCount(1)
    await panel.getByRole('button', { name: 'Close' }).click()
    await expect(inView(page).getByRole('button', { name: escaped(SECOND) })).toBeVisible()
    await expect(inView(page).getByRole('button', { name: escaped(FIRST) })).toHaveCount(0)
    const view = markers(page)
    await view.waitForFeatures()
    await view.waitForBlocks()
    expect((await view.rowsAt(PAIR_MID)).length).toBeGreaterThan(0)
  })

  test('a thread whose only comment is hidden is removed: message in the panel, no marker, not in the list', async ({
    page,
    pageProblems,
  }) => {
    if (!lone) throw new Error('no thread')
    // Positive control first: before the hide, the marker is there.
    await page.goto(URL_AT)
    const view = markers(page)
    await view.waitForFeatures()
    await view.waitForBlocks()
    expect((await view.rowsAt(LONE_MID)).length).toBeGreaterThan(0)
    await expect(inView(page).getByRole('button', { name: escaped(LONE_BODY) })).toBeVisible()

    hideComment(lone.commentId)
    await page.goto(`${URL_AT}&thread=${lone.threadId}`)
    const panel = panelOf(page)
    await expect(panel).toContainText('This thread has been removed.')
    await expect(panel.locator('.comment-body')).toHaveCount(0)
    await panel.getByRole('button', { name: 'Close' }).click()
    // The pair is in the list (whichever of its comments is previewed); the removed thread is not.
    await expect(inView(page).getByRole('button', { name: PAIR_ENTRY })).toBeVisible()
    await expect(inView(page).getByRole('button', { name: escaped(LONE_BODY) })).toHaveCount(0)
    // Close keeps the view where it was.
    await view.waitForRegion((r) => r.refName === SEQUENCE && r.start === 0 && r.end === 800)
    await view.waitForFeatures()
    await view.waitForBlocks()
    expect((await view.rowsAt(PAIR_MID)).length).toBeGreaterThan(0)
    expect(await view.rowsAt(LONE_MID)).toEqual([])
    // The 410 of the removed thread is logged by the browser by design (Chromium names the URL; the others may not).
    const threadUrl = `/api/v1/threads/${lone.threadId}`
    const expected410 = (p: string): boolean =>
      p.startsWith('console:') && /\b410\b/.test(p) && (!p.includes('/api/v1/') || p.includes(threadUrl))
    const unexpected = pageProblems.filter((p) => !isAbortNoise(p) && !isMarkersAbort(p) && !expected410(p))
    expect(unexpected).toEqual([])
  })
})
