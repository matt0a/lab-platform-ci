import { deflateSync } from 'node:zlib'

import { expect, test } from './support/test.ts'

import { findIdentifiers, findInvisible, SEEDED_LOGINS } from './support/identifiers.ts'
import {
  COLUMN_MARGIN,
  DIGIT_INSET_EM,
  describePdf,
  edgeTolerance,
  microPdfProblems,
  pdfDisplayedText,
  pdfPageTexts,
  pdfTableCell,
  pdfTitle,
  ROUNDING,
  summaryDate,
  type PdfTextRun,
} from './support/pdf.ts'

/*
 * The identifier scan export.spec.ts runs on downloaded files (plan S3.2)
 * catches every kind of identifier an export must never hold, and passes
 * the export's ordinary text, the Microbiology culture export's included
 * (S3b.12); the word-joiner scan catches U+2060. No browser and no backend
 * needed; synthetic values only.
 */
test.describe('export identifier scan (S3.2)', () => {
  test('finds each kind of identifier', () => {
    const cases: [string, string][] = [
      ['patient code', 'P-7F3K9Q'],
      ['patient code', 'sample of P-2ABCDE, region 4'],
      ['accession number', 'NPHRL-261121-0042'],
      ['UUID', '01900000-0000-7000-8000-000000000209'],
      ['UUID', 'id 0193A4B2-7C1D-7E2F-8A3B-4C5D6E7F8091 here'],
      ['login', 'microbiology.head'],
      ...SEEDED_LOGINS.map((login): [string, string] => ['login', login]),
      ...SEEDED_LOGINS.map((login): [string, string] => ['login', `entered by ${login}.`]),
    ]
    for (const [kind, text] of cases) {
      const found = findIdentifiers([text])
      expect(found, `${kind} in "${text}"`).toHaveLength(1)
      expect(found[0], `${kind} in "${text}"`).toMatch(new RegExp(`^${kind}: `))
    }
  })

  test('finds an accession number the page showed', () => {
    expect(findIdentifiers(['x NPHRL-261121-0042 y'], ['NPHRL-261121-0042'])).toEqual([
      'accession number: NPHRL-261121-0042',
      'accession number shown on the page: NPHRL-261121-0042',
    ])
  })

  test('passes the export’s ordinary text', () => {
    const clean = [
      'Row',
      'Turnaround (hours)',
      'Administrative region of the patient (1 to 10)',
      'haem-chem',
      'Haematology/Chemistry',
      'Glucose',
      'mmol/L',
      'HIGH;CRITICAL_HIGH',
      '2026-11-16T09:30:00-04:00',
      '25-34',
      'POS',
      'POSITIVE',
      'Dengue IgM ELISA',
      'Synthetic data, not for clinical use',
      'Released results only, as on the dashboard; results not yet released have no turnaround time.',
      'haem-chem-2026-08-24-2026-11-21.xlsx',
      // The Microbiology culture export (S3b.12).
      'Klebsiella pneumoniae',
      'Coagulase-negative staphylococci',
      'Streptococcus pyogenes (group A)',
      'DEMO-B',
      'Demo Hospital B (made-up)',
      'DEMO-B – Demo Hospital B (made-up)',
      'ORGANISM_ISOLATED',
      'ESBL;CRE',
      'micro-DEMO-B-2026-08-24-2026-11-21.xlsx',
      'micro-all-facilities-2026-08-24-2026-11-21.csv',
      // The PDF summary's file names and Titles (S3.10).
      'haem-chem-2026-08-24-2026-11-21.pdf',
      'micro-DEMO-B-2026-08-24-2026-11-21.pdf',
      'micro-all-facilities-2026-08-24-2026-11-21.pdf',
      'Haematology/Chemistry summary, 24 Aug 2026 to 21 Nov 2026',
      'Microbiology summary, all facilities, 24 Aug 2026 to 21 Nov 2026',
      'Microbiology summary, DEMO-B, 24 Aug 2026 to 21 Nov 2026',
    ]
    expect(findIdentifiers(clean, ['NPHRL-261121-0042'])).toEqual([])
    expect(findInvisible(clean)).toEqual([])
  })

  test('finds the invisible word joiner (U+2060) of the on-screen names (S3b.12)', () => {
    expect(findInvisible(['Demo Hospital B (made-\u2060up)'])).toEqual([
      'Demo Hospital B (made-<U+2060>up)',
    ])
    expect(findInvisible(['DEMO-B – Demo Hospital B (made-\u2060up)', 'DEMO-B'])).toHaveLength(1)
    expect(findInvisible(['Demo Hospital B (made-up)'])).toEqual([])
  })
})

/*
 * The PDF reader export.spec.ts and micro-export.spec.ts use on the
 * downloaded summaries (plan S3.10), proven on small files built here: the
 * header and trailer, the Info dictionary's Title (literal with escapes, or
 * hex UTF-16BE) and the root page tree's /Count, not a child's.
 */
test.describe('PDF summary reader (S3.10)', () => {
  /** A file laid out as the backend saves it: no object streams, Info named in the trailer. */
  function pdf(title: string, { trailer = true }: { trailer?: boolean } = {}): Buffer {
    const body = [
      '%PDF-1.7',
      '%âãÏÓ',
      '1 0 obj',
      '<< /Type /Catalog /Pages 2 0 R >>',
      'endobj',
      '2 0 obj',
      '<< /Type /Pages /Kids [3 0 R] /Count 2 >>',
      'endobj',
      '3 0 obj',
      '<< /Type /Pages /Parent 2 0 R /Kids [4 0 R 5 0 R] /Count 7 >>',
      'endobj',
      '6 0 obj',
      `<< /Producer (test) /Title ${title} >>`,
      'endobj',
      'trailer',
      '<< /Root 1 0 R /Info 6 0 R /Size 7 >>',
      'startxref',
      '0',
      trailer ? '%%EOF' : '',
    ].join('\n')
    return Buffer.from(body, 'latin1')
  }

  test('reads the header, the trailer, two pages and an ASCII title', () => {
    expect(describePdf(pdf('(Microbiology summary, DEMO-B, 24 Aug 2026 to 21 Nov 2026)'))).toEqual({
      headerAndTrailer: true,
      pages: 2,
      title: 'Microbiology summary, DEMO-B, 24 Aug 2026 to 21 Nov 2026',
    })
  })

  test('reads escapes, balanced parentheses and a hex title', () => {
    expect(pdfTitle(pdf('(A \\(b\\) and (c) \\\\ d\\101)'))).toBe('A (b) and (c) \\ dA')
    expect(pdfTitle(pdf('<FEFF00480061>'))).toBe('Ha')
  })

  test('a file cut short has no trailer', () => {
    expect(describePdf(pdf('(x)', { trailer: false })).headerAndTrailer).toBe(false)
    expect(describePdf(Buffer.from('PK\u0003\u0004 not a pdf', 'latin1'))).toEqual({
      headerAndTrailer: false,
      pages: null,
      title: null,
    })
  })

  test('writes the Title’s dates as the summary does', () => {
    expect(summaryDate('2026-08-24')).toBe('24 Aug 2026')
    expect(summaryDate('2026-10-01')).toBe('1 Oct 2026')
  })
})

