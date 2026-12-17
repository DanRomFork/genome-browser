import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';
import { generate, ASSEMBLIES, ASSEMBLY_DIR, ACCESSION } from './generate-tiny.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const committedRoot = path.join(here, 'tiny');
const dirOf = (asm) => path.join(committedRoot, ...asm.dir.split('/'));
const expectedFiles = (asm) =>
  [`${asm.prefix}_assembly_report.txt`, `${asm.prefix}_genomic.fna.gz`, `${asm.prefix}_genomic.gff.gz`, 'md5checksums.txt'];

const tmp = () => fs.mkdtempSync(path.join(os.tmpdir(), 'tiny-'));

// Returns names of files that differ (by bytes or presence) between two dirs.
function diffDirs(a, b) {
  const names = new Set([...fs.readdirSync(a), ...fs.readdirSync(b)]);
  return [...names].filter((n) => {
    const pa = path.join(a, n), pb = path.join(b, n);
    return !fs.existsSync(pa) || !fs.existsSync(pb) || !fs.readFileSync(pa).equals(fs.readFileSync(pb));
  });
}

// Per-assembly view of the committed files.
function load(asm) {
  const dir = dirOf(asm);
  const read = (n) => fs.readFileSync(path.join(dir, n));
  const P = asm.prefix;
  const fastaText = zlib.gunzipSync(read(`${P}_genomic.fna.gz`)).toString('latin1');
  const recs = [];
  for (const line of fastaText.split('\n').slice(0, -1)) {
    if (line.startsWith('>')) recs.push({ header: line.slice(1), lines: [] });
    else recs.at(-1).lines.push(line);
  }
  const gffText = zlib.gunzipSync(read(`${P}_genomic.gff.gz`)).toString('utf8');
  const feats = gffText.split('\n').filter((l) => l && !l.startsWith('#')).map((l) => {
    const c = l.split('\t');
    assert.equal(c.length, 9, l);
    const attrs = Object.fromEntries(c[8].split(';').map((kv) => kv.split('=')));
    return { seq: c[0], source: c[1], type: c[2], start: +c[3], end: +c[4], strand: c[6], attrs, line: l };
  });
  const lengths = Object.fromEntries(asm.sequences.map((s) => [s.name, s.length]));
  return { asm, dir, read, P, fasta: { text: fastaText, recs }, gff: { text: gffText, feats }, lengths };
}

test('spike exports stay consistent with ASSEMBLIES[0]', () => {
  assert.equal(ASSEMBLIES.length, 2);
  assert.equal(ASSEMBLIES[0].accession, ACCESSION);
  assert.equal(ASSEMBLIES[0].dir, ASSEMBLY_DIR);
});

test('sequence names are unique across assemblies', () => {
  const names = ASSEMBLIES.flatMap((a) => a.sequences.map((s) => s.name));
  assert.equal(new Set(names).size, names.length);
  assert.equal(new Set(ASSEMBLIES.map((a) => a.accession)).size, ASSEMBLIES.length);
  assert.equal(new Set(ASSEMBLIES.map((a) => a.taxid)).size, ASSEMBLIES.length);
  const geneIds = ASSEMBLIES.flatMap((a) => a.genes.map((g) => g.id));
  assert.equal(new Set(geneIds).size, geneIds.length);
});

test('second organism sorts after the first in byte order (catalog lists the spike first)', () => {
  const [first, second] = ASSEMBLIES.map((a) => Buffer.from(a.organism, 'utf8'));
  assert.equal(ASSEMBLIES[0].organism, 'Spikeus testensis');
  assert.ok(Buffer.compare(first, second) < 0);
  // also under locale collation, which is what a non-C Postgres database would use
  assert.ok(ASSEMBLIES[0].organism.localeCompare(ASSEMBLIES[1].organism, 'en') < 0);
});

test('only the first assembly has a cDNA_match record', () => {
  const [spike, other] = ASSEMBLIES.map(load);
  assert.equal(spike.gff.feats.filter((f) => f.type === 'cDNA_match').length, 1);
  assert.equal(other.gff.feats.filter((f) => f.type === 'cDNA_match').length, 0);
  assert.ok(!other.gff.text.includes('cDNA_match'));
  assert.ok(!other.gff.text.includes('Target='));
  assert.ok(!other.gff.text.includes('alignment'));
});

