// Deterministic generator for the "tiny" shared test fixture (two synthetic NCBI-style assemblies).
// Node built-ins only. Usage: node generate-tiny.mjs   (writes ./tiny beside this file)
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';

export const ACCESSION = 'GCF_000000001.1';
export const ASSEMBLY_DIR = `genomes/all/GCF/000/000/001/${ACCESSION}_spike`;

// Genes: 1-based inclusive coordinates. Exons listed in ascending coordinate order.
export const ASSEMBLIES = [
  {
    accession: ACCESSION,
    dir: ASSEMBLY_DIR,
    prefix: `${ACCESSION}_spike`,
    name: 'spike',
    organism: 'Spikeus testensis',
    taxid: 900000,
    genbank: 'GCA_000000001.1',
    alignment: true,
    sequences: [
      { name: 'NC_000001.1', length: 5000, seed: 1, title: 'chromosome 1', report: ['1', 'assembled-molecule', '1', 'Chromosome', 'CM900001.1', 'chr1'] },
      { name: 'NC_000002.1', length: 3000, seed: 2, title: 'chromosome 2', report: ['2', 'assembled-molecule', '2', 'Chromosome', 'CM900002.1', 'chr2'] },
      { name: 'NW_000003.1', length: 800, seed: 3, title: 'unplaced genomic scaffold', report: ['scaffold3', 'unplaced-scaffold', 'na', 'na', 'JAAAAA900003.1', 'na'] },
    ],
    genes: [
      { seq: 'NC_000001.1', id: 'LOC900001', name: 'orxA', geneId: 900001, strand: '+', start: 201, end: 1400,
        mrnas: [
          { acc: 'XM_900001.1', exons: [[201, 400], [601, 800], [1001, 1400]] },
          { acc: 'XM_900002.1', exons: [[201, 400], [1001, 1400]] },
        ] },
      { seq: 'NC_000001.1', id: 'LOC900002', name: 'orxB', geneId: 900002, strand: '-', start: 1101, end: 2300,
        mrnas: [{ acc: 'XM_900003.1', exons: [[1101, 1300], [1601, 1800], [2101, 2300]] }] },
      { seq: 'NC_000001.1', id: 'LOC900003', name: 'orxC', geneId: 900003, strand: '+', start: 3001, end: 3600,
        mrnas: [{ acc: 'XM_900004.1', exons: [[3001, 3600]] }] },
      { seq: 'NC_000002.1', id: 'LOC900004', name: 'orxD', geneId: 900004, strand: '+', start: 2001, end: 3000,
        mrnas: [{ acc: 'XM_900005.1', exons: [[2001, 2300], [2801, 3000]] }] },
    ],
  },
  {
    // Organism must sort after the spike's: the catalog's first entry stays the spike.
    accession: 'GCF_000000002.1',
    dir: 'genomes/all/GCF/000/000/002/GCF_000000002.1_tiny2',
    prefix: 'GCF_000000002.1_tiny2',
    name: 'tiny2',
    organism: 'Tinyus secundus',
    taxid: 900002,
    genbank: 'GCA_000000002.1',
    alignment: false,
    sequences: [
      { name: 'NC_000011.1', length: 4000, seed: 11, title: 'chromosome 1', report: ['1', 'assembled-molecule', '1', 'Chromosome', 'CM900011.1', 'chr1'] },
      { name: 'NW_000012.1', length: 600, seed: 12, title: 'unplaced genomic scaffold', report: ['scaffold12', 'unplaced-scaffold', 'na', 'na', 'JAAAAA900012.1', 'na'] },
    ],
    genes: [
      { seq: 'NC_000011.1', id: 'LOC900011', name: 'tinA', geneId: 900011, strand: '+', start: 501, end: 1700,
        mrnas: [{ acc: 'XM_900011.1', exons: [[501, 700], [1001, 1700]] }] },
      { seq: 'NC_000011.1', id: 'LOC900012', name: 'tinB', geneId: 900012, strand: '-', start: 2201, end: 3400,
        mrnas: [{ acc: 'XM_900012.1', exons: [[2201, 2500], [3101, 3400]] }] },
    ],
  },
];