/*
 * The page text reader micro-export.spec.ts uses on the Microbiology summary
 * (plan S3b.13 U6d and its review, D118), proven on small files built here as
 * the backend writes them: Flate content streams, a Type0 font with a
 * ToUnicode map and widths, a figure drawn glyph by glyph inside a span with
 * its ActualText. The reader refuses what the backend's writer never emits,
 * and the page checks read the text as displayed; each problem is found by
 * itself.
 */
test.describe('PDF page text reader (S3b.13)', () => {
  /** Two-byte codes as this test font draws them: A to Z, a to z, digits, space and a few marks. */
  const CODES = new Map<string, number>([
    ...[...'ABCDEFGHIJKLMNOPQRSTUVWXYZ'].map((c, index): [string, number] => [c, 0x01 + index]),
    ...[...'abcdefghijklmnopqrstuvwxyz'].map((c, index): [string, number] => [c, 0x21 + index]),
    ...[...'0123456789'].map((c, index): [string, number] => [c, 0x50 + index]),
    [' ', 0x40],
    ['\ufb01', 0x41],
    [',', 0x42],
    ['%', 0x43],
    ['.', 0x44],
    ['-', 0x45],
  ])
  const TO_UNICODE = [
    '/CIDInit /ProcSet findresource begin',
    '12 dict begin',
    'begincmap',
    '1 begincodespacerange',
    '<0000> <FFFF>',
    'endcodespacerange',
    '3 beginbfrange',
    '<0001> <001A> <0041>',
    '<0021> <003A> <0061>',
    '<0050> <0059> <0030>',
    'endbfrange',
    '6 beginbfchar',
    '<0040> <0020>',
    '<0041> <FB01>',
    '<0042> <002C>',
    '<0043> <0025>',
    '<0044> <002E>',
    '<0045> <002D>',
    'endbfchar',
    'endcmap',
  ].join('\n')
  /** Every test glyph advances half the font size (/DW 500), so positions are easy to work out. */
  const ADVANCE = 0.5

  /** A text as a hex string of the test font's codes. */
  function glyphs(text: string): string {
    const codes = [...text].map((c) => {
      const code = CODES.get(c)
      if (code == null) throw new Error(`No test glyph for "${c}"`)
      return code.toString(16).padStart(4, '0')
    })
    return `<${codes.join('')}>`
  }

  /** The writer's text colour (PdfTokens.TEXT, #1B1F23), as PDFBox writes it. */
  const INK = '0.10588 0.12157 0.13725 rg'

  /** One string drawn at (x, y) as the backend's showText draws it. */
  const shown = (text: string, x: number, y: number, size = 8) =>
    `${INK}\nBT\n/F1 ${size} Tf\n${x} ${y} Td\n${glyphs(text)} Tj\nET`

  /** One string set upwards from (x, y), as the writer sets a chart's value axis title. */
  const upwards = (text: string, x: number, y: number) =>
    `${INK}\nBT\n/F1 8 Tf\n0 1 -1 0 ${x} ${y} Tm\n${glyphs(text)} Tj\nET`

  /** A figure drawn digit by digit inside a span whose ActualText (the page's Prop1) is the figure. */
  const figure = (text: string, x: number, y: number) =>
    [
      INK,
      '/Span /Prop1 BDC',
      'BT',
      '/F1 8 Tf',
      `${x} ${y} Td`,
      ...[...text].map((c) => `${glyphs(c)} Tj\n4.5 0 Td`),
      'ET',
      'EMC',
    ].join('\n')

  /**
   * A file laid out as the backend saves it: no object streams, direct stream lengths, one
   * content stream per page, the font and the property list shared by the pages; `resources`
   * adds entries to the pages' resources, `page` to each page dictionary, and `bfchar` and
   * `bfrange` lines to the font's ToUnicode map.
   */
  function pdfWithPages(
    contents: string[],
    {
      actualText = '(86.2%)',
      flate = true,
      resources = '',
      page = '',
      bfchar = [],
      bfrange = [],
    }: {
      actualText?: string
      flate?: boolean
      resources?: string
      page?: string
      bfchar?: string[]
      bfrange?: string[]
    } = {},
  ): Buffer {
    const parts: Buffer[] = []
    const add = (text: string) => parts.push(Buffer.from(text, 'latin1'))
    const stream = (number: number, text: string) => {
      const raw = Buffer.from(text, 'latin1')
      const data = flate ? deflateSync(raw) : raw
      const filter = flate ? ' /Filter /FlateDecode' : ''
      add(`${number} 0 obj\n<< /Length ${data.length}${filter} >>\nstream\r\n`)
      parts.push(data)
      add('\r\nendstream\nendobj\n')
    }
    const first = 10
    add(`%PDF-1.7\n%${String.fromCharCode(0xe2, 0xe3, 0xcf, 0xd3)}\n`)
    add('1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n')
    const kids = contents.map((_, index) => `${first + 2 * index} 0 R`).join(' ')
    add(`2 0 obj\n<< /Type /Pages /Kids [${kids}] /Count ${contents.length} >>\nendobj\n`)
    add(`3 0 obj\n<< /Font << /F1 4 0 R >> /Properties << /Prop1 5 0 R >> ${resources}>>\nendobj\n`)
    add(
      '4 0 obj\n<< /Type /Font /BaseFont /AAAAAA+Test /Subtype /Type0 /Encoding /Identity-H /DescendantFonts [7 0 R] /ToUnicode 6 0 R >>\nendobj\n',
    )
    add(`5 0 obj\n<< /ActualText ${actualText} >>\nendobj\n`)
    stream(
      6,
      TO_UNICODE.replace('endbfchar', [...bfchar, 'endbfchar'].join('\n')).replace(
        'endbfrange',
        [...bfrange, 'endbfrange'].join('\n'),
      ),
    )
    add(
      `7 0 obj\n<< /Type /Font /Subtype /CIDFontType2 /BaseFont /AAAAAA+Test /DW ${ADVANCE * 1000} >>\nendobj\n`,
    )
    // A form XObject that draws text, for the refusal test (unused by the other files).
    stream(8, `BT\n/F1 8 Tf\n42 400 Td\n${glyphs('Ampicillin')} Tj\nET`)
    contents.forEach((content, index) => {
      const number = first + 2 * index
      add(
        `${number} 0 obj\n<< /Type /Page /MediaBox [0 0 595 842] /Parent 2 0 R /Resources 3 0 R /Contents ${number + 1} 0 R ${page}>>\nendobj\n`,
      )
      stream(number + 1, content)
    })
    add('trailer\n<< /Root 1 0 R /Size 99 >>\nstartxref\n0\n%%EOF\n')
    return Buffer.concat(parts)
  }

  /** A run as the reader gives it for `text` drawn upright at (x, y) in the test font. */
  const at = (text: string, x: number, y: number, size = 8): PdfTextRun => ({
    text,
    x,
    y,
    end: x + [...text].length * ADVANCE * size,
    size,
    rotated: false,
  })
  /** A run as the reader gives it for `text` set upwards from (x, y): it advances along y. */
  const up = (text: string, x: number, y: number): PdfTextRun => ({
    text,
    x,
    y,
    end: y + [...text].length * ADVANCE * 8,
    size: 8,
    rotated: true,
  })

  test('reads each page’s strings through the font’s ToUnicode map and widths, and a figure from its glyphs', () => {
    const file = pdfWithPages([
      [
        shown('Antibiogram', 42.5, 788.9, 11),
        figure('86.2%', 155, 613.9),
        shown('Page 1 of 2', 509.9, 44.3),
      ].join('\n'),
      [shown('Antibiogram, continued', 42.5, 788.9, 11), shown('Page 2 of 2', 509.9, 44.3)].join(
        '\n',
      ),
    ])
    expect(describePdf(file).pages).toBe(2)
    expect(pdfPageTexts(file)).toEqual([
      [
        at('Antibiogram', 42.5, 788.9, 11),
        // The figure's glyphs, 4.5 pt apart: it ends where its last glyph's advance does.
        { text: '86.2%', x: 155, y: 613.9, end: 155 + 4 * 4.5 + 4, size: 8, rotated: false },
        at('Page 1 of 2', 509.9, 44.3),
      ],
      [at('Antibiogram, continued', 42.5, 788.9, 11), at('Page 2 of 2', 509.9, 44.3)],
    ])
  })

  test('writes out a ligature in the glyphs and in the ActualText alike, and reads an unfiltered stream', () => {
    const file = pdfWithPages(
      [[shown('\ufb01rst', 42.5, 700), figure('\ufb01ve', 100, 600)].join('\n')],
      // "five" as UTF-16 with its "fi" ligature, against the ligature glyph, "v" and "e".
      { actualText: '<FEFFFB0100760065>', flate: false },
    )
    expect(pdfPageTexts(file)[0]!.map((run) => run.text)).toEqual(['first', 'five'])
  })

  test('reads runs upright and set upwards, each ending where its glyphs’ advance does', () => {
    const file = pdfWithPages([
      [
        shown('Am', 42, 700),
        shown('picillin', 50, 700),
        upwards('Am', 30, 300),
        upwards('picillin', 30, 308),
      ].join('\n'),
    ])
    const [runs] = pdfPageTexts(file)
    expect(runs).toEqual([
      at('Am', 42, 700),
      at('picillin', 50, 700),
      up('Am', 30, 300),
      up('picillin', 30, 308),
    ])
    // Touching strings read as one word, upright and set upwards alike.
    expect(pdfDisplayedText(runs!)).toEqual(['Ampicillin', 'Ampicillin'])
  })

  test('refuses a glyph mapped to no visible text, and a malformed map', () => {
    for (const [line, message] of [
      ['<0046> <>', /empty or not whole hex bytes/],
      ['<0046> <004>', /empty or not whole hex bytes/],
      ['<0046> <00ZZ>', /empty or not whole hex bytes/],
      ['<0046> <00>', /not whole UTF-16 units/],
      ['<0046> <0000>', /empty or a control character/],
      ['<0046> <0009>', /empty or a control character/],
      ['<0046> <009F>', /empty or a control character/],
    ] as const) {
      const file = pdfWithPages([shown('A', 42, 700)], { bfchar: [line] })
      expect(() => pdfPageTexts(file), line).toThrow(message)
    }
    // A range that counts into the control characters.
    const range = pdfWithPages([shown('A', 42, 700)], { bfrange: ['<0046> <0047> <001E>'] })
    expect(() => pdfPageTexts(range)).toThrow(/empty or a control character/)
  })

  test('refuses a layout it cannot order: two strings in one text object, a figure moving back or off its baseline, text over text', () => {
    const twice = `${INK}\nBT\n/F1 8 Tf\n42 700 Td\n${glyphs('Am')} Tj\n${glyphs('picillin')} Tj\nET`
    expect(() => pdfPageTexts(pdfWithPages([twice]))).toThrow(
      /more than one string in a text object/,
    )
    const twiceUpwards = `${INK}\nBT\n/F1 8 Tf\n0 1 -1 0 30 300 Tm\n${glyphs('Am')} Tj\n${glyphs('picillin')} Tj\nET`
    expect(() => pdfPageTexts(pdfWithPages([twiceUpwards]))).toThrow(
      /more than one string in a text object/,
    )
    // "picillin" at 50, then back to 42 for "Am": the page shows "Ampicillin"; the ActualText
    // matches the drawing order, so only the move back gives it away.
    const back = `${INK}\n/Span /Prop1 BDC\nBT\n/F1 8 Tf\n50 500 Td\n${glyphs('picillin')} Tj\n-8 0 Td\n${glyphs('Am')} Tj\nET\nEMC`
    expect(() => pdfPageTexts(pdfWithPages([back], { actualText: '(picillinAm)' }))).toThrow(
      /a figure's glyphs move back or leave its baseline/,
    )
    const off = `${INK}\n/Span /Prop1 BDC\nBT\n/F1 8 Tf\n42 500 Td\n${glyphs('8')} Tj\n4 2 Td\n${glyphs('6')} Tj\nET\nEMC`
    expect(() => pdfPageTexts(pdfWithPages([off], { actualText: '(86)' }))).toThrow(
      /a figure's glyphs move back or leave its baseline/,
    )
    const over = [shown('Am', 42, 700), shown('picillin', 44, 700)].join('\n')
    expect(() => pdfPageTexts(pdfWithPages([over]))).toThrow(/overlap on one line/)
    const overUpwards = [upwards('Am', 30, 300), upwards('picillin', 30, 302)].join('\n')
    expect(() => pdfPageTexts(pdfWithPages([overUpwards]))).toThrow(/overlap on one line/)
  })

  test('refuses text in a colour the writer never draws text in', () => {
    // A light run among the dark ones, and text left in PDF's initial black.
    const white = `1 1 1 rg\nBT\n/F1 8 Tf\n42 700 Td\n${glyphs('zzz')} Tj\nET`
    expect(() => pdfPageTexts(pdfWithPages([white]))).toThrow(
      /a colour the writer never draws text in/,
    )
    const black = `BT\n/F1 8 Tf\n42 700 Td\n${glyphs('Am')} Tj\nET`
    expect(() => pdfPageTexts(pdfWithPages([black]))).toThrow(
      /a colour the writer never draws text in/,
    )
    // The writer's three text colours (TEXT, MUTED, WARNING) are read.
    for (const colour of [
      '0.10588 0.12157 0.13725',
      '0.34118 0.37647 0.41569',
      '0.54118 0.36078 0.0',
    ]) {
      const file = pdfWithPages([`${colour} rg\nBT\n/F1 8 Tf\n42 700 Td\n${glyphs('Am')} Tj\nET`])
      expect(pdfPageTexts(file)[0]!.map((run) => run.text)).toEqual(['Am'])
    }
  })

  test('refuses an operator the summary’s writer never emits, naming it', () => {
    for (const [content, operator] of [
      ['q\n0.5 0 0 0.5 0 0 cm\nQ', 'q'],
      ['1 0 0 1 10 10 cm', 'cm'],
      [`BT\n/F1 8 Tf\n1 1 Td\n[${glyphs('Am')} -50 ${glyphs('picillin')}] TJ\nET`, 'TJ'],
      [`BT\n/F1 8 Tf\n1 1 Td\n${glyphs('Am')} '\nET`, "'"],
      ['BT\n/F1 8 Tf\n3 Tr\nET', 'Tr'],
      ['/Fm1 Do', 'Do'],
      ['/Span BMC\nEMC', 'BMC'],
    ] as const) {
      expect(() => pdfPageTexts(pdfWithPages([content])), operator).toThrow(
        `the operator "${operator}" is not one the summary's writer emits`,
      )
    }
  })

  test('refuses text it would otherwise not read: a form XObject, an annotation, a skewed matrix', () => {
    // The form (object 8) draws "Ampicillin"; the reader never skips it: it refuses the page.
    const form = pdfWithPages(['/Fm1 Do'], { resources: '/XObject << /Fm1 8 0 R >> ' })
    expect(() => pdfPageTexts(form)).toThrow(/resources hold \/XObject/)
    const annotated = pdfWithPages([shown('Antibiogram', 42, 700)], { page: '/Annots [] ' })
    expect(() => pdfPageTexts(annotated)).toThrow(/annotations/)
    const skewed = pdfWithPages([`BT\n/F1 8 Tf\n1 0 0.5 1 42 700 Tm\n${glyphs('Am')} Tj\nET`])
    expect(() => pdfPageTexts(skewed)).toThrow(/scales or skews/)
  })

  test('refuses an unmapped glyph, inside a span or not, and an ActualText unlike its glyphs', () => {
    const unknown = pdfWithPages([`${INK}\nBT\n/F1 8 Tf\n1 1 Td\n<0FFF> Tj\nET`])
    expect(() => pdfPageTexts(unknown)).toThrow(/has no text/)
    const unknownInSpan = pdfWithPages([
      `${INK}\n/Span /Prop1 BDC\nBT\n/F1 8 Tf\n1 1 Td\n<0FFF> Tj\nET\nEMC`,
    ])
    expect(() => pdfPageTexts(unknownInSpan)).toThrow(/has no text/)
    // A harmless ActualText in front of other glyphs: refused, never read in their place.
    const masked = pdfWithPages([figure('first choice', 100, 600)])
    expect(() => pdfPageTexts(masked)).toThrow(
      'an ActualText "86.2%" that differs from the glyphs painted "first choice"',
    )
    const emptySpan = pdfWithPages(['/Span /Prop1 BDC\nEMC'])
    expect(() => pdfPageTexts(emptySpan)).toThrow(/differs from the glyphs painted ""/)
  })

  test('refuses a span that is nested, open, not a /Span, holds more than its ActualText or draws other content', () => {
    const cases: [string, RegExp, string?][] = [
      ['/Span /Prop1 BDC\n/Span /Prop1 BDC\nEMC\nEMC', /nested/],
      [`${INK}\n/Span /Prop1 BDC\nBT\n/F1 8 Tf\n1 1 Td\n<0050> Tj\nET`, /not closed/],
      ['/Artifact /Prop1 BDC\nEMC', /other than a \/Span/],
      ['/Span /Prop1 BDC\n0 0 1 rg\nEMC', /"rg" inside an ActualText span/],
      ['BT\n/Span /Prop1 BDC\nEMC\nET', /inside a text object/],
      ['/Span /Prop1 BDC\nEMC', /other than one ActualText/, '(86.2%) /Alt (x)'],
    ]
    for (const [content, message, actualText] of cases) {
      const file = pdfWithPages([content], actualText ? { actualText } : {})
      expect(() => pdfPageTexts(file), content).toThrow(message)
    }
  })

  /** A Microbiology summary's pages as runs, the key on the last page (the names in key order). */
  function microPages(count: number, key: readonly string[]): PdfTextRun[][] {
    return Array.from({ length: count }, (_, index) => {
      const page = index + 1
      const runs: PdfTextRun[] = [at(`Page ${page} of ${count}`, 509.9, 44.3)]
      if (page === 1)
        runs.push(at('Microbiology summary', 42.5, 784.2), at('Key figures', 42.5, 688.8))
      if (page === 2) runs.push(at('Figures behind the summary', 42.5, 788.9))
      if (page === 3) runs.push(at('Antibiogram', 42.5, 788.9), at('Enterobacterales', 42.5, 652.3))
      if (page > 3) runs.push(at('Antibiogram, continued', 42.5, 788.9))
      if (page >= 3) {
        runs.push(at('CIP', 161.4, 636.8), at('Watch', 152.5, 627.3), at('84.2%', 155, 613.9))
      }
      if (page === count && page >= 3) {
        key.forEach((name, line) =>
          runs.push(at('CIP', 45.5, 460.9 - 10 * line), at(name, 70.5, 460.9 - 10 * line)),
        )
      }
      return runs
    })
  }
  const NAMES = [
    'Ampicillin',
    'Ciprofloxacin',
    'Trimethoprim-sulfamethoxazole',
    'Fosfomycin (oral)',
  ]
  const KEY = ['Ampicillin', 'Ciprofloxacin', 'Fosfomycin (oral)']

  test('passes a summary of three pages and of four, the key on its last page', () => {
    expect(microPdfProblems(microPages(3, KEY), { names: NAMES, key: KEY })).toEqual([])
    expect(microPdfProblems(microPages(4, KEY), { names: NAMES, key: KEY })).toEqual([])
    // No organism in any panel: no table and no key.
    expect(microPdfProblems(microPages(3, []), { names: NAMES, key: [] })).toEqual([])
  })

  test('reads a line as displayed: no space where no gap shows, a space where one does', () => {
    const runs = [
      at('ESBL among ', 45.5, 545.2),
      at('Enterobacterales', 45.5 + 11 * 4, 545.2),
      at('17.1%', 224.4, 545.2),
    ]
    expect(pdfDisplayedText(runs)).toEqual(['ESBL among Enterobacterales 17.1%'])
    expect(pdfDisplayedText([at('Am', 42, 700), at('picillin', 50, 700)])).toEqual(['Ampicillin'])
    expect(pdfDisplayedText([at('Am', 42, 700), at('picillin', 60, 700)])).toEqual(['Am picillin'])
  })

  test('finds a fixed page count, a wrong footer and a missing or misplaced heading', () => {
    expect(microPdfProblems(microPages(2, []), { names: NAMES, key: [] })).toEqual([
      '2 pages; a Microbiology summary has at least 3',
    ])
    const footer = microPages(4, KEY)
    footer[3]!.find((run) => run.text === 'Page 4 of 4')!.text = 'Page 4 of 3'
    expect(microPdfProblems(footer, { names: NAMES, key: KEY })).toEqual([
      'page 4: footers ["Page 4 of 3"], not "Page 4 of 4"',
    ])
    const continued = microPages(4, KEY)
    continued[3] = continued[3]!.filter((run) => run.text !== 'Antibiogram, continued')
    expect(microPdfProblems(continued, { names: NAMES, key: KEY })).toEqual([
      'page 4: antibiogram headings []',
      'page 4: starts with "CIP", not "Antibiogram, continued"',
    ])
    const low = microPages(3, KEY)
    low[2]!.find((run) => run.text === 'Antibiogram')!.y = 100
    expect(microPdfProblems(low, { names: NAMES, key: KEY })).toEqual([
      'page 3: starts with "Enterobacterales", not "Antibiogram"',
    ])
  })

  test('finds a reference name outside the key, a key name joined to text, and the key changed', () => {
    const outside = microPages(3, KEY)
    outside[1]!.push(at('Ciprofloxacin', 42.5, 500))
    outside[2]!.push(at('Tested against Ampicillin', 42.5, 500))
    expect(microPdfProblems(outside, { names: NAMES, key: KEY })).toEqual([
      'page 2: a reference name outside a key name cell: "Ciprofloxacin"',
      'page 2: D51 wording ["Ciprofloxacin"]',
      'page 2: reference names outside the key ["Ciprofloxacin"]',
      'page 3: a reference name outside a key name cell: "Tested against Ampicillin"',
      'page 3: D51 wording ["Ampicillin"]',
      'page 3: reference names outside the key ["Ampicillin"]',
    ])
    const joined = microPages(3, KEY)
    const name = joined[2]!.find((run) => run.text === 'Ampicillin')!
    joined[2]!.push(at('-free', name.end, name.y))
    expect(microPdfProblems(joined, { names: NAMES, key: KEY })).toEqual([
      'page 3: a key name joined to other text on its line: "Ampicillin"',
    ])
    expect(microPdfProblems(microPages(3, KEY), { names: NAMES, key: KEY.slice(1) })).toEqual([
      'the names drawn ["Ampicillin","Ciprofloxacin","Fosfomycin (oral)"], not the key ["Ciprofloxacin","Fosfomycin (oral)"]',
    ])
  })

  test('finds a name, D51 wording and an identifier split across strings with no gap between them', () => {
    // Each drawn as two strings that touch, read from a built file: the page shows one word.
    const split = (first: string, second: string) =>
      pdfPageTexts(
        pdfWithPages([
          [shown(first, 42, 500), shown(second, 42 + [...first].length * 4, 500)].join('\n'),
        ]),
      )[0]!
    const problems = (extra: PdfTextRun[]) => {
      const pages = microPages(3, KEY)
      pages[1]!.push(...extra)
      return microPdfProblems(pages, { names: NAMES, key: KEY }).join('\n')
    }
    expect(problems(split('Am', 'picillin'))).toMatch(
      /^page 2: reference names outside the key \["Ampicillin"\]$/m,
    )
    expect(problems(split('the first ch', 'oice'))).toMatch(
      /^page 2: D51 wording \[.*"first choice".*\]$/m,
    )
    expect(problems(split('P-', '7F3K9Q'))).toMatch(
      /^page 2: identifiers or word joiners \["patient code: P-7F3K9Q"\]$/m,
    )
    expect(problems(split('NPHRL-261121', '-0042'))).toMatch(
      /^page 2: identifiers or word joiners \["accession number: NPHRL-261121-0042"\]$/m,
    )
    // Set upwards, touching: one word too.
    const splitUpwards = pdfPageTexts(
      pdfWithPages([[upwards('Am', 30, 300), upwards('picillin', 30, 308)].join('\n')]),
    )[0]!
    expect(problems(splitUpwards)).toMatch(
      /^page 2: reference names outside the key \["Ampicillin"\]$/m,
    )
    // Drawn one after the other but apart on the page: the drawing-order net still sees it.
    const apart = pdfPageTexts(
      pdfWithPages([[shown('Am', 42, 520), shown('picillin', 300, 200)].join('\n')]),
    )[0]!
    expect(problems(apart)).toMatch(/^page 2: reference names outside the key \["Ampicillin"\]$/m)
    // A word joiner in a run is found too.
    expect(problems([at('Demo Hospital B (made-\u2060up)', 42.5, 400)])).toMatch(
      /^page 2: identifiers or word joiners \[.*U\+2060.*\]$/m,
    )
  })

  test('finds D51 wording in a run of its own, on any page', () => {
    const advice = microPages(3, KEY)
    advice[0]!.push(at('the first choice', 42.5, 400))
    expect(microPdfProblems(advice, { names: NAMES, key: KEY })).toEqual([
      'page 1: D51 wording ["first choice"]',
    ])
  })
})