test('committed tree has exactly the two assemblies', () => {
  assert.deepEqual(fs.readdirSync(committedRoot), ['genomes']);
  const files = [];
  (function walk(d) {
    for (const e of fs.readdirSync(d, { withFileTypes: true })) {
      if (e.isDirectory()) walk(path.join(d, e.name)); else files.push(path.relative(committedRoot, path.join(d, e.name)).split(path.sep).join('/'));
    }
  })(committedRoot);
  assert.deepEqual(files.sort(), ASSEMBLIES.flatMap((a) => expectedFiles(a).map((n) => `${a.dir}/${n}`)).sort());
});

test('regeneration is byte-identical to committed files', () => {
  const out = tmp();
  try {
    const dirs = generate(out);
    assert.equal(dirs.length, ASSEMBLIES.length);
    ASSEMBLIES.forEach((asm, i) => {
      assert.equal(dirs[i], path.join(out, ...asm.dir.split('/')));
      assert.deepEqual(diffDirs(dirs[i], dirOf(asm)), [], asm.accession);
    });
  } finally { fs.rmSync(out, { recursive: true, force: true }); }
});

test('mutation sanity: flipped byte is detected, only in that assembly', () => {
  for (const [target, victim] of ASSEMBLIES.entries()) {
    const out = tmp();
    try {
      const dirs = generate(out);
      const f = path.join(dirs[target], `${victim.prefix}_genomic.fna.gz`);
      const b = fs.readFileSync(f);
      b[Math.floor(b.length / 2)] ^= 0x01;
      fs.writeFileSync(f, b);
      ASSEMBLIES.forEach((asm, i) => {
        assert.deepEqual(diffDirs(dirs[i], dirOf(asm)), i === target ? [`${asm.prefix}_genomic.fna.gz`] : []);
      });
    } finally { fs.rmSync(out, { recursive: true, force: true }); }
  }
});

test('each committed assembly dir contains exactly the four files', () => {
  for (const asm of ASSEMBLIES) assert.deepEqual(fs.readdirSync(dirOf(asm)).sort(), expectedFiles(asm).sort(), asm.accession);
});

