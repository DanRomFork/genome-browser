// @vitest-environment jsdom
import { render, screen, within } from '@testing-library/react'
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

type Sequence = Assembly['sequences'][number]

const SEQS: Sequence[] = [{ name: 'NC_000001.1', length: 1000, aliases: [] }]
const chromosomeProps = { sequences: SEQS, viewRefName: 'NC_000001.1', onSelectChromosome: () => undefined }

const a = assembly('GCF_000000001.1', 'Culex quinquefasciatus')
const b = assembly('GCF_000000002.1', 'Aedes aegypti')

describe('AssemblySwitcher', () => {
  it('is a combobox named "Genome" with one option per assembly', () => {
    render(
      <AssemblySwitcher assemblies={[a, b]} current={a.accession} onSelect={() => undefined} {...chromosomeProps} />,
    )
    const select = screen.getByRole('combobox', { name: 'Genome' })
    const options = within(select).getAllByRole('option')
    expect(options.map((o) => o.textContent)).toEqual([
      'Culex quinquefasciatus x (GCF_000000001.1)',
      'Aedes aegypti x (GCF_000000002.1)',
    ])
    expect(options.map((o) => o.getAttribute('value'))).toEqual([a.accession, b.accession])
    expect((select as HTMLSelectElement).value).toBe(a.accession)
  })

  it('selects the current assembly, wherever it is in the list', () => {
    render(
      <AssemblySwitcher assemblies={[a, b]} current={b.accession} onSelect={() => undefined} {...chromosomeProps} />,
    )
    expect(screen.getByRole<HTMLSelectElement>('combobox', { name: 'Genome' }).value).toBe(b.accession)
    expect(screen.getByRole<HTMLOptionElement>('option', { name: /Aedes/ }).selected).toBe(true)
  })

  it('calls onSelect with the accession of the chosen option', async () => {
    const user = userEvent.setup()
    const onSelect = vi.fn()
    render(<AssemblySwitcher assemblies={[a, b]} current={a.accession} onSelect={onSelect} {...chromosomeProps} />)
    await user.selectOptions(screen.getByRole('combobox', { name: 'Genome' }), b.accession)
    expect(onSelect).toHaveBeenCalledTimes(1)
    expect(onSelect).toHaveBeenCalledWith(b.accession)
  })

  it('stays enabled with a single assembly', () => {
    render(<AssemblySwitcher assemblies={[a]} current={a.accession} onSelect={() => undefined} {...chromosomeProps} />)
    const select = screen.getByRole<HTMLSelectElement>('combobox', { name: 'Genome' })
    expect(select.disabled).toBe(false)
    expect(within(select).getAllByRole('option')).toHaveLength(1)
  })
})

describe('AssemblySwitcher chromosome list', () => {
  const seqs: Sequence[] = [
    { name: 'NC_000001.1', length: 5000, aliases: ['1', 'chr1'] },
    { name: 'NW_000003.1', length: 900, aliases: ['scaf3'] },
    { name: 'NC_000002.1', length: 3000, aliases: [] },
    { name: 'NC_000003.1', length: 2000, aliases: ['NC_000003.1', 'x'] },
    { name: 'NC_000004.1', length: 2000, aliases: ['Ünï'] },
  ]
  function show(
    sequences: Sequence[],
    viewRefName: string,
    onSelectChromosome: (s: Sequence) => void = () => undefined,
  ) {
    render(
      <AssemblySwitcher
        assemblies={[a]}
        current={a.accession}
        onSelect={() => undefined}
        sequences={sequences}
        viewRefName={viewRefName}
        onSelectChromosome={onSelectChromosome}
      />,
    )
    return screen.queryByRole<HTMLSelectElement>('combobox', { name: 'Chromosome' })
  }

  it('lists only NC_ sequences in catalog order, with the first alias when useful', () => {
    const select = show(seqs, 'NC_000001.1')
    if (!select) throw new Error('no chromosome select')
    const options = within(select).getAllByRole('option')
    expect(options.map((o) => o.textContent)).toEqual(['NC_000001.1 (1)', 'NC_000002.1', 'NC_000003.1', 'NC_000004.1'])
    expect(options.map((o) => o.getAttribute('value'))).toEqual([
      'NC_000001.1',
      'NC_000002.1',
      'NC_000003.1',
      'NC_000004.1',
    ])
    expect(select.value).toBe('NC_000001.1')
    expect(options.some((o) => o.textContent.includes('NW_'))).toBe(false)
  })

  it('is hidden when there are no NC_ sequences', () => {
    expect(show([{ name: 'NW_000003.1', length: 10, aliases: [] }], 'NW_000003.1')).toBeNull()
    expect(screen.getAllByRole('combobox')).toHaveLength(1)
  })

  it('is hidden for an empty sequence list', () => {
    expect(show([], '')).toBeNull()
  })

  it('is shown with a single chromosome', () => {
    const select = show([{ name: 'NC_000001.1', length: 10, aliases: [] }], 'NC_000001.1')
    expect(select).not.toBeNull()
    expect(select?.disabled).toBe(false)
  })

  it('selects a disabled "Other sequence" when the view is on a scaffold', () => {
    const select = show(seqs, 'NW_000003.1')
    if (!select) throw new Error('no chromosome select')
    const other = within(select).getByRole<HTMLOptionElement>('option', { name: 'Other sequence' })
    expect(other.disabled).toBe(true)
    expect(other.selected).toBe(true)
    expect(within(select).getAllByRole('option')).toHaveLength(5)
  })

  it('has no "Other sequence" when the view is on a chromosome', () => {
    show(seqs, 'NC_000002.1')
    expect(screen.queryByRole('option', { name: 'Other sequence' })).toBeNull()
    expect(screen.getByRole<HTMLSelectElement>('combobox', { name: 'Chromosome' }).value).toBe('NC_000002.1')
  })

  it('calls onSelectChromosome with the chosen sequence', async () => {
    const user = userEvent.setup()
    const onSelectChromosome = vi.fn()
    const select = show(seqs, 'NW_000003.1', onSelectChromosome)
    if (!select) throw new Error('no chromosome select')
    await user.selectOptions(select, 'NC_000002.1')
    expect(onSelectChromosome).toHaveBeenCalledTimes(1)
    expect(onSelectChromosome).toHaveBeenCalledWith(seqs[2])
  })
})
