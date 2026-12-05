import { mkdirSync, writeFileSync } from 'node:fs'

const out = new URL('../public/spike/', import.meta.url)
mkdirSync(out, { recursive: true })

let seed = 12345
const rand = () => {
  seed = (seed + 0x6d2b79f5) | 0
  let t = Math.imul(seed ^ (seed >>> 15), 1 | seed)
  t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296
}

const contigs = [
  ['ctgA', 3000],
  ['ctgB', 1500],
]
let fa = ''
let fai = ''
for (const [name, len] of contigs) {
  const header = `>${name}\n`
  fa += header
  const offset = fa.length
  let seq = ''
  for (let i = 0; i < len; i++) seq += 'ACGT'[Math.floor(rand() * 4)]
  for (let i = 0; i < len; i += 60) fa += seq.slice(i, i + 60) + '\n'
  fai += `${name}\t${len}\t${offset}\t60\t61\n`
}
writeFileSync(new URL('spike.fa', out), fa)
writeFileSync(new URL('spike.fa.fai', out), fai)

const f = (...c) => c.join('\t')
const gff = [
  '##gff-version 3',
  '##sequence-region ctgA 1 3000',
  '##sequence-region ctgB 1 1500',
  f('ctgA', 'spike', 'gene', 201, 1400, '.', '+', '.', 'ID=spkA;Name=spkA'),
  f('ctgA', 'spike', 'mRNA', 201, 1400, '.', '+', '.', 'ID=spkA-RA;Parent=spkA;Name=spkA-RA'),
  f('ctgA', 'spike', 'exon', 201, 400, '.', '+', '.', 'ID=spkA-RA-e1;Parent=spkA-RA'),
  f('ctgA', 'spike', 'CDS', 201, 400, '.', '+', '0', 'ID=spkA-RA-cds1;Parent=spkA-RA'),
  f('ctgA', 'spike', 'exon', 601, 800, '.', '+', '.', 'ID=spkA-RA-e2;Parent=spkA-RA'),
  f('ctgA', 'spike', 'CDS', 601, 800, '.', '+', '0', 'ID=spkA-RA-cds2;Parent=spkA-RA'),
  f('ctgA', 'spike', 'exon', 1001, 1400, '.', '+', '.', 'ID=spkA-RA-e3;Parent=spkA-RA'),
  f('ctgA', 'spike', 'CDS', 1001, 1400, '.', '+', '0', 'ID=spkA-RA-cds3;Parent=spkA-RA'),
  f('ctgA', 'spike', 'gene', 1601, 2800, '.', '-', '.', 'ID=spkB;Name=spkB'),
  f('ctgA', 'spike', 'mRNA', 1601, 2800, '.', '-', '.', 'ID=spkB-RA;Parent=spkB;Name=spkB-RA'),
  f('ctgA', 'spike', 'exon', 1601, 1800, '.', '-', '.', 'ID=spkB-RA-e3;Parent=spkB-RA'),
  f('ctgA', 'spike', 'CDS', 1601, 1800, '.', '-', '0', 'ID=spkB-RA-cds3;Parent=spkB-RA'),
  f('ctgA', 'spike', 'exon', 2001, 2200, '.', '-', '.', 'ID=spkB-RA-e2;Parent=spkB-RA'),
  f('ctgA', 'spike', 'CDS', 2001, 2200, '.', '-', '0', 'ID=spkB-RA-cds2;Parent=spkB-RA'),
  f('ctgA', 'spike', 'exon', 2501, 2800, '.', '-', '.', 'ID=spkB-RA-e1;Parent=spkB-RA'),
  f('ctgA', 'spike', 'CDS', 2501, 2800, '.', '-', '0', 'ID=spkB-RA-cds1;Parent=spkB-RA'),
  f('ctgB', 'spike', 'gene', 101, 900, '.', '+', '.', 'ID=spkC;Name=spkC'),
  f('ctgB', 'spike', 'mRNA', 101, 900, '.', '+', '.', 'ID=spkC-RA;Parent=spkC;Name=spkC-RA'),
  f('ctgB', 'spike', 'exon', 101, 400, '.', '+', '.', 'ID=spkC-RA-e1;Parent=spkC-RA'),
  f('ctgB', 'spike', 'exon', 601, 900, '.', '+', '.', 'ID=spkC-RA-e2;Parent=spkC-RA'),
  '',
].join('\n')
writeFileSync(new URL('genes.gff3', out), gff)