for (const asm of ASSEMBLIES) {
  const A = () => load(asm);
  const tag = asm.accession;

  test(`${tag}: gzip header is deterministic and files have no CR`, () => {
    const { read, P, gff, fasta } = A();
    for (const n of [`${P}_genomic.fna.gz`, `${P}_genomic.gff.gz`]) {
      assert.deepEqual([...read(n).subarray(0, 10)], [0x1f, 0x8b, 8, 0, 0, 0, 0, 0, 0, 0xff]);
    }
    for (const n of ['md5checksums.txt', `${P}_assembly_report.txt`]) assert.ok(!read(n).includes(13), n);
    assert.ok(!gff.text.includes('\r'));
    assert.ok(!fasta.text.includes('\r'));
    for (const t of [gff.text, read('md5checksums.txt').toString('utf8'), read(`${P}_assembly_report.txt`).toString('utf8')]) {
      assert.ok(!t.includes('\uFFFD'));
    }
  });

  test(`${tag}: md5checksums.txt matches the committed bytes`, () => {
    const { read } = A();
    const lines = read('md5checksums.txt').toString().split('\n');
    assert.equal(lines.pop(), '');
    const names = expectedFiles(asm).filter((n) => n !== 'md5checksums.txt');
    assert.equal(lines.length, names.length);
    lines.forEach((line, i) => {
      const m = /^([0-9a-f]{32}) {2}\.\/(.+)$/.exec(line);
      assert.ok(m, line);
      assert.equal(m[2], names[i]); // sorted by filename
      assert.equal(m[1], crypto.createHash('md5').update(read(m[2])).digest('hex'));
    });
  });

  test(`${tag}: FASTA records, expected lengths, 80-col lines, ACGT only`, () => {
    const { fasta, lengths } = A();
    assert.deepEqual(fasta.recs.map((r) => r.header.split(' ')[0]), Object.keys(lengths));
    for (const r of fasta.recs) {
      const name = r.header.split(' ')[0];
      assert.ok(r.header.startsWith(`${name} ${asm.organism} `), r.header);
      assert.match(r.header, /, synthetic sequence$/);
      r.lines.forEach((l, i) => {
        assert.match(l, /^[ACGT]+$/);
        assert.ok(l.length <= 80);
        if (i < r.lines.length - 1) assert.equal(l.length, 80);
      });
      assert.equal(r.lines.join('').length, lengths[name]);
    }
  });

  test(`${tag}: GFF sequence-region and region lines match lengths`, () => {
    const { gff, lengths } = A();
    assert.ok(gff.text.startsWith('##gff-version 3\n'));
    for (const [n, len] of Object.entries(lengths)) {
      assert.ok(gff.text.includes(`##sequence-region ${n} 1 ${len}\n`));
      const regions = gff.feats.filter((f) => f.type === 'region' && f.seq === n);
      assert.equal(regions.length, 1);
      assert.equal(regions[0].start, 1);
      assert.equal(regions[0].end, len);
      assert.equal(regions[0].source, 'RefSeq');
      assert.equal(regions[0].attrs.Dbxref, `taxon:${asm.taxid}`);
    }
    const nChr = asm.sequences.filter((s) => s.report[3] === 'Chromosome').length;
    assert.equal(gff.feats.filter((f) => f.type === 'region' && f.attrs.genome === 'chromosome').length, nChr);
    const types = ['exon', 'gene', 'mRNA', 'region', ...(asm.alignment ? ['cDNA_match'] : [])].sort();
    assert.deepEqual([...new Set(gff.feats.map((f) => f.type))].sort(), types);
  });

  test(`${tag}: GFF genes and exons match the spec`, () => {
    const { gff } = A();
    const genes = gff.feats.filter((f) => f.type === 'gene');
    assert.equal(genes.length, asm.genes.length);
    for (const g of asm.genes) {
      const f = genes.find((x) => x.attrs.ID === `gene-${g.id}`);
      assert.ok(f, g.id);
      assert.deepEqual([f.seq, f.start, f.end, f.strand, f.attrs.Name, f.attrs.Dbxref], [g.seq, g.start, g.end, g.strand, g.name, `GeneID:${g.geneId}`]);
      for (const m of g.mrnas) {
        const exons = gff.feats.filter((e) => e.type === 'exon' && e.attrs.Parent === `rna-${m.acc}`);
        const want = g.strand === '-' ? [...m.exons].reverse() : m.exons;
        assert.deepEqual(exons.map((e) => [e.start, e.end]), want);
        for (const e of exons) assert.ok(e.start >= g.start && e.end <= g.end);
      }
    }
    // gene ends inside its sequence
    const len = Object.fromEntries(asm.sequences.map((s) => [s.name, s.length]));
    for (const g of genes) assert.ok(g.end <= len[g.seq]);
    assert.ok(gff.feats.every((f) => f.type === 'region' || f.type === 'cDNA_match' || f.source === 'Gnomon'));
  });

  test(`${tag}: GFF NCBI grouping, genes ascending, parents first`, () => {
    const order = asm.sequences.map((s) => s.name);
    const { feats } = A().gff;
    const seqs = feats.map((f) => f.seq).filter((x, i, arr) => i === 0 || arr[i - 1] !== x);
    assert.deepEqual(seqs, order);
    for (const n of order) {
      const starts = feats.filter((f) => f.type === 'gene' && f.seq === n).map((f) => f.start);
      assert.deepEqual(starts, [...starts].sort((a, b) => a - b));
    }
    const seen = new Set();
    for (const f of feats) {
      if (f.attrs.Parent) assert.ok(seen.has(f.attrs.Parent), f.line);
      seen.add(f.attrs.ID);
    }
    for (const m of feats.filter((f) => f.type === 'mRNA')) {
      const i = feats.indexOf(m);
      const kids = [];
      for (let j = i + 1; feats[j] && feats[j].type === 'exon'; j++) kids.push(feats[j]);
      assert.ok(kids.length > 0);
      assert.ok(kids.every((e) => e.attrs.Parent === m.attrs.ID));
      kids.forEach((e, k) => assert.equal(e.attrs.ID, `${m.attrs.ID.replace('rna-', 'exon-')}-${k + 1}`));
    }
  });

  test(`${tag}: assembly report rows match FASTA names and lengths`, () => {
    const { read, P, fasta } = A();
    const lines = read(`${P}_assembly_report.txt`).toString().split('\n');
    assert.equal(lines.pop(), '');
    const comments = lines.filter((l) => l.startsWith('#'));
    for (const s of [`Assembly name:  ${asm.name}`, `${asm.organism} (synthetic)`, `Taxid:          ${asm.taxid}`,
      'Assembly level: Chromosome', `RefSeq assembly accession: ${asm.accession}`,
      `GenBank assembly accession: ${asm.genbank}`]) {
      assert.ok(comments.some((l) => l.includes(s)), s);
    }
    assert.ok(comments.includes('# Sequence-Name\tSequence-Role\tAssigned-Molecule\tAssigned-Molecule-Location/Type\tGenBank-Accn\tRelationship\tRefSeq-Accn\tAssembly-Unit\tSequence-Length\tUCSC-style-name'));
    const rows = lines.filter((l) => !l.startsWith('#')).map((l) => l.split('\t'));
    assert.deepEqual(rows, asm.sequences.map((s) => {
      const [n, role, mol, loc, gb, ucsc] = s.report;
      return [n, role, mol, loc, gb, '=', s.name, 'Primary Assembly', String(s.length), ucsc];
    }));
    rows.forEach((r, i) => {
      assert.equal(r[6], fasta.recs[i].header.split(' ')[0]);
      assert.equal(+r[8], fasta.recs[i].lines.join('').length);
    });
  });
}

