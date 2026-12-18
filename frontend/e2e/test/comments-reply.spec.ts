import type { Page } from '@playwright/test'
import {
  createThread,
  isMarkersAbort,
  throwawayUser,
  type CreatedThread,
  type ThrowawayUser,
} from '../support/comments.ts'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

const ASSEMBLY = 'GCF_000000001.1'
const SEQUENCE = 'NC_000002.1'
// Its own gap on NC_000002.1 (3,000 bases): 2,201..2,300 (1-based), between comments-create.spec (up to 2,000) and
// permalink.spec (2,501..2,600). The view shows 2,101..2,400.
const WHERE = { assembly: ASSEMBLY, sequence: SEQUENCE, start: 2200, end: 2300 }
const MID_BP = 2250
const FIRST = 'The first comment, by a.'
const REPLY = 'A reply from b.'

const panelOf = (page: Page) => page.getByRole('complementary', { name: 'Comments' })
const markers = (page: Page) => new LinearGenomeView(page, { trackId: 'comments' })

/**
 * Two fresh users, so alice's and bob's hourly budgets (see apiAs) are untouched: "a" writes the thread through the API
 * (1 comment), "b" replies through the page (1 comment). Both then delete through the page.
 */
test.describe('reply and delete', () => {
  test.setTimeout(120_000)
  let a: ThrowawayUser | undefined
  let b: ThrowawayUser | undefined
  let created: CreatedThread | undefined

  test.beforeAll(async () => {
    test.setTimeout(120_000)
    const first = await throwawayUser('reply-a')
    a = first
    b = await throwawayUser('reply-b')
    created = await createThread(first.api, WHERE, FIRST)
  })

  test.afterAll(async () => {
    // Whatever the test left: ignore comments that are already gone.
    if (created && a && b) {
      const response = await a.api.get(`/api/v1/threads/${created.threadId}`)
      if (response.ok()) {
        const thread = (await response.json()) as { comments: { id: string; mine: boolean }[] }
        for (const c of thread.comments) {
          for (const user of [a, b]) {
            const r = await user.api.delete(`/api/v1/comments/${c.id}`)
            if (r.status() === 204) break
          }
        }
      }
    }
    await a?.api.dispose()
    await b?.api.dispose()
  })

  test('b replies and the reply appears; a deletes her first comment and a placeholder stays; b deletes his reply and the thread is gone', async ({
    page,
    context,
    signedIn,
    pageProblems,
  }) => {
    if (!created || !a || !b) throw new Error('no thread')
    const url = `/?assembly=${ASSEMBLY}&loc=${SEQUENCE}:2101..2400&thread=${created.threadId}`
    const panel = panelOf(page)
    const bodies = panel.locator('.comment-body')
    const view = markers(page)

    // b opens the thread: someone else's comment has no Delete.
    await signedIn(b)
    await page.goto(url)
    await expect(bodies).toHaveText([FIRST])
    await expect(panel.getByRole('button', { name: 'Delete' })).toHaveCount(0)
    await view.waitForFeatures()
    await view.waitForBlocks()
    expect((await view.rowsAt(MID_BP)).length).toBeGreaterThan(0)

    // The reply appears, and the form is empty again.
    await panel.getByRole('textbox', { name: 'Reply' }).fill(REPLY)
    await panel.getByRole('button', { name: 'Reply', exact: true }).click()
    await expect(bodies).toHaveText([FIRST, REPLY])
    await expect(panel.getByRole('textbox', { name: 'Reply' })).toHaveValue('')
    await expect(panel.getByRole('alert')).toHaveCount(0)
    // Only his own reply offers Delete.
    await expect(panel.getByRole('button', { name: 'Delete' })).toHaveCount(1)

    // a deletes her first comment: a placeholder, because b's reply follows.
    await context.clearCookies()
    await signedIn(a)
    await page.goto(url)
    await expect(bodies).toHaveText([FIRST, REPLY])
    await expect(panel.getByRole('button', { name: 'Delete' })).toHaveCount(1)
    await panel.getByRole('button', { name: 'Delete' }).click()
    // The confirmation can be cancelled without sending anything.
    await expect(panel.getByRole('group', { name: 'Delete this comment?' })).toBeVisible()
    await panel.getByRole('button', { name: 'Cancel' }).click()
    await expect(bodies).toHaveText([FIRST, REPLY])
    await panel.getByRole('button', { name: 'Delete' }).click()
    await panel.getByRole('group', { name: 'Delete this comment?' }).getByRole('button', { name: 'Delete' }).click()
    await expect(panel.getByText('[deleted]', { exact: true })).toBeVisible()
    await expect(bodies).toHaveText([REPLY])
    await expect(panel.getByRole('button', { name: 'Delete' })).toHaveCount(0)
    // Focus goes to the heading, not to the vanished button.
    await expect(panel.getByRole('heading', { level: 4 })).toBeFocused()

    // b deletes his reply: no visible comment is left, so the thread is gone, and so is its marker.
    await context.clearCookies()
    await signedIn(b)
    await page.goto(url)
    await expect(bodies).toHaveText([REPLY])
    await view.waitForFeatures()
    await view.waitForBlocks()
    expect((await view.rowsAt(MID_BP)).length).toBeGreaterThan(0)
    const before = pageProblems.length
    await panel.getByRole('button', { name: 'Delete' }).click()
    await panel.getByRole('group', { name: 'Delete this comment?' }).getByRole('button', { name: 'Delete' }).click()
    await expect(panel.getByText('This thread has been removed.')).toBeVisible()
    await expect(bodies).toHaveCount(0)
    // One scan hovers down the whole track, which takes seconds on a slow runner (WebKit on CI), so the poll gets room
    // for several scans.
    await expect.poll(async () => (await view.rowsAt(MID_BP)).length, { timeout: 20_000 }).toBe(0)
    // A refresh aborts the in-flight markers request on purpose, which the browser reports as failed. The thread's
    // refetch after the last delete is answered 410 on purpose; browsers log that as a console error (the wording
    // differs), but only after that delete.
    const expected = (p: string, i: number) =>
      isMarkersAbort(p) || (i >= before && p.startsWith('console:') && /\b410\b/.test(p))
    expect(pageProblems.filter((p, i) => !expected(p, i))).toEqual([])
  })
})