/*
 * The summary-table lookup (plan S3.7, the demo story's PDF check): a pure function over decoded
 * runs, proven on synthetic runs laid out as SummaryPdfWriter draws a table (key figures at 8.5 pt,
 * an 11 pt leading for wrapped lines, about 16 pt from one row's last baseline to the next row's
 * first; left-aligned columns start at their cell's left edge, numeric columns end at its right
 * edge; a figure may be drawn glyph by glyph).
 */
test.describe('PDF summary table lookup (S3.7)', () => {
  const SIZE = 8.5
  const WIDTH = 4.2
  /** A run starting at x. */
  const left = (text: string, x: number, y: number, size = SIZE): PdfTextRun => ({
    text,
    x,
    y,
    end: x + text.length * WIDTH,
    size,
    rotated: false,
  })
  /** A run ending at `end` (a numeric column). */
  const right = (text: string, end: number, y: number, size = SIZE): PdfTextRun =>
    left(text, end - text.length * WIDTH, y, size)
  /** A figure drawn glyph by glyph, ending at `end`. */
  const glyphs = (text: string, end: number, y: number): PdfTextRun[] =>
    [...text].map((glyph, index) => left(glyph, end - (text.length - index) * WIDTH, y))

  /** Column edges of the key figures with a CI column (ResultsSummaryContent.WITH_CI from x 40). */
  const FIGURE = 43
  const THIS_PERIOD = 209
  const CI = 291
  const PREVIOUS = 397
  const CHANGE = 401
  const NOTE = 471

  /** A heading, the header (the previous period's wrapped), and rows of label lines and a value. */
  function table(
    heading: string,
    top: number,
    rows: { label: string[]; value: string; byGlyph?: boolean }[],
  ): PdfTextRun[] {
    const runs: PdfTextRun[] = [left(heading, 40, top, 11)]
    let y = top - 20
    runs.push(
      left('Figure', FIGURE, y),
      right('This period', THIS_PERIOD, y),
      right('95% CI', CI, y),
      right('Previous period,', PREVIOUS, y),
      right('29 Sep – 28 Oct', PREVIOUS, y - 11),
      left('Change', CHANGE, y),
      left('Note', NOTE, y),
    )
    y -= 11 + 16
    for (const row of rows) {
      row.label.forEach((line, index) => runs.push(left(line, FIGURE, y - index * 11)))
      if (row.byGlyph) runs.push(...glyphs(row.value, THIS_PERIOD, y))
      else runs.push(right(row.value, THIS_PERIOD, y))
      runs.push(right('–', CI, y), right('1,000', PREVIOUS, y), left('up 1.0% vs', CHANGE, y))
      runs.push(left('29 Sep – 28 Oct', CHANGE, y - 11))
      y -= (Math.max(row.label.length, 2) - 1) * 11 + 16
    }
    return runs
  }

  const REAL = [
    { label: ['Tests completed'], value: '23,603', byGlyph: true },
    { label: ['Dengue IgM tests'], value: '652' },
    { label: ['Dengue IgM positivity'], value: '9.5%' },
  ]
  const query = (row: string) => ({ heading: 'Key figures', column: 'This period', row })

  test('the layout’s structure (equal-width glyphs): each label with its own row, a figure drawn glyph by glyph joined', () => {
    const runs = table('Key figures', 700, REAL)
    expect(pdfTableCell(runs, query('Tests completed'))).toBe('23,603')
    expect(pdfTableCell(runs, query('Dengue IgM tests'))).toBe('652')
    expect(pdfTableCell(runs, query('Dengue IgM positivity'))).toBe('9.5%')
    // The wrapped header is read whole; other columns of the same row.
    expect(
      pdfTableCell(runs, {
        heading: 'Key figures',
        column: 'Previous period',
        row: 'Dengue IgM tests',
      }),
    ).toBe('1,000')
    expect(
      pdfTableCell(runs, { heading: 'Key figures', column: 'Change', row: 'Dengue IgM tests' }),
    ).toBe('up 1.0% vs 29 Sep – 28 Oct')
  })

  test('swapped values are read where they are drawn', () => {
    const runs = table('Key figures', 700, [
      { label: ['Tests completed'], value: '652' },
      { label: ['Dengue IgM tests'], value: '23,603' },
    ])
    expect(pdfTableCell(runs, query('Tests completed'))).toBe('652')
    expect(pdfTableCell(runs, query('Dengue IgM tests'))).toBe('23,603')
  })

  test('a repeated "This period" header in a second table: only the named table is read', () => {
    const runs = [
      ...table('Key figures', 700, REAL),
      ...table('Figures by test', 450, [{ label: ['Tests completed'], value: '999' }]),
    ]
    expect(pdfTableCell(runs, query('Tests completed'))).toBe('23,603')
    expect(
      pdfTableCell(runs, {
        heading: 'Figures by test',
        column: 'This period',
        row: 'Tests completed',
      }),
    ).toBe('999')
  })

  test('a wrapped label whose first line equals another label is a row of its own', () => {
    const runs = table('Key figures', 700, [
      { label: ['Tests completed'], value: '23,603' },
      { label: ['Tests completed', 'per week'], value: '77' },
    ])
    expect(pdfTableCell(runs, query('Tests completed'))).toBe('23,603')
    expect(pdfTableCell(runs, query('Tests completed per week'))).toBe('77')
  })

  test('the table ends at the first line that is not one of its rows; unknown rows, columns and headings throw', () => {
    const runs = [
      ...table('Key figures', 700, REAL),
      // A paragraph after the table, at the page margin in another size, naming a label.
      left('Tests completed counts every result received.', 40, 560, 8),
    ]
    expect(pdfTableCell(runs, query('Tests completed'))).toBe('23,603')
    expect(() =>
      pdfTableCell(runs, query('Tests completed counts every result received.')),
    ).toThrow(/0 rows labelled/)
    expect(() => pdfTableCell(runs, query('Abnormal results'))).toThrow(/0 rows labelled/)
    expect(() =>
      pdfTableCell(runs, { heading: 'Key figures', column: 'Last period', row: 'Tests completed' }),
    ).toThrow(/0 columns headed/)
    expect(() =>
      pdfTableCell(runs, { heading: 'Key figure', column: 'This period', row: 'Tests completed' }),
    ).toThrow(/alone on 0 lines/)
    // Two rows with one label: refused, never one of them picked.
    const twice = table('Key figures', 700, [
      { label: ['Tests completed'], value: '1' },
      { label: ['Tests completed'], value: '2' },
    ])
    expect(() => pdfTableCell(twice, query('Tests completed'))).toThrow(/2 rows labelled/)
  })
})

