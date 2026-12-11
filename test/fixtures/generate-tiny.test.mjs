import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';
import { generate, ASSEMBLY_DIR } from './generate-tiny.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const committedRoot = path.join(here, 'tiny');
const committed = path.join(committedRoot, ...ASSEMBLY_DIR.split('/'));
const P = 'GCF_000000001.1_spike';
const EXPECTED = [`${P}_assembly_report.txt`, `${P}_genomic.fna.gz`, `${P}_genomic.gff.gz`, 'md5checksums.txt'];
const LENGTHS = { 'NC_000001.1': 5000, 'NC_000002.1': 3000, 'NW_000003.1': 800 };

const read = (n) => fs.readFileSync(path.join(committed, n));
const tmp = () => fs.mkdtempSync(path.join(os.tmpdir(), 'tiny-'));

// Returns names of files that differ (by bytes or presence) between two dirs.
function diffDirs(a, b) {
  const names = new Set([...fs.readdirSync(a), ...fs.readdirSync(b)]);
  return [...names].filter((n) => {
    const pa = path.join(a, n), pb = path.join(b, n);
    return !fs.existsSync(pa) || !fs.existsSync(pb) || !fs.readFileSync(pa).equals(fs.readFileSync(pb));
  });
}

function parseFasta() {
  const text = zlib.gunzipSync(read(`${P}_genomic.fna.gz`)).toString('latin1');
  const recs = [];
  for (const line of text.split('\n').slice(0, -1)) {
    if (line.startsWith('>')) recs.push({ header: line.slice(1), lines: [] });
    else recs.at(-1).lines.push(line);
  }
  return { text, recs };
}

function parseGff() {
  const text = zlib.gunzipSync(read(`${P}_genomic.gff.gz`)).toString('utf8');
  const feats = text.split('\n').filter((l) => l && !l.startsWith('#')).map((l) => {
    const c = l.split('\t');
    assert.equal(c.length, 9, l);
    const attrs = Object.fromEntries(c[8].split(';').map((kv) => kv.split('=')));
    return { seq: c[0], source: c[1], type: c[2], start: +c[3], end: +c[4], strand: c[6], attrs, line: l };
  });
  return { text, feats };
}

test('committed tree contains exactly the four files', () => {
  assert.deepEqual(fs.readdirSync(committed).sort(), EXPECTED);
  assert.deepEqual(fs.readdirSync(committedRoot), ['genomes']);
});

test('regeneration is byte-identical to committed files', () => {
  const out = tmp();
  try {
    const dir = generate(out);
    assert.deepEqual(diffDirs(dir, committed), []);
  } finally { fs.rmSync(out, { recursive: true, force: true }); }
});

test('mutation sanity: flipped byte is detected', () => {
  const out = tmp();
  try {
    const dir = generate(out);
    const f = path.join(dir, `${P}_genomic.fna.gz`);
    const b = fs.readFileSync(f);
    b[Math.floor(b.length / 2)] ^= 0x01;
    fs.writeFileSync(f, b);
    assert.deepEqual(diffDirs(dir, committed), [`${P}_genomic.fna.gz`]);
  } finally { fs.rmSync(out, { recursive: true, force: true }); }
});

test('gzip header is deterministic and files have no CR', () => {
  for (const n of [`${P}_genomic.fna.gz`, `${P}_genomic.gff.gz`]) {
    assert.deepEqual([...read(n).subarray(0, 10)], [0x1f, 0x8b, 8, 0, 0, 0, 0, 0, 0, 0xff]);
  }
  for (const n of ['md5checksums.txt', `${P}_assembly_report.txt`]) assert.ok(!read(n).includes(13), n);
  assert.ok(!parseGff().text.includes('\r'));
  assert.ok(!parseFasta().text.includes('\r'));
});

test('md5checksums.txt matches the committed bytes', () => {
  const lines = read('md5checksums.txt').toString().split('\n');
  assert.equal(lines.pop(), '');
  const names = EXPECTED.filter((n) => n !== 'md5checksums.txt');
  assert.equal(lines.length, names.length);
  lines.forEach((line, i) => {
    const m = /^([0-9a-f]{32}) {2}\.\/(.+)$/.exec(line);
    assert.ok(m, line);
    assert.equal(m[2], names[i]); // sorted by filename
    assert.equal(m[1], crypto.createHash('md5').update(read(m[2])).digest('hex'));
  });
});

