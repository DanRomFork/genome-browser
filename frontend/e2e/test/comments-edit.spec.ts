import type { Locator, Page } from '@playwright/test'
import {
  createThread,
  editComment,
  isAbortNoise,
  isMarkersAbort,
  throwawayUser,
  type CreatedThread,
  type ThrowawayUser,
} from '../support/comments.ts'
import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

const ASSEMBLY = 'GCF_000000001.1'
// NC_000001.1 between orxB (ends 2,300) and orxC (starts 3,000), past permalink.spec's 2,501..2,600 (1-based). The other
// specs whose views cover it (comments-create's 1..5000 feature view, account-menu) assert nothing about the comments there.
const SEQUENCE = 'NC_000001.1'
const URL_AT = `/?assembly=${ASSEMBLY}&loc=${SEQUENCE}:2501..3000`
const EDIT_AT = { assembly: ASSEMBLY, sequence: SEQUENCE, start: 2600, end: 2700 }
const CONFLICT_AT = { assembly: ASSEMBLY, sequence: SEQUENCE, start: 2700, end: 2800 }
const XSS_AT = { assembly: ASSEMBLY, sequence: SEQUENCE, start: 2800, end: 2900 }
const RUN = `${String(Date.now())}${Math.random().toString(36).slice(2, 6)}`

const panelOf = (page: Page) => page.getByRole('complementary', { name: 'Comments' })
const inView = (page: Page) => panelOf(page).getByRole('list', { name: 'Comments in view' })
const markers = (page: Page) => new LinearGenomeView(page, { trackId: 'comments' })
const REL = 'nofollow noopener noreferrer ugc'

async function hover(page: Page, bp: number): Promise<Locator> {
  const view = markers(page)
  await view.waitForFeatures()
  await view.waitForBlocks()
  const row = (await view.rowsAt(bp))[0]
  const x = await view.bpToX(bp)
  const y = row.y + row.height / 2
  await page.mouse.move(x, y)
  await page.mouse.move(x + 2, y + 1)
  const tip = page.locator('[role="tooltip"].marker-preview')
  await expect(tip).toBeVisible()
  return tip
}

/** What is unsafe inside the comment texts, tooltips and list previews currently on the page; empty when inert. */
async function unsafeIn(page: Page): Promise<string[]> {
  return page.evaluate(() => {
    const problems: string[] = []
    const roots = document.querySelectorAll('.comment-body, .marker-preview, .in-view-list, .comment-revisions')
    for (const root of Array.from(roots)) {
      for (const el of [root, ...Array.from(root.querySelectorAll('*'))]) {
        const tag = el.tagName.toLowerCase()
        if (['script', 'img', 'svg', 'iframe', 'object', 'embed', 'style', 'form', 'link'].includes(tag)) {
          problems.push(`element <${tag}>`)
        }
        for (const attr of el.getAttributeNames()) {
          if (attr.startsWith('on')) problems.push(`attribute ${attr} on <${tag}>`)
        }
        if (tag === 'a') {
          const href = el.getAttribute('href') ?? ''
          if (!/^(https?:|mailto:)/i.test(href)) problems.push(`href ${href}`)
        }
      }
    }
    return problems
  })
}

const xss = (page: Page) => page.evaluate(() => (window as unknown as { __xss?: unknown }).__xss)

