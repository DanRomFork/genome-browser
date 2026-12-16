import type { Page } from '@playwright/test'
import { apiAs, deleteComment, isMarkersAbort, throwawayUser, type ThrowawayUser } from '../support/comments.ts'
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
    expect(pageProblems.filter((p) => !isMarkersAbort(p))).toEqual([])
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

  // The draft round trip without a form login (the login budget per project is used up, see account-flow.spec.ts):
  // the click on "Sign in to comment" keeps the draft in sessionStorage; the session cookie is then added as the
  // signedIn fixture does and /signin reloaded, which finds a signed-in session and returns to `next` as a successful
  // sign-in would. The reload keeps sessionStorage (the same tab).
  test('after "Sign in to comment" and signing in, the started comment comes back', async ({
    page,
    users,
    signedIn,
  }) => {
    // Anonymous until alice's cookie is added below.
    await page.context().clearCookies()
    await page.goto(URL_AT)
    const panel = panelOf(page)
    await commentOnRange(page)
    const heading = panel.getByRole('heading', { level: 4 })
    await expect(heading).toHaveText(new RegExp(`^Comment on ${SEQUENCE}:[\\d,]+\\.\\.[\\d,]+$`))
    const before = (await heading.textContent()) ?? ''
    await panel.getByRole('link', { name: 'Sign in to comment' }).click()
    await expect(page).toHaveURL(/\/signin\?/)

    await signedIn(users.alice)
    await page.reload()

    await expect(page).toHaveURL(/^[^?]*\/\?assembly=/)
    await expect(panel.getByRole('textbox', { name: 'Comment' })).toBeVisible()
    await expect(panel.getByRole('heading', { level: 4 })).toHaveText(before)
    await expect(panel.getByRole('textbox', { name: 'Location' })).toHaveValue(before.replace('Comment on ', ''))
    await panel.getByRole('button', { name: 'Cancel' }).click()
    await expect(panel.getByRole('textbox', { name: 'Comment' })).toHaveCount(0)
  })
})

// Right-click on an annotation feature. Spans and labels come from the tiny fixture (test/fixtures/generate-tiny.mjs),
// and the label is the server's (D37): the frontend sends the GFF id, the part and the part's span.
const ANNOTATION_TRACK = 'annotations-ncbi-refseq-e2e'
const URL_FEATURES = `/?assembly=${ASSEMBLY}&loc=NC_000001.1:1..5000`
const annotations = (page: Page) => new LinearGenomeView(page, { trackId: ANNOTATION_TRACK })

async function openAnnotations(page: Page): Promise<LinearGenomeView> {
  await page.goto(URL_FEATURES)
  const view = annotations(page)
  await expect(view.locationBox).toHaveValue(/\.\./)
  await view.waitForFeatures()
  await view.waitForBlocks()
  return view
}

/**
 * The 20-an-hour limit is per user (see apiAs for the full budget): the four right-click tests post one thread each per
 * browser project. The plus-strand exon test is alice's; the other three are bob's.
 */