test('FASTA: 3 records, expected lengths, 80-col lines, ACGT only', () => {
  const { recs } = parseFasta();
  assert.deepEqual(recs.map((r) => r.header.split(' ')[0]), Object.keys(LENGTHS));
  for (const r of recs) {
    const name = r.header.split(' ')[0];
    assert.match(r.header, /^\S+ Spikeus testensis .*, synthetic sequence$/);
    r.lines.forEach((l, i) => {
      assert.match(l, /^[ACGT]+$/);
      assert.ok(l.length <= 80);
      if (i < r.lines.length - 1) assert.equal(l.length, 80);
    });
    assert.equal(r.lines.join('').length, LENGTHS[name]);
  }
});

test('GFF: sequence-region and region lines match lengths', () => {
  const { text, feats } = parseGff();
  assert.ok(text.startsWith('##gff-version 3\n'));
  for (const [n, len] of Object.entries(LENGTHS)) {
    assert.ok(text.includes(`##sequence-region ${n} 1 ${len}\n`));
    const regions = feats.filter((f) => f.type === 'region' && f.seq === n);
    assert.equal(regions.length, 1);
    assert.equal(regions[0].start, 1);
    assert.equal(regions[0].end, len);
    assert.equal(regions[0].source, 'RefSeq');
  }
  assert.equal(feats.filter((f) => f.type === 'region' && f.attrs.genome === 'chromosome').length, 2);
  assert.deepEqual([...new Set(feats.map((f) => f.type))].sort(), ['cDNA_match', 'exon', 'gene', 'mRNA', 'region']);
  // exactly one NCBI-style alignment record: parentless, UUID ID, a Target, spanning the first gene (import.sh drops it)
  const aln = feats.filter((f) => f.type === 'cDNA_match');
  assert.equal(aln.length, 1);
  assert.equal(aln[0].source, 'RefSeq');
  assert.match(aln[0].attrs.ID, /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/);
  assert.ok(aln[0].attrs.Target);
  assert.equal(aln[0].attrs.Parent, undefined);
  const firstGene = feats.find((f) => f.type === 'gene');
  assert.equal(aln[0].seq, firstGene.seq);
  assert.equal(aln[0].start, firstGene.start);
  assert.equal(aln[0].end, firstGene.end);
});

test('GFF: NCBI grouping, genes ascending, parents first, not globally start-sorted', () => {
  const order = Object.keys(LENGTHS);
  const { feats } = parseGff();
  // seqids contiguous and in FASTA order
  const seqs = feats.map((f) => f.seq).filter((x, i, arr) => i === 0 || arr[i - 1] !== x);
  assert.deepEqual(seqs, order);
  // genes ascending by start within each seqid
  for (const n of order) {
    const starts = feats.filter((f) => f.type === 'gene' && f.seq === n).map((f) => f.start);
    assert.deepEqual(starts, [...starts].sort((a, b) => a - b));
  }
  // every feature appears after its Parent
  const seen = new Set();
  for (const f of feats) {
    if (f.attrs.Parent) assert.ok(seen.has(f.attrs.Parent), f.line);
    seen.add(f.attrs.ID);
  }
  // exons directly follow their own mRNA, numbered ascending in file order
  for (const m of feats.filter((f) => f.type === 'mRNA')) {
    const i = feats.indexOf(m);
    const kids = [];
    for (let j = i + 1; feats[j] && feats[j].type === 'exon'; j++) kids.push(feats[j]);
    assert.ok(kids.length > 0);
    assert.ok(kids.every((e) => e.attrs.Parent === m.attrs.ID));
    kids.forEach((e, k) => assert.equal(e.attrs.ID, `${m.attrs.ID.replace('rna-', 'exon-')}-${k + 1}`));
  }
  // deliberately NOT globally start-sorted, so the import sort step is exercised
  let outOfOrder = 0;
  for (let i = 1; i < feats.length; i++) {
    if (feats[i].seq === feats[i - 1].seq && feats[i].start < feats[i - 1].start) outOfOrder++;
  }
  assert.ok(outOfOrder > 0);
});