test.describe('editing comments', () => {
  test.setTimeout(180_000)
  test.describe.configure({ mode: 'serial' })
  let author: ThrowawayUser | undefined
  const made: CreatedThread[] = []

  test.beforeAll(async () => {
    test.setTimeout(180_000)
    author = await throwawayUser('edit')
  })

  test.afterEach(async () => {
    if (!author) return
    for (const t of made.splice(0)) {
      const status = (await author.api.delete(`/api/v1/comments/${t.commentId}`)).status()
      if (status !== 204 && status !== 404) console.warn(`cleanup: delete ${t.commentId} answered ${String(status)}`)
    }
  })

  test.afterAll(async () => {
    await author?.api.dispose()
  })

  async function make(where: typeof EDIT_AT, body: string): Promise<CreatedThread> {
    if (!author) throw new Error('no author')
    const created = await createThread(author.api, where, body)
    made.push(created)
    return created
  }

  test('edit: the new Markdown, "edited", the history, the previews; a visitor sees them without Edit', async ({
    page,
    signedIn,
    pageProblems,
  }) => {
    if (!author) throw new Error('no author')
    const original = `Original **old** run-${RUN}`
    const edited = `Edited line one **bold** run-${RUN}\nsecond line [link](https://example.org/ok)`
    const created = await make(EDIT_AT, original)
    await signedIn(author)
    await page.goto(`${URL_AT}&thread=${created.threadId}`)
    const panel = panelOf(page)
    await expect(panel.locator('.comment-body')).toHaveCount(1)
    await expect(panel.locator('.comment-body strong')).toHaveText('old')
    await expect(panel.locator('.comment-edited')).toHaveCount(0)
    await expect(panel.getByRole('button', { name: /^Show history/ })).toHaveCount(0)

    await panel.getByRole('button', { name: 'Edit', exact: true }).click()
    const field = panel.getByRole('textbox', { name: 'Edit comment' })
    await expect(field).toHaveValue(original)
    await expect(field).toBeFocused()
    await field.fill(edited)
    await panel.getByRole('button', { name: 'Save' }).click()

    const body = panel.locator('.comment-body')
    await expect(panel.getByRole('textbox', { name: 'Edit comment' })).toHaveCount(0)
    await expect(body.locator('strong')).toHaveText('bold')
    await expect(body.locator('br')).toHaveCount(1)
    const link = body.getByRole('link', { name: 'link' })
    await expect(link).toHaveAttribute('href', 'https://example.org/ok')
    await expect(link).toHaveAttribute('target', '_blank')
    await expect(link).toHaveAttribute('rel', REL)
    await expect(panel.locator('.comment-edited')).toContainText('edited')
    await expect(panel.locator('.comment-edited time[datetime]')).toHaveCount(1)

    await panel.getByRole('button', { name: 'Show history (2 versions)' }).click()
    const versions = panel.getByRole('region', { name: 'Edit history' }).getByRole('listitem')
    await expect(versions).toHaveCount(2)
    await expect(versions.nth(0)).toContainText('Version 1')
    await expect(versions.nth(0)).not.toContainText('(current)')
    await expect(versions.nth(0).locator('strong')).toHaveText('old')
    await expect(versions.nth(1)).toContainText('Version 2 (current)')
    await expect(versions.nth(1).locator('strong')).toHaveText('bold')
    await expect(versions.nth(1).locator('br')).toHaveCount(1)
    await expect(versions.nth(1).getByRole('link', { name: 'link' })).toHaveAttribute('rel', REL)

    // Previews come from the server with the Markdown stripped.
    await panel.getByRole('button', { name: 'Close' }).click()
    const item = inView(page)
      .getByRole('button')
      .filter({ hasText: `run-${RUN}` })
    await expect(item).toHaveCount(1)
    await expect(item).toContainText('Edited line one bold')
    await expect(item).toContainText('second line link')
    await expect(item).not.toContainText('**')
    const tip = await hover(page, 2650)
    await expect(tip).toContainText('Edited line one bold')
    await expect(tip).toContainText('second line link')
    await expect(tip).not.toContainText('**')
    await expect(tip.locator('strong, a, br')).toHaveCount(0)

    // A visitor: same text and history, no Edit.
    await page.context().clearCookies()
    await page.goto(`${URL_AT}&thread=${created.threadId}`)
    await expect(panel.locator('.comment-body strong')).toHaveText('bold')
    await expect(panel.locator('.comment-edited')).toContainText('edited')
    await expect(panel.getByRole('button', { name: 'Edit', exact: true })).toHaveCount(0)
    await panel.getByRole('button', { name: 'Show history (2 versions)' }).click()
    await expect(panel.getByRole('region', { name: 'Edit history' }).getByRole('listitem')).toHaveCount(2)
    expect(pageProblems.filter((p) => !isAbortNoise(p) && !isMarkersAbort(p))).toEqual([])
  })

  test('script injection renders inert in the thread, history, tooltip and list; nothing leaves the origin', async ({
    page,
    signedIn,
    pageProblems,
    baseURL,
  }) => {
    if (!author) throw new Error('no author')
    const origin = new URL(baseURL ?? 'https://localhost:8443').origin
    const payload = [
      `<img src=x onerror="window.__xss=1"> run-${RUN}`,
      '<script>window.__xss=2</script>',
      '[js](javascript:window.__xss=3) [JS](JaVaScRiPt:window.__xss=4) [ent](&#106;avascript:window.__xss=5) [tab](java&#x09;script:window.__xss=6)',
      '[data](data:text/html;base64,PHNjcmlwdD5hbGVydCgxKTwvc2NyaXB0Pg==) <javascript:window.__xss=7> [[nested](javascript:window.__xss=8)](https://example.org/outer)',
      '<a href="javascript:window.__xss=9">raw</a> &lt;script&gt;window.__xss=10&lt;/script&gt; ![pixel](https://evil.example/p.png)',
      '<svg onload="window.__xss=11"> <iframe src="https://evil.example/"></iframe>',
      '**bold** [ok](https://example.org/ok) www.example.org <mailto:someone@example.org>',
    ].join('\n')
    const created = await make(XSS_AT, payload)
    // The history holds hostile versions too.
    await editComment(author.api, created.commentId, `${payload}\nsecond version`, 1)

    const external: string[] = []
    page.on('request', (r) => {
      const url = new URL(r.url())
      if ((url.protocol === 'http:' || url.protocol === 'https:') && url.origin !== origin) external.push(r.url())
    })
    // Recorded and asserted at the end: an exception thrown in a page event handler does not reliably fail the test.
    const opened: string[] = []
    page.on('dialog', (d) => {
      opened.push(`dialog: ${d.message()}`)
      void d.dismiss()
    })
    page.on('popup', (p) => {
      opened.push(`popup: ${p.url()}`)
    })

    await signedIn(author)
    await page.goto(`${URL_AT}&thread=${created.threadId}`)
    const panel = panelOf(page)
    const body = panel.locator('.comment-body')
    await expect(body.locator('strong')).toHaveText('bold')
    // The payload is shown literally where it is text.
    await expect(body).toContainText('<img src=x onerror="window.__xss=1">')
    await expect(body).toContainText('<script>window.__xss=2</script>')
    await expect(body).toContainText('<a href="javascript:window.__xss=9">raw</a>')
    await expect(body).toContainText('<script>window.__xss=10</script>')
    await expect(body).toContainText('<svg onload="window.__xss=11">')
    // Rejected links keep their text, as text.
    for (const text of ['js', 'JS', 'ent', 'tab', 'data', 'nested', 'pixel']) {
      await expect(body.getByText(text, { exact: true })).toBeVisible()
    }
    await expect(body.getByRole('link', { name: 'js', exact: true })).toHaveCount(0)
    await expect(body).toContainText('javascript:window.__xss=7')
    expect(await unsafeIn(page)).toEqual([])

    // Allowed links, with the safe attributes.
    // Read one by one: Firefox crashed the page on evaluateAll over these links.
    const hrefs: string[] = []
    for (const anchor of await body.locator('a[href]').all()) hrefs.push((await anchor.getAttribute('href')) ?? '')
    expect(hrefs).toEqual(expect.arrayContaining(['https://example.org/ok', 'http://www.example.org/']))
    expect(hrefs).toContain('mailto:someone@example.org')
    const web = body.locator('a[href^="http"]')
    for (let i = 0; i < (await web.count()); i++) {
      await expect(web.nth(i)).toHaveAttribute('rel', REL)
      await expect(web.nth(i)).toHaveAttribute('target', '_blank')
    }
    await expect(body.locator('a[href^="mailto:"]')).not.toHaveAttribute('target', /.+/)

    // Click the text of rejected links: nothing runs, nothing opens.
    for (const text of ['js', 'JS', 'ent', 'tab', 'data', 'nested']) await body.getByText(text, { exact: true }).click()
    await expect(page).toHaveURL(new RegExp(`thread=${created.threadId}`))

    // History: two versions, both hostile.
    await panel.getByRole('button', { name: 'Show history (2 versions)' }).click()
    const versions = panel.getByRole('region', { name: 'Edit history' }).getByRole('listitem')
    await expect(versions).toHaveCount(2)
    await expect(versions.nth(0)).toContainText('<script>window.__xss=2</script>')
    await expect(versions.nth(1)).toContainText('second version')
    await expect(versions.nth(1)).toContainText('<img src=x onerror="window.__xss=1">')
    expect(await unsafeIn(page)).toEqual([])

    // Tooltip and in-view list: the server's preview, as text.
    await panel.getByRole('button', { name: 'Close' }).click()
    const item = inView(page)
      .getByRole('button')
      .filter({ hasText: `run-${RUN}` })
    await expect(item).toHaveCount(1)
    await expect(item).toContainText('<img src=x onerror=')
    const tip = await hover(page, 2850)
    await expect(tip).toContainText('<img src=x onerror=')
    expect(await unsafeIn(page)).toEqual([])
    await expect(page.locator('img[src="x"]')).toHaveCount(0)

    expect(await xss(page)).toBeUndefined()
    expect(opened).toEqual([])
    expect(external).toEqual([])
    expect(pageProblems.filter((p) => !isAbortNoise(p) && !isMarkersAbort(p))).toEqual([])
  })

  test('a conflicting edit keeps the typed text, shows the current version, and saves on the second try', async ({
    page,
    signedIn,
    pageProblems,
  }) => {
    if (!author) throw new Error('no author')
    const created = await make(CONFLICT_AT, `Start text run-${RUN}`)
    await signedIn(author)
    await page.goto(`${URL_AT}&thread=${created.threadId}`)
    const panel = panelOf(page)
    await panel.getByRole('button', { name: 'Edit', exact: true }).click()
    const field = panel.getByRole('textbox', { name: 'Edit comment' })
    await field.fill(`Typed locally run-${RUN}`)

    await editComment(author.api, created.commentId, `Changed elsewhere run-${RUN}`, 1)
    await panel.getByRole('button', { name: 'Save' }).click()

    await expect(panel.getByRole('alert')).toHaveText(
      'This comment was changed somewhere else. Its current version is shown above. Save again to replace it.',
    )
    await expect(panel.locator('.comment-current')).toContainText(`Changed elsewhere run-${RUN}`)
    await expect(field).toHaveValue(`Typed locally run-${RUN}`)

    await panel.getByRole('button', { name: 'Save' }).click()
    await expect(panel.getByRole('textbox', { name: 'Edit comment' })).toHaveCount(0)
    await expect(panel.locator('.comment-body')).toHaveText(`Typed locally run-${RUN}`)
    await expect(panel.getByRole('button', { name: 'Show history (3 versions)' })).toBeVisible()
    expect(pageProblems.filter((p) => !isAbortNoise(p) && !isMarkersAbort(p) && !/\b409\b/.test(p))).toEqual([])
  })
})
