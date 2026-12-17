import type { Locator, Page } from '@playwright/test'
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
    const [, sequence = '', first = '', last = ''] = /^Comment on (.+):([\d,]+)\.\.([\d,]+)$/.exec(before) ?? []
    await expect(panel.getByRole('combobox', { name: 'Sequence' })).toHaveValue(sequence)
    await expect(panel.getByRole('textbox', { name: 'Start' })).toHaveValue(first)
    await expect(panel.getByRole('textbox', { name: 'End' })).toHaveValue(last)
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

// Coordinate entry: "New comment…" opens an empty form whose Sequence, Start and End fields take the range. The posts
// are a fresh user's (throwawayUser), so alice's and bob's hourly budgets (see apiAs) are untouched; one user serves the
// whole describe. The range is 1,201..1,400 on NC_000002.1, between the rubber-band thread (1,501..1,800) and the start
// of the view; every test deletes what it made.
const TYPED = { start: '1,201', end: '1,400', shown: `${SEQUENCE}:1,201..1,400`, startBp: 1200, endBp: 1400 }
const WHOLE = 'Enter a whole number, like 1,201.'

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

  test('New comment…, choose the sequence, type Start and End, post: the heading shows the resolved range and a marker appears', async ({
    page,
    signedIn,
    pageProblems,
  }) => {
    await signedIn(author)
    await page.goto(URL_AT)
    const panel = panelOf(page)
    await expect(markers(page).locationBox).toHaveValue(/\.\./)
    await panel.getByRole('button', { name: /^New comment/ }).click()

    // An empty form, with the cursor in Sequence.
    const sequence = panel.getByRole('combobox', { name: 'Sequence' })
    const start = panel.getByRole('textbox', { name: 'Start' })
    const end = panel.getByRole('textbox', { name: 'End' })
    await expect(panel.getByRole('heading', { name: 'New comment', exact: true })).toBeVisible()
    await expect(sequence).toHaveValue('')
    await expect(start).toHaveValue('')
    await expect(end).toHaveValue('')
    await expect(sequence).toBeFocused()
    await expect(panel.getByRole('button', { name: /^New comment/ })).toHaveCount(0)

    // The heading follows the fields; commas are fine.
    await sequence.selectOption(SEQUENCE)
    await start.fill(TYPED.start)
    await end.fill(TYPED.end)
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
    expect(stored).toMatchObject({ sequence: SEQUENCE, start: TYPED.startBp, end: TYPED.endBp })

    const view = markers(page)
    await view.waitForFeatures()
    await view.waitForBlocks()
    expect((await view.rowsAt(1300)).length).toBeGreaterThan(0)
    expect(pageProblems.filter((p) => !isMarkersAbort(p))).toEqual([])
  })

  test('a bad value shows its message on its own field, sends nothing, and can be fixed in place', async ({
    page,
    signedIn,
  }) => {
    await signedIn(author)
    await page.goto(URL_AT)
    const panel = panelOf(page)
    await expect(markers(page).locationBox).toHaveValue(/\.\./)
    await panel.getByRole('button', { name: /^New comment/ }).click()
    const sequence = panel.getByRole('combobox', { name: 'Sequence' })
    const start = panel.getByRole('textbox', { name: 'Start' })
    const end = panel.getByRole('textbox', { name: 'End' })
    const comment = panel.getByRole('textbox', { name: 'Comment' })
    await comment.fill('Not posted yet.')
    const post = panel.getByRole('button', { name: 'Post' })

    // No sequence chosen: the message is on the select, which takes focus.
    await start.fill('1')
    await end.fill('10')
    await post.click()
    await expect(panel.getByText('Choose a sequence.', { exact: true })).toBeVisible()
    await expect(sequence).toHaveAttribute('aria-invalid', 'true')
    await expect(sequence).toBeFocused()
    await expect(start).not.toHaveAttribute('aria-invalid', 'true')
    await sequence.selectOption(SEQUENCE)
    await expect(sequence).not.toHaveAttribute('aria-invalid', 'true')

    const tries: { start: string; end: string; field: Locator; message: string; others: Locator[] }[] = [
      { start: 'nonsense', end: '10', field: start, message: WHOLE, others: [end] },
      { start: '1', end: '1e3', field: end, message: WHOLE, others: [start] },
      { start: '0', end: '10', field: start, message: 'Positions start at 1.', others: [end] },
      { start: '20', end: '10', field: start, message: 'The start must not be after the end.', others: [end] },
      { start: '1', end: '3,001', field: end, message: `${SEQUENCE} is 3,000 bp long.`, others: [start] },
    ]
    for (const { start: s, end: e, field, message, others } of tries) {
      await start.fill(s)
      await end.fill(e)
      await post.click()
      await expect(panel.getByText(message, { exact: true })).toBeVisible()
      await expect(field).toHaveAttribute('aria-invalid', 'true')
      await expect(field).toBeFocused()
      for (const other of others) await expect(other).not.toHaveAttribute('aria-invalid', 'true')
    }
    expect(attempted.size).toBe(0)
    expect(threadParam(page)).toBeNull()

    // Both positions bad: both messages show and Start takes focus.
    await start.fill('x')
    await end.fill('y')
    await post.click()
    await expect(panel.getByText(WHOLE, { exact: true })).toHaveCount(2)
    await expect(start).toBeFocused()

    // Start and End are checked together, so typing in either clears both messages; Cancel leaves nothing behind.
    await start.fill(TYPED.start)
    await expect(start).not.toHaveAttribute('aria-invalid', 'true')
    await expect(end).not.toHaveAttribute('aria-invalid', 'true')
    await end.fill(TYPED.end)
    await expect(panel.locator('.field-error')).toHaveCount(0)
    await panel.getByRole('button', { name: 'Cancel' }).click()
    await expect(sequence).toHaveCount(0)
    await expect(panel.getByRole('button', { name: /^New comment/ })).toBeVisible()
    expect(attempted.size).toBe(0)
  })

  test('the rubber band fills Sequence, Start and End, which stay editable', async ({ page, signedIn }) => {
    await signedIn(author)
    await page.goto(URL_AT)
    const panel = panelOf(page)
    await commentOnRange(page)
    const sequence = panel.getByRole('combobox', { name: 'Sequence' })
    const start = panel.getByRole('textbox', { name: 'Start' })
    const end = panel.getByRole('textbox', { name: 'End' })
    await expect(sequence).toHaveValue(SEQUENCE)
    await expect(start).toHaveValue(/^[\d,]+$/)
    await expect(end).toHaveValue(/^[\d,]+$/)
    const heading = panel.getByRole('heading', { level: 4 })
    await expect(heading).toHaveText(`Comment on ${SEQUENCE}:${await start.inputValue()}..${await end.inputValue()}`)
    await start.fill(TYPED.start)
    await end.fill(TYPED.end)
    await expect(heading).toHaveText(`Comment on ${TYPED.shown}`)
    await panel.getByRole('button', { name: 'Cancel' }).click()
    expect(attempted.size).toBe(0)
  })

  test('at 1280 px wide a 9-digit position shows in full in Start and End, and the chromosome label is not cut off', async ({
    page,
    signedIn,
  }) => {
    await page.setViewportSize({ width: 1280, height: 720 })
    await signedIn(author)
    await page.goto(URL_AT)
    const panel = panelOf(page)
    await expect(markers(page).locationBox).toHaveValue(/\.\./)
    await panel.getByRole('button', { name: /^New comment/ }).click()
    const sequence = panel.getByRole('combobox', { name: 'Sequence' })
    const start = panel.getByRole('textbox', { name: 'Start' })
    const end = panel.getByRole('textbox', { name: 'End' })
    await sequence.selectOption(SEQUENCE)
    await start.fill('123,456,789')
    await end.fill('987,654,321')
    await expect(start).toHaveValue('123,456,789')

    for (const box of [start, end]) {
      const widths = await box.evaluate((el: HTMLInputElement) => ({ scroll: el.scrollWidth, client: el.clientWidth }))
      expect(widths.scroll).toBeLessThanOrEqual(widths.client)
    }
    // The chosen option's text, measured in the select's own font, fits between its padding and the arrow.
    const fit = await sequence.evaluate((el: HTMLSelectElement) => {
      const label = el.selectedOptions.item(0)?.textContent ?? ''
      const style = getComputedStyle(el)
      const context = document.createElement('canvas').getContext('2d')
      if (!context) throw new Error('no canvas')
      context.font = style.font
      const arrow = 24
      const room = el.clientWidth - parseFloat(style.paddingLeft) - parseFloat(style.paddingRight) - arrow
      return { label, text: context.measureText(label).width, room }
    })
    expect(fit.label).toMatch(new RegExp(`^${SEQUENCE.replace('.', '\\.')}( \\(.+\\))?$`))
    expect(fit.text).toBeLessThanOrEqual(fit.room)
    // The three fields do not run past the panel.
    const panelBox = await panel.boundingBox()
    for (const field of [sequence, start, end]) {
      const fieldBox = await field.boundingBox()
      expect((fieldBox?.x ?? 0) + (fieldBox?.width ?? 0)).toBeLessThanOrEqual(
        (panelBox?.x ?? 0) + (panelBox?.width ?? 0),
      )
    }
    // Sequence has its own row; Start and End share the next one.
    const [seqBox, startBox, endBox] = await Promise.all([sequence, start, end].map((f) => f.boundingBox()))
    expect(startBox?.y).toBe(endBox?.y)
    expect(startBox?.y ?? 0).toBeGreaterThan((seqBox?.y ?? 0) + (seqBox?.height ?? 0) - 1)
    await panel.getByRole('button', { name: 'Cancel' }).click()
  })
})
