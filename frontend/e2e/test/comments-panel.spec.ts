import type { Page } from '@playwright/test'
import { hideComment } from '../support/admin.ts'
import { apiAs, createThread, deleteComment, reply, type CreatedThread } from '../support/comments.ts'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

const ASSEMBLY = 'GCF_000000001.1'
const SEQUENCE = 'NC_000001.1'
// 0-based, half-open. The thread sits at 1,001..1,400 (1-based).
const SPAN = { start: 1000, end: 1400 }
const WHERE = { assembly: ASSEMBLY, sequence: SEQUENCE, ...SPAN }
const URL_AT = `/?assembly=${ASSEMBLY}&loc=${SEQUENCE}:501..2500`
const FIRST = 'The first comment of the thread.'
const SECOND = 'A reply, with\ntwo lines.'

const panelOf = (page: Page) => page.getByRole('complementary', { name: 'Comments' })
const inView = (page: Page) => panelOf(page).getByRole('list', { name: 'Comments in view' })
const markers = (page: Page) => new LinearGenomeView(page, { trackId: 'comments' })
const threadParam = (page: Page) => new URL(page.url()).searchParams.get('thread')

async function clickMarker(page: Page): Promise<void> {
  const view = markers(page)
  await view.waitForFeatures()
  await view.waitForBlocks()
  const row = (await view.rowsAt(1200))[0]
  await page.mouse.click(await view.bpToX(1200), row.y + row.height / 2)
}

test.describe('the comments panel', () => {
  test.setTimeout(120_000)
  test.describe.configure({ mode: 'serial' })
  let created: CreatedThread | undefined
  let replyId: string | undefined
  let hidden: CreatedThread | undefined

  // Three comments for the whole describe, as bob: writes are rate limited per user (see apiAs).
  test.beforeAll(async () => {
    const api = await apiAs('bob')
    created = await createThread(api, WHERE, FIRST)
    replyId = await reply(api, created.threadId, SECOND)
    hidden = await createThread(api, { ...WHERE, start: 2000, end: 2100 }, 'to be hidden')
    await api.dispose()
  })

  test.afterAll(async () => {
    const api = await apiAs('bob')
    if (replyId) await deleteComment(api, replyId)
    if (created) await deleteComment(api, created.commentId)
    await api.dispose()
  })

  test('clicking the marker opens the thread: comments in order, thread= in the URL, focus on the heading; Back closes it', async ({
    page,
    pageProblems,
  }) => {
    await page.goto(URL_AT)
    const panel = panelOf(page)
    await expect(inView(page)).toBeVisible()
    await clickMarker(page)

    await expect(panel.getByRole('heading', { level: 4 })).toHaveText('Comment on NC_000001.1:1,001..1,400')
    await expect(panel.locator('.comment-body')).toHaveText([FIRST, SECOND])
    await expect(panel.locator('.comment-author')).toHaveText(['Bob (e2e)', 'Bob (e2e)'])
    expect(threadParam(page)).toBe(created?.threadId)
    // A marker click moves focus to the thread heading.
    await expect(panel.getByRole('heading', { level: 4 })).toBeFocused()
    await expect(panel.getByRole('link', { name: 'Permalink' })).toHaveAttribute(
      'href',
      `/t/${created?.threadId ?? ''}`,
    )

    await page.goBack()
    await expect(inView(page)).toBeVisible()
    expect(threadParam(page)).toBeNull()
    await page.waitForLoadState('load')
    expect(pageProblems).toEqual([])
  })

  test('reloading with ?thread= reopens the thread and leaves focus where it was', async ({ page }) => {
    await page.goto(`${URL_AT}&thread=${created?.threadId ?? ''}`)
    const panel = panelOf(page)
    await expect(panel.locator('.comment-body')).toHaveText([FIRST, SECOND])
    await expect(panel.getByRole('heading', { level: 4 })).not.toBeFocused()
    await page.reload()
    await expect(panel.locator('.comment-body')).toHaveText([FIRST, SECOND])
  })

  test('Close removes thread= from the URL; Back brings it back; Escape inside the panel closes too', async ({
    page,
  }) => {
    await page.goto(`${URL_AT}&thread=${created?.threadId ?? ''}`)
    const panel = panelOf(page)
    await expect(panel.locator('.comment-body')).toHaveCount(2)
    await panel.getByRole('button', { name: 'Close' }).click()
    await expect(inView(page)).toBeVisible()
    expect(threadParam(page)).toBeNull()
    await page.goBack()
    await expect(panel.locator('.comment-body')).toHaveCount(2)
    await panel.getByRole('button', { name: 'Show in view' }).focus()
    await page.keyboard.press('Escape')
    await expect(inView(page)).toBeVisible()
    expect(threadParam(page)).toBeNull()
  })

  test('Show in view moves the view to the thread, padded', async ({ page }) => {
    await page.goto(`/?assembly=${ASSEMBLY}&loc=${SEQUENCE}:3001..4000&thread=${created?.threadId ?? ''}`)
    const view = markers(page)
    await view.waitForFeatures()
    await panelOf(page).getByRole('button', { name: 'Show in view' }).click()
    await view.waitForRegion(
      (r) => r.refName === SEQUENCE && r.start <= SPAN.start && r.end >= SPAN.end && r.end - r.start <= 4000,
    )
    await view.waitForBlocks()
    // The thread stays open, and the URL follows the view.
    await expect(panelOf(page).locator('.comment-body')).toHaveCount(2)
    await expect.poll(() => new URL(page.url()).searchParams.get('loc')).not.toBe(`${SEQUENCE}:3001..4000`)
    expect(threadParam(page)).toBe(created?.threadId)
  })

  test('an anonymous visitor can read the thread', async ({ page }) => {
    await page.context().clearCookies()
    await page.goto(`${URL_AT}&thread=${created?.threadId ?? ''}`)
    await expect(panelOf(page).locator('.comment-body')).toHaveText([FIRST, SECOND])
    await expect(page.getByRole('navigation', { name: 'Account' }).getByRole('link', { name: 'Sign in' })).toBeVisible()
  })

  test('an unknown or malformed thread id says so, with Close', async ({ page }) => {
    await page.goto(`${URL_AT}&thread=00000000-0000-4000-8000-00000000dead`)
    await expect(panelOf(page)).toContainText('This thread does not exist.')
    await panelOf(page).getByRole('button', { name: 'Close' }).click()
    await expect(inView(page)).toBeVisible()
    await page.goto(`${URL_AT}&thread=not-a-uuid`)
    await expect(panelOf(page)).toContainText('This thread does not exist.')
  })

  test('a thread moderated away shows the removed message', async ({ page }) => {
    if (!hidden) throw new Error('no thread to hide')
    hideComment(hidden.commentId)
    await page.goto(`${URL_AT}&thread=${hidden.threadId}`)
    await expect(panelOf(page)).toContainText('This thread has been removed.')
    await expect(panelOf(page).locator('.comment-body')).toHaveCount(0)
  })
})