function mulberry32(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

export function randomSequence(seed, length) {
  const rnd = mulberry32(seed);
  let s = '';
  for (let i = 0; i < length; i++) s += 'ACGT'[Math.floor(rnd() * 4)];
  return s;
}

export function fastaText(asm) {
  let out = '';
  for (const s of asm.sequences) {
    out += `>${s.name} ${asm.organism} ${s.title}, synthetic sequence\n`;
    const seq = randomSequence(s.seed, s.length);
    for (let i = 0; i < seq.length; i += 80) out += seq.slice(i, i + 80) + '\n';
  }
  return out;
}

export function gffText(asm) {
  // NCBI "as downloaded" order: per sequence, region, then genes by ascending start,
  // each gene followed by its mRNAs, each mRNA followed by its exons in 5'->3' order.
  // Deliberately not globally start-sorted (import must sort for tabix).
  let out = '##gff-version 3\n';
  for (const s of asm.sequences) out += `##sequence-region ${s.name} 1 ${s.length}\n`;
  const line = (seq, src, type, start, end, strand, attrs) =>
    `${[seq, src, type, start, end, '.', strand, '.', attrs].join('\t')}\n`;
  for (const s of asm.sequences) {
    const isChr = s.report[3] === 'Chromosome';
    const attrs = [`ID=${s.name}:1..${s.length}`, `Dbxref=taxon:${asm.taxid}`, `Name=${s.report[0]}`, 'gbkey=Src',
      'mol_type=genomic DNA'];
    if (isChr) attrs.push(`chromosome=${s.report[0]}`, 'genome=chromosome');
    else attrs.push('genome=genomic');
    out += line(s.name, 'RefSeq', 'region', 1, s.length, '+', attrs.join(';'));
    const genes = asm.genes.filter((g) => g.seq === s.name).sort((x, y) => x.start - y.start);
    for (const g of genes) {
      if (asm.alignment && g === asm.genes[0]) {
        // NCBI alignment record: no Parent, UUID ID, Target. import.sh must drop it (see AlignmentTypes.scala).
        out += line(g.seq, 'RefSeq', 'cDNA_match', g.start, g.end, g.strand,
          `ID=6f1c2a3e-8b7d-4e5f-9a10-2c3d4e5f6a7b;Target=${g.mrnas[0].acc} 1 ${g.end - g.start + 1} +;pct_identity_gap=100`);
      }
      out += line(g.seq, 'Gnomon', 'gene', g.start, g.end, g.strand,
        `ID=gene-${g.id};Name=${g.name};gene=${g.name};Dbxref=GeneID:${g.geneId};gene_biotype=protein_coding`);
      for (const m of g.mrnas) {
        out += line(g.seq, 'Gnomon', 'mRNA', m.exons[0][0], m.exons[m.exons.length - 1][1], g.strand,
          `ID=rna-${m.acc};Parent=gene-${g.id};Name=${m.acc};gene=${g.name};transcript_id=${m.acc}`);
        const ordered = g.strand === '-' ? [...m.exons].reverse() : m.exons;
        ordered.forEach(([es, ee], i) => {
          out += line(g.seq, 'Gnomon', 'exon', es, ee, g.strand,
            `ID=exon-${m.acc}-${i + 1};Parent=rna-${m.acc};gene=${g.name};transcript_id=${m.acc}`);
        });
      }
    }
  }
  return out;
}

export function reportText(asm) {
  let out = `# Assembly name:  ${asm.name}\n`;
  out += `# Organism name:  ${asm.organism} (synthetic)\n`;
  out += `# Taxid:          ${asm.taxid}\n`;
  out += '# Assembly level: Chromosome\n';
  out += `# RefSeq assembly accession: ${asm.accession}\n`;
  out += `# GenBank assembly accession: ${asm.genbank}\n`;
  out += '#\n';
  out += '# Sequence-Name\tSequence-Role\tAssigned-Molecule\tAssigned-Molecule-Location/Type\tGenBank-Accn\tRelationship\tRefSeq-Accn\tAssembly-Unit\tSequence-Length\tUCSC-style-name\n';
  for (const s of asm.sequences) {
    const [n, role, mol, loc, gb, ucsc] = s.report;
    out += [n, role, mol, loc, gb, '=', s.name, 'Primary Assembly', s.length, ucsc].join('\t') + '\n';
  }
  return out;
}

export function gzipDeterministic(data) {
  const buf = Buffer.from(data);
  const header = Buffer.from([0x1f, 0x8b, 0x08, 0x00, 0, 0, 0, 0, 0x00, 0xff]);
  const body = zlib.deflateRawSync(buf, { level: 9 });
  const trailer = Buffer.alloc(8);
  trailer.writeUInt32LE(zlib.crc32(buf) >>> 0, 0);
  trailer.writeUInt32LE(buf.length >>> 0, 4);
  return Buffer.concat([header, body, trailer]);
}

export function generate(outDir) {
  return ASSEMBLIES.map((asm) => {
    const dir = path.join(outDir, ...asm.dir.split('/'));
    fs.mkdirSync(dir, { recursive: true });
    const files = new Map([
      [`${asm.prefix}_genomic.fna.gz`, gzipDeterministic(fastaText(asm))],
      [`${asm.prefix}_genomic.gff.gz`, gzipDeterministic(gffText(asm))],
      [`${asm.prefix}_assembly_report.txt`, Buffer.from(reportText(asm))],
    ]);
    const md5 = [...files.keys()].sort().map((n) =>
      `${crypto.createHash('md5').update(files.get(n)).digest('hex')}  ./${n}\n`).join('');
    files.set('md5checksums.txt', Buffer.from(md5));
    for (const [n, b] of files) fs.writeFileSync(path.join(dir, n), b);
    return dir;
  });
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const out = path.join(path.dirname(fileURLToPath(import.meta.url)), 'tiny');
  for (const d of generate(out)) console.log(`wrote ${d}`);
}
