import { expect, test } from '../support/fixtures.ts'
import { LinearGenomeView } from './pages/linear-genome-view.ts'

// The e2e stack has one assembly. A real two-genome switch (URL, remount, Back) is deferred to
// F5.1, which adds a second tiny fixture; GenomePage unit tests cover that behaviour meanwhile.
test.describe('assembly switcher', () => {
  test('shows the only assembly, selected, and using it changes nothing', async ({ page }) => {
    await page.goto('/')
    const view = new LinearGenomeView(page, { trackId: 'annotations-ncbi-refseq-e2e' })
    await view.waitForFeatures()

    const select = page.getByRole('combobox', { name: 'Genome' })
    await expect(select).toBeVisible()
    await expect(select).toBeEnabled()
    const options = select.getByRole('option')
    await expect(options).toHaveCount(1)
    await expect(options.first()).toHaveText('Spikeus testensis (GCF_000000001.1)')
    await expect(select).toHaveValue('GCF_000000001.1')

    const urlBefore = page.url()
    // Not selectOption(): Playwright dispatches a change event even for the already-selected
    // value, which a real user cannot do. Focusing and pressing a key that cannot move is the
    // real-user equivalent.
    await select.focus()
    await select.press('ArrowDown')
    expect(page.url()).toBe(urlBefore)
    await expect(view.locationBox).toHaveValue('NC_000001.1:1..5,000')
    await view.waitForFeatures()
  })
})