test.describe('commenting on a feature', () => {
  test.setTimeout(120_000)
  let owner: 'alice' | 'bob' = 'alice'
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
    const api = await apiAs(owner)
    for (const id of attempted) {
      const response = await api.get(`/api/v1/threads/${id}`)
      if (!response.ok()) continue
      const thread = (await response.json()) as { comments: { id: string }[] }
      for (const comment of thread.comments) await deleteComment(api, comment.id)
    }
    await api.dispose()
    attempted.clear()
  })

  /** Chooses an item of the open context menu, checks the claim line, posts, and returns the opened thread's heading. */
  async function post(page: Page, item: string, claim: RegExp): Promise<string> {
    const panel = panelOf(page)
    await annotations(page).menuItem(item).click()
    await expect(panel.locator('.new-thread-claim')).toHaveText(claim)
    // The label is the server's: the form shows only the claim.
    await expect(panel.getByRole('heading', { level: 4 })).toHaveText(/^Comment on NC_000001\.1:/)
    await panel.getByRole('textbox', { name: 'Comment' }).fill('About this feature.')
    await panel.getByRole('button', { name: 'Post' }).click()
    await expect.poll(() => threadParam(page)).not.toBeNull()
    await expect(panel.locator('.comment-body')).toHaveText(['About this feature.'])
    return (await panel.getByRole('heading', { level: 4 }).textContent()) ?? ''
  }

  test('right-click in an exon of a plus-strand transcript: "Comment on this exon" posts it, labelled by the server', async ({
    page,
    users,
    signedIn,
    pageProblems,
  }) => {
    owner = 'alice'
    await signedIn(users.alice)
    const view = await openAnnotations(page)
    await view.rightClickRow(700, 0)
    // JBrowse's own items are still there next to ours, and the transcript is offered too.
    await expect(view.menuItem(/^Comment on this exon$/)).toBeVisible()
    await expect(view.menuItem(/^Comment on this transcript$/)).toBeVisible()
    await expect(view.menuItem(/^Comment on this (gene|intron)$/)).toHaveCount(0)
    const all = await page.getByRole('menuitem').allTextContents()
    expect(all.filter((t) => !t.startsWith('Comment on this ')).length).toBeGreaterThan(0)

    const heading = await post(page, 'Comment on this exon', /^exon · rna-XM_900001\.1 · NC_000001\.1:601\.\.800$/)
    expect(heading).toBe('exon 2 of transcript XM_900001.1 (gene orxA)')

    // The server stored the exon's span.
    const api = await apiAs('alice')
    const stored = (await (await api.get(`/api/v1/threads/${threadParam(page) ?? ''}`)).json()) as {
      sequence: string
      start: number
      end: number
      feature_context: { part: string; feature_id: string }
    }
    await api.dispose()
    expect(stored).toMatchObject({
      sequence: 'NC_000001.1',
      start: 600,
      end: 800,
      feature_context: { part: 'exon', feature_id: 'rna-XM_900001.1' },
    })
    expect(pageProblems.filter((p) => !isMarkersAbort(p))).toEqual([])
  })

  test('a minus-strand transcript is numbered from its own start', async ({ page, users, signedIn }) => {
    owner = 'bob'
    await signedIn(users.bob)
    const view = await openAnnotations(page)
    await view.rightClickRow(1700, 0)
    const heading = await post(page, 'Comment on this exon', /^exon · rna-XM_900003\.1 · NC_000001\.1:1,601\.\.1,800$/)
    expect(heading).toBe('exon 2 of transcript XM_900003.1 (gene orxB)')
  })

  test('right-click in an intron: "Comment on this intron"', async ({ page, users, signedIn }) => {
    owner = 'bob'
    await signedIn(users.bob)
    const view = await openAnnotations(page)
    await view.rightClickRow(500, 0)
    await expect(view.menuItem(/^Comment on this exon$/)).toHaveCount(0)
    await expect(view.menuItem(/^Comment on this transcript$/)).toBeVisible()
    const heading = await post(page, 'Comment on this intron', /^intron · rna-XM_900001\.1 · NC_000001\.1:401\.\.600$/)
    expect(heading).toBe('intron 1 of transcript XM_900001.1 (gene orxA)')
  })

  test('right-click on the gene label: "Comment on this gene"', async ({ page, users, signedIn }) => {
    owner = 'bob'
    await signedIn(users.bob)
    const view = await openAnnotations(page)
    await view.rightClickGeneLabel(300)
    await expect(view.menuItem(/^Comment on this gene$/)).toBeVisible()
    await expect(view.menuItem(/^Comment on this (exon|intron|transcript)$/)).toHaveCount(0)
    const heading = await post(page, 'Comment on this gene', /^gene · gene-LOC900001 · NC_000001\.1:201\.\.1,400$/)
    expect(heading).toBe('gene orxA')
  })
})

// Coordinate entry: "New comment…" opens an empty form whose Location field takes the range. The posts are a fresh
// user's (throwawayUser), so alice's and bob's hourly budgets (see apiAs) are untouched; one user serves the whole
// describe. The range is 1,201..1,400 on NC_000002.1, between the rubber-band thread (1,501..1,800) and the start of
// the view; every test deletes what it made.
const TYPED = { text: `${SEQUENCE}:1,201-1,400`, shown: `${SEQUENCE}:1,201..1,400`, start: 1200, end: 1400 }