test('GFF: edge cases are present', () => {
  const { feats } = parseGff();
  const genes = feats.filter((f) => f.type === 'gene');
  const exonsOf = (acc) => feats.filter((f) => f.type === 'exon' && f.attrs.Parent === `rna-${acc}`);
  const byName = (n) => genes.find((g) => g.attrs.Name === n);

  // alternative splicing: two transcripts of one gene with different exon sets
  const t1 = exonsOf('XM_900001.1'), t2 = exonsOf('XM_900002.1');
  assert.equal(t1.length, 3);
  assert.equal(t2.length, 2);
  assert.equal(feats.filter((f) => f.type === 'mRNA' && f.attrs.Parent === 'gene-LOC900001').length, 2);

  // overlapping genes on opposite strands
  const a = byName('orxA'), b = byName('orxB');
  assert.ok(a.seq === b.seq && a.start <= b.end && b.start <= a.end && a.strand !== b.strand);

  // minus-strand gene: exon 1 is the highest coordinates
  const minus = exonsOf('XM_900003.1');
  assert.equal(b.strand, '-');
  const e1 = minus.find((e) => e.attrs.ID === 'exon-XM_900003.1-1');
  assert.deepEqual([e1.start, e1.end], [2101, 2300]);
  assert.equal(minus.find((e) => e.attrs.ID === 'exon-XM_900003.1-3').start, 1101);
  assert.deepEqual(minus.map((e) => e.start), [2101, 1601, 1101]);
  const scaf = feats.find((f) => f.type === 'region' && f.seq === 'NW_000003.1');
  assert.equal(scaf.attrs.genome, 'genomic');

  // single-exon transcript
  assert.equal(exonsOf('XM_900004.1').length, 1);

  // gene ending at last base of its sequence
  const d = byName('orxD');
  assert.equal(d.end, LENGTHS[d.seq]);

  // sequence without genes
  assert.equal(genes.filter((g) => g.seq === 'NW_000003.1').length, 0);

  // attribute shape
  assert.equal(a.attrs.ID, 'gene-LOC900001');
  assert.equal(a.attrs.Dbxref, 'GeneID:900001');
  assert.equal(a.attrs.gene_biotype, 'protein_coding');
  assert.ok(feats.every((f) => f.type === 'region' || f.type === 'cDNA_match' || f.source === 'Gnomon'));
});

test('assembly report rows match FASTA names and lengths', () => {
  const lines = read(`${P}_assembly_report.txt`).toString().split('\n');
  assert.equal(lines.pop(), '');
  const comments = lines.filter((l) => l.startsWith('#'));
  for (const s of ['Assembly name:  spike', 'Spikeus testensis (synthetic)', 'Taxid:          900000',
    'Assembly level: Chromosome', 'RefSeq assembly accession: GCF_000000001.1',
    'GenBank assembly accession: GCA_000000001.1']) {
    assert.ok(comments.some((l) => l.includes(s)), s);
  }
  assert.ok(comments.includes('# Sequence-Name\tSequence-Role\tAssigned-Molecule\tAssigned-Molecule-Location/Type\tGenBank-Accn\tRelationship\tRefSeq-Accn\tAssembly-Unit\tSequence-Length\tUCSC-style-name'));
  const rows = lines.filter((l) => !l.startsWith('#')).map((l) => l.split('\t'));
  assert.deepEqual(rows, [
    ['1', 'assembled-molecule', '1', 'Chromosome', 'CM900001.1', '=', 'NC_000001.1', 'Primary Assembly', '5000', 'chr1'],
    ['2', 'assembled-molecule', '2', 'Chromosome', 'CM900002.1', '=', 'NC_000002.1', 'Primary Assembly', '3000', 'chr2'],
    ['scaffold3', 'unplaced-scaffold', 'na', 'na', 'JAAAAA900003.1', '=', 'NW_000003.1', 'Primary Assembly', '800', 'na'],
  ]);
  const { recs } = parseFasta();
  rows.forEach((r, i) => {
    assert.equal(r[6], recs[i].header.split(' ')[0]);
    assert.equal(+r[8], recs[i].lines.join('').length);
  });
});
