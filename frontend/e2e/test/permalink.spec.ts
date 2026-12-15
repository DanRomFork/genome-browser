import { randomUUID } from 'node:crypto'
import type { Page } from '@playwright/test'
import { apiAs, createThread, deleteComment, type CreatedThread } from '../support/comments.ts'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

const ASSEMBLY = 'GCF_000000001.1'
const SEQUENCE = 'NC_000002.1'
// 0-based, half-open. Its own sequence, apart from the other specs' threads on NC_000001.1: 2,501..2,600 (1-based).
const SPAN = { start: 2500, end: 2600 }
const BODY = 'A thread reached by its share link.'
const ABORTED = /ERR_ABORTED|NS_BINDING_ABORTED|cancelled|JSHandle@object/i

const panelOf = (page: Page) => page.getByRole('complementary', { name: 'Comments' })

test.describe('the thread permalink /t/{id}', () => {
  test.setTimeout(120_000)
  let created: CreatedThread | undefined

  // One comment per browser project, as alice (writes are rate limited per user, see apiAs).
  test.beforeAll(async () => {
    const api = await apiAs('alice')
    created = await createThread(api, { assembly: ASSEMBLY, sequence: SEQUENCE, ...SPAN }, BODY)
    await api.dispose()
  })

  test.afterAll(async () => {
    const api = await apiAs('alice')
    if (created) await deleteComment(api, created.commentId)
    await api.dispose()
  })

  test('an anonymous visitor lands on the genome view over the span with the thread open', async ({
    page,
    pageProblems,
  }) => {
    if (!created) throw new Error('no thread')
    await page.context().clearCookies()
    await page.goto(`/t/${created.threadId}`)
    await expect.poll(() => new URL(page.url()).pathname).toBe('/')
    const params = new URL(page.url()).searchParams
    expect(params.get('assembly')).toBe(ASSEMBLY)
    expect(params.get('thread')).toBe(created.threadId)
    expect(params.get('loc')).toMatch(new RegExp(`^${SEQUENCE}:`))

    await expect(
      panelOf(page)
        .getByRole('heading', { name: /comment|thread/i })
        .first(),
    ).toBeVisible()
    await expect(panelOf(page).locator('.comment-body')).toHaveText([BODY])

    const view = new LinearGenomeView(page, { trackId: 'comments' })
    await view.waitForRegion((r) => r.refName === SEQUENCE && r.start <= SPAN.start && r.end >= SPAN.end)
    await expect(page.getByRole('navigation', { name: 'Account' }).getByRole('link', { name: 'Sign in' })).toBeVisible()

    expect(pageProblems.filter((p) => !ABORTED.test(p))).toEqual([])
  })

  test('an unknown thread id says so, with a link back to the genome view', async ({ page, pageProblems }) => {
    await page.goto(`/t/${randomUUID()}`)
    await expect(page.getByRole('heading', { level: 2, name: 'This thread does not exist.' })).toBeVisible()
    expect(new URL(page.url()).pathname).toMatch(/^\/t\//)
    // The 404 is logged by the browser by design: drop what it added, nothing else.
    const deliberate = pageProblems.splice(0)
    for (const problem of deliberate.filter((p) => !ABORTED.test(p))) expect(problem).toMatch(/\b404\b/)
    await page.getByRole('link', { name: 'Back to the genome view' }).click()
    await expect.poll(() => new URL(page.url()).pathname).toBe('/')
  })

  test('a malformed thread id says so without a request to the API', async ({ page }) => {
    const calls: string[] = []
    page.on('request', (r) => {
      if (r.url().includes('/api/v1/threads/')) calls.push(r.url())
    })
    await page.goto('/t/not-a-uuid')
    await expect(page.getByRole('heading', { level: 2, name: 'This thread does not exist.' })).toBeVisible()
    expect(calls).toEqual([])
  })
})