test.describe('coordinate entry', () => {
  test.setTimeout(120_000)
  let author: ThrowawayUser
  const attempted = new Set<string>()

  test.beforeAll(async () => {
    test.setTimeout(120_000)
    author = await throwawayUser('dialog')
  })

  test.afterAll(async () => {
    await author.api.dispose()
  })

  test.beforeEach(({ page }) => {
    attempted.clear()
    page.on('request', (request) => {
      const id = /\/api\/v1\/threads\/([0-9a-f-]{36})$/.exec(new URL(request.url()).pathname)?.[1]
      if (id && request.method() === 'PUT') attempted.add(id)
    })
  })

  test.afterEach(async () => {
    for (const id of attempted) {
      const response = await author.api.get(`/api/v1/threads/${id}`)
      if (!response.ok()) continue
      const thread = (await response.json()) as { comments: { id: string }[] }
      for (const comment of thread.comments) await deleteComment(author.api, comment.id)
    }
    attempted.clear()
  })

  test('New comment…, type the location, post: the heading shows the resolved range and a marker appears', async ({
    page,
    signedIn,
    pageProblems,
  }) => {
    await signedIn(author)
    await page.goto(URL_AT)
    const panel = panelOf(page)
    await expect(markers(page).locationBox).toHaveValue(/\.\./)
    await panel.getByRole('button', { name: /^New comment/ }).click()

    // An empty form, with the cursor in Location.
    const location = panel.getByRole('textbox', { name: 'Location' })
    await expect(panel.getByRole('heading', { name: 'New comment', exact: true })).toBeVisible()
    await expect(location).toHaveValue('')
    await expect(location).toBeFocused()
    await expect(panel.getByRole('button', { name: /^New comment/ })).toHaveCount(0)

    // The heading follows the typed text; commas and a dash are fine.
    await location.fill(TYPED.text)
    await expect(panel.getByRole('heading', { name: `Comment on ${TYPED.shown}`, exact: true })).toBeVisible()
    await panel.getByRole('textbox', { name: 'Comment' }).fill('Typed in by coordinates.')
    await panel.getByRole('button', { name: 'Post' }).click()

    await expect.poll(() => threadParam(page)).not.toBeNull()
    await expect(panel.getByRole('heading', { level: 4 })).toHaveText(`Comment on ${TYPED.shown}`)
    await expect(panel.locator('.comment-body')).toHaveText(['Typed in by coordinates.'])

    // Stored 0-based, half-open.
    const stored = (await (await author.api.get(`/api/v1/threads/${threadParam(page) ?? ''}`)).json()) as {
      sequence: string
      start: number
      end: number
    }
    expect(stored).toMatchObject({ sequence: SEQUENCE, start: TYPED.start, end: TYPED.end })

    const view = markers(page)
    await view.waitForFeatures()
    await view.waitForBlocks()
    expect((await view.rowsAt(1300)).length).toBeGreaterThan(0)
    expect(pageProblems.filter((p) => !isMarkersAbort(p))).toEqual([])
  })

  test('a bad location shows an inline error, sends nothing, and can be fixed in place', async ({ page, signedIn }) => {
    await signedIn(author)
    await page.goto(URL_AT)
    const panel = panelOf(page)
    await expect(markers(page).locationBox).toHaveValue(/\.\./)
    await panel.getByRole('button', { name: /^New comment/ }).click()
    const location = panel.getByRole('textbox', { name: 'Location' })
    const comment = panel.getByRole('textbox', { name: 'Comment' })
    await comment.fill('Not posted yet.')

    const tries: [string, string][] = [
      ['nonsense', 'Enter a location like NC_000001.1:1,201..1,400.'],
      ['chrNope:1..10', 'There is no sequence named chrNope in this assembly.'],
      [`${SEQUENCE}:0..10`, 'Positions start at 1.'],
      [`${SEQUENCE}:20..10`, 'The start must not be after the end.'],
      [`${SEQUENCE}:1..3,001`, `${SEQUENCE} is 3,000 bp long.`],
    ]
    for (const [text, message] of tries) {
      await location.fill(text)
      await panel.getByRole('button', { name: 'Post' }).click()
      await expect(panel.getByText(message, { exact: true })).toBeVisible()
      await expect(location).toHaveAttribute('aria-invalid', 'true')
      await expect(location).toBeFocused()
    }
    expect(attempted.size).toBe(0)
    expect(threadParam(page)).toBeNull()

    // Typing clears the message; Cancel leaves nothing behind.
    await location.fill(TYPED.text)
    await expect(location).not.toHaveAttribute('aria-invalid', 'true')
    await expect(panel.locator('.field-error')).toHaveCount(0)
    await panel.getByRole('button', { name: 'Cancel' }).click()
    await expect(location).toHaveCount(0)
    await expect(panel.getByRole('button', { name: /^New comment/ })).toBeVisible()
    expect(attempted.size).toBe(0)
  })

  test('the rubber band fills the same field, which stays editable', async ({ page, signedIn }) => {
    await signedIn(author)
    await page.goto(URL_AT)
    const panel = panelOf(page)
    await commentOnRange(page)
    const location = panel.getByRole('textbox', { name: 'Location' })
    await expect(location).toHaveValue(new RegExp(`^${SEQUENCE}:[\\d,]+\\.\\.[\\d,]+$`))
    const heading = panel.getByRole('heading', { level: 4 })
    await expect(heading).toHaveText(`Comment on ${await location.inputValue()}`)
    await location.fill(TYPED.text)
    await expect(heading).toHaveText(`Comment on ${TYPED.shown}`)
    await panel.getByRole('button', { name: 'Cancel' }).click()
    expect(attempted.size).toBe(0)
  })
})