/*
 * The same lookup on runs placed with the writer's real geometry (SummaryPdfWriter, PdfTokens,
 * ResultsSummaryContent): the 15 mm margin, the key-figures column widths with and without the CI
 * column, 3 pt cell padding, 8.5 pt text on an 11 pt leading, rows a text height plus twice the
 * padding apart, and Public Sans's own advances (per 1,000 em, read from the bundled fonts); a
 * figure drawn as the writer draws it, each digit centred in the widest digit's cell, so a last
 * "1" ends about 1 pt inside its column's edge.
 */
test.describe('PDF summary table lookup on the writer’s geometry (S3.7)', () => {
  /** Public Sans Regular and SemiBold advances per 1,000 em (backend/src/main/resources/pdf/fonts). */
  const REGULAR: Readonly<Record<string, number>> = {
    '0': 612,
    '1': 407,
    '2': 596,
    '3': 630,
    '4': 628.5,
    '5': 640.5,
    '6': 622.5,
    '7': 600.5,
    '8': 647.5,
    '9': 624.5,
    A: 710,
    B: 670.5,
    C: 688.5,
    D: 693.5,
    E: 620.5,
    F: 594,
    G: 733,
    H: 766,
    I: 283,
    J: 388.5,
    K: 682,
    L: 577.5,
    M: 885.5,
    N: 754,
    O: 734,
    P: 636.5,
    Q: 747.5,
    R: 676.5,
    S: 670,
    T: 593.5,
    U: 700.5,
    V: 672.5,
    W: 953.5,
    X: 688,
    Y: 607,
    Z: 637,
    a: 553,
    b: 596.5,
    c: 543.5,
    d: 596.5,
    e: 566.5,
    f: 396,
    g: 622.5,
    h: 576.5,
    i: 247.5,
    j: 262.5,
    k: 561.5,
    l: 303,
    m: 865,
    n: 577,
    o: 565.5,
    p: 595.5,
    q: 595.5,
    r: 391,
    s: 506,
    t: 389,
    u: 580.5,
    v: 504.5,
    w: 780,
    x: 564.5,
    y: 535,
    z: 480.5,
    ' ': 243,
    ',': 241.5,
    '.': 225,
    '%': 904,
    '(': 302.5,
    ')': 309,
    '–': 555,
  }
  const SEMIBOLD: Readonly<Record<string, number>> = {
    '0': 629.5,
    '1': 418.5,
    '2': 617.5,
    '3': 649,
    '4': 643.5,
    '5': 659,
    '6': 643,
    '7': 614.5,
    '8': 660.5,
    '9': 643,
    A: 719,
    B: 678,
    C: 704.5,
    D: 708,
    E: 628.5,
    F: 604.5,
    G: 747,
    H: 768,
    I: 296.5,
    J: 395.5,
    K: 701,
    L: 577.5,
    M: 903,
    N: 769.5,
    O: 748.5,
    P: 645,
    Q: 761.5,
    R: 687,
    S: 682,
    T: 606,
    U: 713.5,
    V: 689.5,
    W: 961.5,
    X: 704,
    Y: 640,
    Z: 654.5,
    a: 560,
    b: 603,
    c: 545.5,
    d: 603,
    e: 572,
    f: 396.5,
    g: 626,
    h: 585,
    i: 258,
    j: 276.5,
    k: 571.5,
    l: 317,
    m: 881.5,
    n: 585.5,
    o: 571,
    p: 602,
    q: 602,
    r: 402.5,
    s: 517.5,
    t: 404,
    u: 588.5,
    v: 513,
    w: 784.5,
    x: 577,
    y: 550.5,
    z: 489,
    ' ': 233.5,
    ',': 260.5,
    '.': 249.5,
    '%': 923,
    '(': 319.5,
    ')': 324,
    '–': 575.5,
  }
  const SIZE = 8.5
  const LEADING = 11
  const PADDING = 3
  /** (ascender 1,900 + descender 450) / 2,000 em: the row gap is this plus twice the padding. */
  const TEXT_HEIGHT = (2350 / 2000) * SIZE
  const LEFT = (15 / 25.4) * 72
  const DIGITS = '0123456789'
  const width = (face: Readonly<Record<string, number>>, text: string) =>
    [...text].reduce((sum, char) => {
      const advance = face[char]
      if (advance === undefined) throw new Error(`No advance for "${char}" in the fixture.`)
      return sum + (advance * SIZE) / 1000
    }, 0)
  const cellOf = (face: Readonly<Record<string, number>>) =>
    (Math.max(...[...DIGITS].map((digit) => face[digit]!)) * SIZE) / 1000

  const run = (text: string, x: number, end: number, y: number): PdfTextRun => ({
    text,
    x,
    end,
    y,
    size: SIZE,
    rotated: false,
  })
  /** Words from a left edge, one run (one showText). */
  const words = (face: Readonly<Record<string, number>>, text: string, x: number, y: number) =>
    run(text, x, x + width(face, text), y)
  /** Words ending at a right edge. */
  const wordsRight = (
    face: Readonly<Record<string, number>>,
    text: string,
    right: number,
    y: number,
  ) => run(text, right - width(face, text), right, y)
  /** A figure ending at a right edge, as SummaryPdfWriter draws it: digits centred in digit cells. */
  function figure(text: string, right: number, y: number): PdfTextRun[] {
    const cell = cellOf(REGULAR)
    const total = [...text].reduce(
      (sum, char) => sum + (DIGITS.includes(char) ? cell : width(REGULAR, char)),
      0,
    )
    let cursor = right - total
    return [...text].map((char) => {
      const own = width(REGULAR, char)
      const x = DIGITS.includes(char) ? cursor + (cell - own) / 2 : cursor
      cursor += DIGITS.includes(char) ? cell : own
      return run(char, x, x + own, y)
    })
  }
  /** Greedy wrapping at spaces within a width (SummaryPdfWriter.wrap). */
  function wrapped(face: Readonly<Record<string, number>>, text: string, inner: number): string[] {
    const lines: string[] = []
    for (const word of text.split(' ')) {
      const last = lines[lines.length - 1]
      if (last !== undefined && width(face, `${last} ${word}`) <= inner) {
        lines[lines.length - 1] = `${last} ${word}`
      } else {
        lines.push(word)
      }
    }
    return lines
  }

  interface Column {
    header: string
    width: number
    numeric: boolean
  }
  const WITH_CI: Column[] = [
    { header: 'Figure', width: 100, numeric: false },
    { header: 'This period', width: 72, numeric: true },
    { header: '95% CI', width: 82, numeric: true },
    { header: 'Previous period, 29 Sep – 28 Oct', width: 106, numeric: true },
    { header: 'Change', width: 70, numeric: false },
    { header: 'Note', width: 80, numeric: false },
  ]
  const WITHOUT_CI: Column[] = [
    { header: 'Figure', width: 120, numeric: false },
    { header: 'This period', width: 90, numeric: true },
    { header: 'Previous period, 29 Sep – 28 Oct', width: 106, numeric: true },
    { header: 'Change', width: 90, numeric: false },
    { header: 'Note', width: 104, numeric: false },
  ]

  /** The key figures: "Key figures", the header, then rows of cells (figures in numeric columns). */
  function keyFigures(columns: Column[], rows: string[][]): PdfTextRun[] {
    const runs: PdfTextRun[] = [words(SEMIBOLD, 'Key figures', LEFT, 700)]
    const edges = columns.map((_, index) =>
      columns.slice(0, index).reduce((sum, column) => sum + column.width, LEFT),
    )
    let top = 700 - 15
    const row = (cells: string[], header: boolean) => {
      const face = header ? SEMIBOLD : REGULAR
      const baseline = top - PADDING - (1900 / 2000) * SIZE
      let most = 1
      cells.forEach((cell, index) => {
        if (cell === '') return
        const column = columns[index]!
        const left = edges[index]! + PADDING
        const right = edges[index]! + column.width - PADDING
        const lines =
          !header && column.numeric ? [cell] : wrapped(face, cell, column.width - 2 * PADDING)
        most = Math.max(most, lines.length)
        lines.forEach((line, number) => {
          const y = baseline - number * LEADING
          if (!header && column.numeric) runs.push(...figure(line, right, y))
          else if (column.numeric) runs.push(wordsRight(face, line, right, y))
          else runs.push(words(face, line, left, y))
        })
      })
      top -= (most - 1) * LEADING + TEXT_HEIGHT + 2 * PADDING
    }
    row(
      columns.map((column) => column.header),
      true,
    )
    for (const cells of rows) row(cells, false)
    return runs
  }
  const query = (row: string, column = 'This period') => ({ heading: 'Key figures', column, row })

  test('the numbers: the largest digit inset, the tolerance, and the margins to the columns', () => {
    const inset = (face: Readonly<Record<string, number>>) =>
      Math.max(
        ...[...DIGITS].map(
          (digit) => (Math.max(...[...DIGITS].map((d) => face[d]!)) - face[digit]!) / 2,
        ),
      )
    // The writer's widest digit ("8") less the narrowest ("1"), halved, per 1,000 em.
    expect(inset(REGULAR)).toBe(120.25)
    expect(inset(SEMIBOLD)).toBe(121)
    expect(DIGIT_INSET_EM * 1000).toBeGreaterThanOrEqual(Math.max(inset(REGULAR), inset(SEMIBOLD)))
    const tolerance = edgeTolerance(SIZE)
    expect(tolerance).toBeCloseTo(1.2785, 4)
    expect(tolerance - (inset(SEMIBOLD) * SIZE) / 1000).toBeCloseTo(ROUNDING, 6)
    // Inside a figure two digits are at most twice the inset apart; cells are 6 pt apart.
    expect(2 * DIGIT_INSET_EM * SIZE + ROUNDING).toBeLessThan(3)
    expect(2 * PADDING).toBeGreaterThan(3)
    // Within a row the baselines step a leading; between rows a text height and two paddings.
    expect(LEADING).toBeLessThan(1.6 * SIZE)
    expect(TEXT_HEIGHT + 2 * PADDING).toBeGreaterThan(1.6 * SIZE)
    // Every two columns' left edges and right edges, from the header as drawn, in both layouts.
    for (const columns of [WITH_CI, WITHOUT_CI]) {
      const runs = keyFigures(columns, [])
      const header = runs.filter((candidate) => candidate.y === runs[1]!.y)
      let least = Infinity
      header.forEach((a, index) =>
        header.slice(index + 1).forEach((b) => {
          least = Math.min(least, Math.abs(a.x - b.x), Math.abs(a.end - b.end))
        }),
      )
      expect(least).toBeGreaterThan(2 * tolerance + COLUMN_MARGIN)
      test.info().annotations.push({
        type: 'margin',
        description: `${columns.length} columns: least edge distance ${least.toFixed(2)} pt, tolerance ${tolerance.toFixed(4)} pt, so ${(least - 2 * tolerance).toFixed(2)} pt beyond twice the tolerance`,
      })
    }
  })

  test('counts ending in every digit, in both period columns, with and without the CI column', () => {
    for (const columns of [WITH_CI, WITHOUT_CI]) {
      const ci = columns.length === 6
      const rows = [...DIGITS].map((digit) => {
        const cells = [`Row ${digit}`, `23,65${digit}`]
        if (ci) cells.push('–')
        cells.push(`1,23${digit}`, 'up 1.0%', '')
        return cells
      })
      const runs = keyFigures(columns, rows)
      for (const digit of DIGITS) {
        expect(pdfTableCell(runs, query(`Row ${digit}`))).toBe(`23,65${digit}`)
        expect(pdfTableCell(runs, query(`Row ${digit}`, 'Previous period'))).toBe(`1,23${digit}`)
      }
    }
  })

  test('a count ending in 1 before another queried row; a percentage, hours and no value', () => {
    const runs = keyFigures(WITH_CI, [
      ['Tests completed', '23,651', '–', '21,001', 'up 12.6%', ''],
      ['Dengue IgM tests', '652', '–', '611', 'up 6.7%', ''],
      ['Dengue IgM positivity', '9.5%', '8.1% to 11.2%', '11.9%', 'down 2.4 pts', ''],
      ['Median turnaround time', '3.6 hours', '–', '–', 'Too few results to compare.', ''],
    ])
    expect(pdfTableCell(runs, query('Tests completed'))).toBe('23,651')
    expect(pdfTableCell(runs, query('Tests completed', 'Previous period'))).toBe('21,001')
    expect(pdfTableCell(runs, query('Dengue IgM tests'))).toBe('652')
    expect(pdfTableCell(runs, query('Dengue IgM positivity'))).toBe('9.5%')
    expect(pdfTableCell(runs, query('Dengue IgM positivity', '95% CI'))).toBe('8.1% to 11.2%')
    expect(pdfTableCell(runs, query('Median turnaround time'))).toBe('3.6 hours')
    expect(pdfTableCell(runs, query('Median turnaround time', 'Previous period'))).toBe('–')
    expect(pdfTableCell(runs, query('Median turnaround time', 'Change'))).toBe(
      'Too few results to compare.',
    )
  })

  test('columns closer than twice the tolerance are refused, never guessed', () => {
    // Two header pieces are at least the 3 pt join distance apart, so their edges can come that
    // close only with a header narrower than half a point: made here by hand, to prove the check.
    const runs = keyFigures(WITH_CI, [['Tests completed', '23,651', '–', '21,001', '', '']])
    const thisPeriod = runs.find((candidate) => candidate.text === 'This period')!
    runs.push(run('·', thisPeriod.end + 3.1, thisPeriod.end + 3.2, thisPeriod.y))
    expect(() => pdfTableCell(runs, query('Tests completed'))).toThrow(/edges 3\.20 pt apart/)
  })
})