test.describe('the comments in view list', () => {
  test.setTimeout(120_000)
  const TEXT = 'A comment found through the list.'
  // Its own region, far from the other specs' threads: 4,001..4,100 (1-based).
  const OWN = { assembly: ASSEMBLY, sequence: SEQUENCE, start: 4000, end: 4100 }
  let own: CreatedThread | undefined

  test.beforeAll(async () => {
    const api = await apiAs('alice')
    own = await createThread(api, OWN, TEXT)
    await api.dispose()
  })

  test.afterAll(async () => {
    if (!own) return
    const api = await apiAs('alice')
    await deleteComment(api, own.commentId)
    await api.dispose()
  })

  test('lists the thread of the visible region; choosing it opens the thread with focus on its heading', async ({
    page,
  }) => {
    await page.goto(`/?assembly=${ASSEMBLY}&loc=${SEQUENCE}:3501..4500`)
    const item = inView(page).getByRole('button', { name: TEXT })
    await expect(item).toBeVisible()
    await expect(inView(page).getByRole('button')).toHaveCount(1)
    await item.click()
    const heading = panelOf(page).getByRole('heading', { level: 4 })
    await expect(heading).toHaveText('Comment on NC_000001.1:4,001..4,100')
    await expect(heading).toBeFocused()
    expect(threadParam(page)).toBe(own?.threadId)
    await expect(panelOf(page).locator('.comment-body')).toHaveText([TEXT])
  })

  test('moving the view updates the list: empty region, then the thread region, then empty again', async ({ page }) => {
    await page.goto(`/?assembly=${ASSEMBLY}&loc=${SEQUENCE}:4501..5000`)
    await expect(panelOf(page)).toContainText('No comments in view.')
    const view = markers(page)
    await view.waitForFeatures()
    await view.goTo(`${SEQUENCE}:3501..4500`)
    await expect(inView(page).getByRole('button', { name: TEXT })).toBeVisible()
    await view.goTo(`${SEQUENCE}:4501..5000`)
    await expect(panelOf(page)).toContainText('No comments in view.')
  })

  test('"All comments" lists the genome\'s threads, whatever the view; choosing one opens it', async ({ page }) => {
    // Far from the thread: the in-view list is empty here.
    await page.goto(`/?assembly=${ASSEMBLY}&loc=${SEQUENCE}:4501..5000`)
    await expect(panelOf(page)).toContainText('No comments in view.')
    const panel = panelOf(page)
    await panel.getByRole('button', { name: 'All comments' }).click()
    await expect(panel.getByRole('button', { name: 'All comments' })).toHaveAttribute('aria-pressed', 'true')
    // Other specs' threads may be listed too; find this one by its text.
    const item = panel.getByRole('list', { name: 'All comments on this genome' }).getByRole('button', { name: TEXT })
    await expect(item).toBeVisible()
    await item.click()
    await expect(panel.getByRole('heading', { level: 4 })).toHaveText('Comment on NC_000001.1:4,001..4,100')
    expect(threadParam(page)).toBe(own?.threadId)
  })

  test('a region without comments says so', async ({ page }) => {
    await page.goto(`/?assembly=${ASSEMBLY}&loc=${SEQUENCE}:4501..5000`)
    await expect(panelOf(page)).toContainText('No comments in view.')
  })
})
