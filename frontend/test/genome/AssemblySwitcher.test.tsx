// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it, vi } from 'vitest'
import type { Assembly } from '../../src/api/catalog'
import { AssemblySwitcher } from '../../src/genome/AssemblySwitcher'

function assembly(accession: string, organism: string): Assembly {
  return {
    accession,
    name: 'x',
    source: 'NCBI RefSeq',
    organism: { scientific_name: organism, taxon_id: 1 },
    sequences: [{ name: 'NC_000001.1', length: 1000, aliases: [] }],
    annotation_sets: [],
  }
}

const a = assembly('GCF_000000001.1', 'Culex quinquefasciatus')
const b = assembly('GCF_000000002.1', 'Aedes aegypti')

describe('AssemblySwitcher', () => {
  it('is a combobox named "Genome" with one option per assembly', () => {
    render(<AssemblySwitcher assemblies={[a, b]} current={a.accession} onSelect={() => undefined} />)
    const select = screen.getByRole('combobox', { name: 'Genome' })
    const options = screen.getAllByRole('option')
    expect(options.map((o) => o.textContent)).toEqual([
      'Culex quinquefasciatus x (GCF_000000001.1)',
      'Aedes aegypti x (GCF_000000002.1)',
    ])
    expect(options.map((o) => o.getAttribute('value'))).toEqual([a.accession, b.accession])
    expect((select as HTMLSelectElement).value).toBe(a.accession)
  })

  it('selects the current assembly, wherever it is in the list', () => {
    render(<AssemblySwitcher assemblies={[a, b]} current={b.accession} onSelect={() => undefined} />)
    expect(screen.getByRole<HTMLSelectElement>('combobox', { name: 'Genome' }).value).toBe(b.accession)
    expect(screen.getByRole<HTMLOptionElement>('option', { name: /Aedes/ }).selected).toBe(true)
  })

  it('calls onSelect with the accession of the chosen option', async () => {
    const user = userEvent.setup()
    const onSelect = vi.fn()
    render(<AssemblySwitcher assemblies={[a, b]} current={a.accession} onSelect={onSelect} />)
    await user.selectOptions(screen.getByRole('combobox', { name: 'Genome' }), b.accession)
    expect(onSelect).toHaveBeenCalledTimes(1)
    expect(onSelect).toHaveBeenCalledWith(b.accession)
  })

  it('stays enabled with a single assembly', () => {
    render(<AssemblySwitcher assemblies={[a]} current={a.accession} onSelect={() => undefined} />)
    const select = screen.getByRole<HTMLSelectElement>('combobox', { name: 'Genome' })
    expect(select.disabled).toBe(false)
    expect(screen.getAllByRole('option')).toHaveLength(1)
  })
})