// Spike-specific edge cases (pinned to literal values, independent of the spec data).
test('spike: pinned lengths, alignment record and edge cases', () => {
  const { gff, lengths } = load(ASSEMBLIES[0]);
  assert.deepEqual(lengths, { 'NC_000001.1': 5000, 'NC_000002.1': 3000, 'NW_000003.1': 800 });
  const feats = gff.feats;
  const aln = feats.filter((f) => f.type === 'cDNA_match');
  assert.equal(aln.length, 1);
  assert.equal(aln[0].source, 'RefSeq');
  assert.match(aln[0].attrs.ID, /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/);
  assert.ok(aln[0].attrs.Target);
  assert.equal(aln[0].attrs.Parent, undefined);
  const firstGene = feats.find((f) => f.type === 'gene');
  assert.deepEqual([aln[0].seq, aln[0].start, aln[0].end], [firstGene.seq, firstGene.start, firstGene.end]);

  const genes = feats.filter((f) => f.type === 'gene');
  const exonsOf = (acc) => feats.filter((f) => f.type === 'exon' && f.attrs.Parent === `rna-${acc}`);
  const byName = (n) => genes.find((g) => g.attrs.Name === n);
  assert.equal(exonsOf('XM_900001.1').length, 3);
  assert.equal(exonsOf('XM_900002.1').length, 2);
  assert.equal(feats.filter((f) => f.type === 'mRNA' && f.attrs.Parent === 'gene-LOC900001').length, 2);
  const a = byName('orxA'), b = byName('orxB');
  assert.ok(a.seq === b.seq && a.start <= b.end && b.start <= a.end && a.strand !== b.strand);
  assert.equal(b.strand, '-');
  assert.deepEqual(exonsOf('XM_900003.1').map((e) => e.start), [2101, 1601, 1101]);
  assert.equal(exonsOf('XM_900004.1').length, 1);
  const d = byName('orxD');
  assert.equal(d.end, lengths[d.seq]);
  assert.equal(genes.filter((g) => g.seq === 'NW_000003.1').length, 0);
  assert.equal(a.attrs.gene_biotype, 'protein_coding');
  // deliberately NOT globally start-sorted, so the import sort step is exercised
  let outOfOrder = 0;
  for (let i = 1; i < feats.length; i++) if (feats[i].seq === feats[i - 1].seq && feats[i].start < feats[i - 1].start) outOfOrder++;
  assert.ok(outOfOrder > 0);
});

test('second assembly: pinned shape (two sequences, plus and minus gene, genes-free-scaffold tail)', () => {
  const { gff, lengths, asm } = load(ASSEMBLIES[1]);
  assert.equal(asm.accession, 'GCF_000000002.1');
  assert.equal(asm.organism, 'Tinyus secundus');
  assert.deepEqual(lengths, { 'NC_000011.1': 4000, 'NW_000012.1': 600 });
  const genes = gff.feats.filter((f) => f.type === 'gene');
  assert.deepEqual(genes.map((g) => [g.attrs.Name, g.strand, g.start, g.end]), [['tinA', '+', 501, 1700], ['tinB', '-', 2201, 3400]]);
  assert.equal(genes.filter((g) => g.seq === 'NW_000012.1').length, 0);
  const minus = gff.feats.filter((f) => f.type === 'exon' && f.attrs.Parent === 'rna-XM_900012.1');
  assert.deepEqual(minus.map((e) => [e.start, e.end]), [[3101, 3400], [2201, 2500]]);
  assert.equal(minus[0].attrs.ID, 'exon-XM_900012.1-1');
});
