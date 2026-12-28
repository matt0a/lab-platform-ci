/*
 * A zero-dependency look at a downloaded PDF summary (plan S3.10 U3): the
 * `%PDF-` header and `%%EOF` trailer, the Info dictionary's Title and the
 * page tree's page count. The backend saves the summary without object
 * streams, so the Info dictionary and the page tree are plain text in the
 * file. The pages' text is Flate-compressed glyph codes of the embedded
 * fonts; `pdfPageTexts` reads it back through each font's ToUnicode map
 * (plan S3b.13 U6d), with node:zlib, so the e2e can check the antibiogram
 * pages too. The backend tests (PdfSummaryIT) check the text in full.
 *
 * What the page text reader guards against (decided by the main session in
 * the U6d review): these files come only from our own writer
 * (SummaryPdfWriter, PDFBox). The reader guards against a future change in
 * that writer, not against someone crafting a PDF. So it is an allow-list:
 * it accepts exactly the layouts the writer produces today and refuses
 * (throws, naming what it met) anything else, instead of interpreting every
 * possible PDF.
 *
 * It does not check the ToUnicode map against the embedded font's own glyph
 * mapping (its TrueType cmap table). The ToUnicode map is written by PDFBox
 * from that same embedded font; parsing TrueType cmap tables in a test helper
 * is out of proportion; and the PDF's content is checked independently on the
 * backend by PdfSummaryIT and ExportSeededIT, through PDFBox's own text
 * extraction and against the record of every string the writer drew. Here
 * the map is only required to give every glyph visible text: no empty,
 * malformed or odd-length target and no control character.
 */

import { inflateSync } from 'node:zlib'

import { d51Hits, namesIn } from '../../src/test/d51.ts'

import { findIdentifiers, findInvisible } from './identifiers.ts'

/** The file read as Latin-1, one character per byte, so offsets match. */
const asLatin1 = (file: Buffer) => file.toString('latin1')

/** Starts with `%PDF-` and has `%%EOF` in its last 1,024 bytes (ISO 32000-1, 7.5.2 and 7.5.5). */
export function hasPdfHeaderAndTrailer(file: Buffer): boolean {
  const text = asLatin1(file)
  return text.startsWith('%PDF-') && text.slice(-1024).includes('%%EOF')
}

/** The indirect objects of the file, as text: `n g obj … endobj`. */
function objects(text: string): string[] {
  return [...text.matchAll(/\b\d+\s+\d+\s+obj\b([\s\S]*?)\bendobj\b/g)].map((match) => match[1]!)
}

/** A literal string's bytes from the `(` at `start` (escapes and balanced parentheses, 7.3.4.2). */
function literalString(text: string, start: number): string {
  return literalStringAt(text, start).value
}

/** A literal string's bytes from the `(` at `start`, and the index just after its closing `)`. */
function literalStringAt(text: string, start: number): { value: string; end: number } {
  let depth = 0
  let out = ''
  for (let index = start; index < text.length; index++) {
    const c = text[index]!
    if (c === '\\') {
      const next = text[++index]!
      const escapes: Record<string, string> = {
        n: '\n',
        r: '\r',
        t: '\t',
        b: '\b',
        f: '\f',
        '(': '(',
        ')': ')',
        '\\': '\\',
      }
      if (next in escapes) {
        out += escapes[next]
      } else if (/[0-7]/.test(next)) {
        const octal = /^[0-7]{1,3}/.exec(text.slice(index, index + 3))![0]
        out += String.fromCharCode(parseInt(octal, 8))
        index += octal.length - 1
      } else if (next === '\r' || next === '\n') {
        // A line continuation: nothing.
        if (next === '\r' && text[index + 1] === '\n') index++
      } else {
        out += next
      }
      continue
    }
    if (c === '(') {
      if (depth++ > 0) out += c
      continue
    }
    if (c === ')') {
      if (--depth === 0) return { value: out, end: index + 1 }
      out += c
      continue
    }
    out += c
  }
  throw new Error('Unterminated literal string in the PDF.')
}

/** A hex string's text (7.3.4.3): UTF-16BE after a byte order mark, else one byte per character. */
function hexString(hex: string): string {
  const digits = hex.replace(/\s+/g, '')
  const bytes = (digits.length % 2 ? `${digits}0` : digits).match(/../g) ?? []
  const values = bytes.map((pair) => parseInt(pair, 16))
  if (values[0] === 0xfe && values[1] === 0xff) {
    let out = ''
    for (let index = 2; index + 1 < values.length; index += 2) {
      out += String.fromCharCode((values[index]! << 8) | values[index + 1]!)
    }
    return out
  }
  return String.fromCharCode(...values)
}

/**
 * The Info dictionary's `/Title`, the one the trailer names (`/Info n g R`),
 * as text. The backend writes it in ASCII, so it is a literal string; a hex
 * string is read too. Null when there is none.
 */
export function pdfTitle(file: Buffer): string | null {
  const text = asLatin1(file)
  const infos = [...text.matchAll(/\/Info\s+(\d+)\s+(\d+)\s+R\b/g)]
  if (infos.length === 0) return null
  const [, number, generation] = infos[infos.length - 1]!
  const object = new RegExp(`\\b${number}\\s+${generation}\\s+obj\\b`).exec(text)
  if (!object) return null
  const end = text.indexOf('endobj', object.index)
  const dictionary = text.slice(object.index, end === -1 ? undefined : end)
  const title = /\/Title\s*([(<])/.exec(dictionary)
  if (!title) return null
  const at = object.index + title.index + title[0].length - 1
  if (title[1] === '(') return literalString(text, at)
  const close = text.indexOf('>', at)
  return hexString(text.slice(at + 1, close))
}

/**
 * The document's page count: `/Count` of the root of the page tree, the one
 * `/Type /Pages` dictionary with no `/Parent` (7.7.3.2). Null when there is none.
 */
export function pdfPageCount(file: Buffer): number | null {
  const roots = objects(asLatin1(file)).filter(
    (body) => /\/Type\s*\/Pages\b/.test(body) && !/\/Parent\b/.test(body),
  )
  if (roots.length !== 1) return null
  const count = /\/Count\s+(\d+)/.exec(roots[0]!)
  return count ? Number(count[1]) : null
}

/** What the e2e checks of a downloaded PDF summary, in one object for one assertion. */
export function describePdf(file: Buffer) {
  return {
    headerAndTrailer: hasPdfHeaderAndTrailer(file),
    pages: pdfPageCount(file),
    title: pdfTitle(file),
  }
}

/*
 * The pages' text (plan S3b.13 U6d and its review). The backend draws each
 * string with one text-showing operator (PDFBox `showText`), and a figure
 * whose digits sit in cells glyph by glyph inside a /Span with the figure as
 * its /ActualText (PDF 32000-1, 14.9.4). Every glyph painted is decoded
 * through its font's ToUnicode map, inside a span too, and the span's
 * ActualText must equal the glyphs it covers. Only what the backend's writer
 * emits is read: indirect objects without object streams, Flate or
 * unfiltered streams, two-byte (Identity-H) fonts with a ToUnicode map and
 * widths, the content operators of WRITER_OPERATORS, one string per text
 * object (or one figure's glyphs, left to right on one baseline, in a span),
 * text in one of the writer's three dark text colours, upright or set upwards
 * by a quarter turn, and no two runs of one line overlapping. Anything else
 * throws, naming what it met (an XObject's `Do`, `TJ`, `cm`, an annotation,
 * an unmapped glyph or one mapped to no visible text, a span that is nested,
 * moves back or disagrees with its glyphs, text in another colour, text over
 * text), so a check never passes on text the reader did not read or could
 * not order. The backend's files hold no XObject at all (no /XObject, Form,
 * Image, ExtGState, Pattern or Shading in any preview), so `Do` is refused
 * rather than followed.
 */

/** One string a page draws: its text, where its glyphs start and end on the baseline, its size. */
export interface PdfTextRun {
  text: string
  /** The first glyph's origin, in points from the page's bottom left. */
  x: number
  y: number
  /**
   * Where the last glyph's advance ends along the run's own direction: an x for upright text, a
   * y for text set upwards (whose x is then its baseline across the page and y its start).
   */
  end: number
  size: number
  /** Set upwards (a chart's value axis title): read in lines of its own, bottom to top. */
  rotated: boolean
}

/** A PDF object as this reader needs it (7.3). */
type PdfToken =
  | { kind: 'number'; value: number }
  | { kind: 'name'; value: string }
  | { kind: 'string'; bytes: string }
  | { kind: 'ref'; value: number }
  | { kind: 'array'; items: PdfToken[] }
  | { kind: 'dict'; entries: Map<string, PdfToken> }
  | { kind: 'op'; value: string }

type PdfDict = Map<string, PdfToken>

const WHITESPACE = '\x00\t\n\f\r '
const DELIMITERS = '()<>[]{}/%'
const isRegular = (c: string) => !WHITESPACE.includes(c) && !DELIMITERS.includes(c)

/** Reads PDF tokens from Latin-1 text: an object's value, or a content stream's operands and operators. */
class PdfLexer {
  private readonly text: string
  position: number

  constructor(text: string, position = 0) {
    this.text = text
    this.position = position
  }

  /** The next token, or null at the end. */
  next(): PdfToken | null {
    this.skipSpace()
    const text = this.text
    if (this.position >= text.length) return null
    const c = text[this.position]!
    if (c === '/') {
      const end = this.regularEnd(this.position + 1)
      const raw = text.slice(this.position + 1, end)
      this.position = end
      return {
        kind: 'name',
        value: raw.replace(/#([0-9a-fA-F]{2})/g, (_, hex: string) =>
          String.fromCharCode(parseInt(hex, 16)),
        ),
      }
    }
    if (c === '(') {
      const { value, end } = literalStringAt(text, this.position)
      this.position = end
      return { kind: 'string', bytes: value }
    }
    if (c === '<' && text[this.position + 1] === '<') {
      this.position += 2
      const entries: PdfDict = new Map()
      for (;;) {
        this.skipSpace()
        if (this.position >= text.length) throw new Error('Unterminated dictionary in the PDF.')
        if (text.startsWith('>>', this.position)) {
          this.position += 2
          return { kind: 'dict', entries }
        }
        const key = this.next()
        const value = this.next()
        if (key?.kind !== 'name' || value == null) {
          throw new Error('A malformed dictionary in the PDF.')
        }
        entries.set(key.value, value)
      }
    }
    if (c === '<') {
      const close = text.indexOf('>', this.position)
      if (close === -1) throw new Error('Unterminated hex string in the PDF.')
      const digits = text.slice(this.position + 1, close).replace(/\s+/g, '')
      const pairs = (digits.length % 2 ? `${digits}0` : digits).match(/../g) ?? []
      this.position = close + 1
      return {
        kind: 'string',
        bytes: String.fromCharCode(...pairs.map((pair) => parseInt(pair, 16))),
      }
    }
    if (c === '[') {
      this.position++
      const items: PdfToken[] = []
      for (;;) {
        this.skipSpace()
        if (this.position >= text.length) throw new Error('Unterminated array in the PDF.')
        if (text[this.position] === ']') {
          this.position++
          return { kind: 'array', items }
        }
        items.push(this.next()!)
      }
    }
    const number = /^[+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?/.exec(
      text.slice(this.position, this.position + 32),
    )
    if (number) {
      this.position += number[0].length
      // An indirect reference: two integers and R (7.3.10).
      if (/^\d+$/.test(number[0])) {
        const ref = /^\s+\d+\s+R(?![^\s()<>[\]{}/%])/.exec(
          text.slice(this.position, this.position + 32),
        )
        if (ref) {
          this.position += ref[0].length
          return { kind: 'ref', value: Number(number[0]) }
        }
      }
      return { kind: 'number', value: Number(number[0]) }
    }
    const end = this.regularEnd(this.position)
    if (end === this.position) throw new Error(`An unexpected "${c}" in the PDF.`)
    const op = text.slice(this.position, end)
    this.position = end
    return { kind: 'op', value: op }
  }

  private regularEnd(from: number): number {
    let end = from
    while (end < this.text.length && isRegular(this.text[end]!)) end++
    return end
  }

  private skipSpace() {
    const text = this.text
    while (this.position < text.length) {
      const c = text[this.position]!
      if (WHITESPACE.includes(c)) {
        this.position++
      } else if (c === '%') {
        while (this.position < text.length && !'\r\n'.includes(text[this.position]!)) {
          this.position++
        }
      } else {
        return
      }
    }
  }
}

/** One indirect object: its value and, for a stream, its raw (still encoded) bytes. */
interface IndirectObject {
  value: PdfToken
  stream: Buffer | null
}

/** Every indirect object by number, in file order (no object streams: the backend saves without them). */
function indirectObjects(file: Buffer): Map<number, IndirectObject> {
  const text = asLatin1(file)
  const found = new Map<number, IndirectObject>()
  const start = /\b(\d+)\s+\d+\s+obj\b/g
  let match: RegExpExecArray | null
  while ((match = start.exec(text))) {
    const number = Number(match[1])
    const lexer = new PdfLexer(text, match.index + match[0].length)
    const value = lexer.next()
    if (value == null) throw new Error(`Object ${number} is empty.`)
    if (value.kind === 'dict') {
      const type = value.entries.get('Type')
      if (type?.kind === 'name' && (type.value === 'ObjStm' || type.value === 'XRef')) {
        throw new Error(`Object ${number} is an object or cross-reference stream: not read here.`)
      }
    }
    const after = /\s*(stream\r?\n|endobj)/y
    after.lastIndex = lexer.position
    const keyword = after.exec(text)
    if (!keyword) throw new Error(`Object ${number}: neither a stream nor endobj after its value.`)
    let stream: Buffer | null = null
    let resume = after.lastIndex
    if (keyword[1]!.startsWith('stream')) {
      const length = value.kind === 'dict' ? value.entries.get('Length') : undefined
      if (length?.kind !== 'number') {
        throw new Error(`Object ${number}: a stream without a direct /Length.`)
      }
      stream = file.subarray(after.lastIndex, after.lastIndex + length.value)
      const close = text.indexOf('endobj', after.lastIndex + length.value)
      if (close === -1) throw new Error(`Object ${number}: no endobj.`)
      resume = close + 'endobj'.length
    }
    found.set(number, { value, stream })
    start.lastIndex = resume
  }
  return found
}

/** The objects of one file, with references followed. */
class PdfObjects {
  private readonly objects: Map<number, IndirectObject>

  constructor(file: Buffer) {
    this.objects = indirectObjects(file)
  }

  /** A value with its reference followed (one level: the backend never chains them). */
  resolve(token: PdfToken | undefined): PdfToken | undefined {
    if (token?.kind !== 'ref') return token
    const found = this.objects.get(token.value)
    if (!found) throw new Error(`Object ${token.value} is referenced but not in the file.`)
    return found.value
  }

  dict(token: PdfToken | undefined, what: string): PdfDict {
    const value = this.resolve(token)
    if (value?.kind !== 'dict') throw new Error(`${what} is not a dictionary.`)
    return value.entries
  }

  /** A stream's decoded bytes as Latin-1 text (Flate or unfiltered, as the backend writes them). */
  streamText(token: PdfToken | undefined, what: string): string {
    if (token?.kind !== 'ref') throw new Error(`${what} is not a reference to a stream.`)
    const found = this.objects.get(token.value)
    if (!found?.stream || found.value.kind !== 'dict') throw new Error(`${what} is not a stream.`)
    const filter = this.resolve(found.value.entries.get('Filter'))
    if (filter == null) return asLatin1(found.stream)
    const flate =
      (filter.kind === 'name' && filter.value === 'FlateDecode') ||
      (filter.kind === 'array' &&
        filter.items.length === 1 &&
        filter.items[0]!.kind === 'name' &&
        filter.items[0]!.value === 'FlateDecode')
    if (!flate) throw new Error(`${what}: a filter other than FlateDecode.`)
    return asLatin1(inflateSync(found.stream))
  }
}

/**
 * A font's ToUnicode map (9.10.3): two-byte codes to text, from its bfchar and bfrange entries.
 * Every target must be text a reader sees: an even, non-zero number of bytes (whole UTF-16
 * units), with no control character (U+0000 to U+001F, U+007F to U+009F); a hex string with an
 * odd number of digits or a character that is not a hex digit is refused, so no glyph can decode
 * to an empty or invisible string.
 */
function toUnicodeMap(cmap: string): Map<number, string> {
  /** The bodies of the map's bfchar or bfrange sections, each hex string in them whole bytes. */
  const sections = (pattern: RegExp) =>
    [...cmap.matchAll(pattern)].map((section) => {
      for (const hex of section[1]!.matchAll(/<([^<>]*)>/g)) {
        if (!/^(?:[0-9A-Fa-f]{2})+$/.test(hex[1]!.replace(/\s+/g, ''))) {
          throw new Error(`A ToUnicode string that is empty or not whole hex bytes: <${hex[1]}>.`)
        }
      }
      return section[1]!
    })
  const map = new Map<number, string>()
  const utf16 = (bytes: string) => {
    if (bytes.length === 0 || bytes.length % 2 !== 0) {
      throw new Error('A ToUnicode target that is not whole UTF-16 units.')
    }
    let out = ''
    for (let index = 0; index + 1 < bytes.length; index += 2) {
      out += String.fromCharCode((bytes.charCodeAt(index) << 8) | bytes.charCodeAt(index + 1))
    }
    return visible(out)
  }
  const visible = (text: string) => {
    const control = (unit: number) => unit <= 0x1f || (unit >= 0x7f && unit <= 0x9f)
    if (text === '' || [...text].some((c) => control(c.charCodeAt(0)))) {
      throw new Error(
        `A ToUnicode target that is empty or a control character: ${JSON.stringify(text)}.`,
      )
    }
    return text
  }
  const code = (bytes: string) => {
    if (bytes.length !== 2) throw new Error('A ToUnicode code that is not two bytes.')
    return (bytes.charCodeAt(0) << 8) | bytes.charCodeAt(1)
  }
  for (const section of sections(/beginbfchar([\s\S]*?)endbfchar/g)) {
    const lexer = new PdfLexer(section)
    for (;;) {
      const source = lexer.next()
      const target = lexer.next()
      if (source == null) break
      if (source.kind !== 'string' || target?.kind !== 'string') {
        throw new Error('A malformed bfchar entry.')
      }
      map.set(code(source.bytes), utf16(target.bytes))
    }
  }
  for (const section of sections(/beginbfrange([\s\S]*?)endbfrange/g)) {
    const lexer = new PdfLexer(section)
    for (;;) {
      const low = lexer.next()
      const high = lexer.next()
      const target = lexer.next()
      if (low == null) break
      if (low.kind !== 'string' || high?.kind !== 'string' || target == null) {
        throw new Error('A malformed bfrange entry.')
      }
      const from = code(low.bytes)
      const to = code(high.bytes)
      for (let at = from; at <= to; at++) {
        if (target.kind === 'array') {
          const item = target.items[at - from]
          if (item?.kind !== 'string') throw new Error('A malformed bfrange array.')
          map.set(at, utf16(item.bytes))
        } else if (target.kind === 'string') {
          const text = utf16(target.bytes)
          // The last UTF-16 unit counts up through the range (9.10.3).
          const last = text.charCodeAt(text.length - 1) + at - from
          if (last > 0xffff) throw new Error('A bfrange that runs past U+FFFF.')
          map.set(at, visible(text.slice(0, -1) + String.fromCharCode(last)))
        } else {
          throw new Error('A malformed bfrange target.')
        }
      }
    }
  }
  return map
}

/** A CID font's advance widths in thousandths of the size (9.7.4.3): /W, else /DW, else 1000. */
function cidWidths(
  objects: PdfObjects,
  font: PdfDict,
  what: string,
): { widths: Map<number, number>; standard: number } {
  const descendants = objects.resolve(font.get('DescendantFonts'))
  if (descendants?.kind !== 'array' || descendants.items.length !== 1) {
    throw new Error(`${what} has no single descendant font.`)
  }
  const cid = objects.dict(descendants.items[0], `${what}'s descendant font`)
  const standardToken = objects.resolve(cid.get('DW'))
  const standard = standardToken?.kind === 'number' ? standardToken.value : 1000
  const widths = new Map<number, number>()
  const list = objects.resolve(cid.get('W'))
  if (list != null) {
    if (list.kind !== 'array') throw new Error(`${what}'s widths are not an array.`)
    const items = list.items.map((item) => objects.resolve(item))
    for (let index = 0; index < items.length;) {
      const first = items[index]
      const second = items[index + 1]
      if (first?.kind !== 'number') throw new Error(`${what}'s widths are malformed.`)
      if (second?.kind === 'array') {
        second.items.forEach((width, offset) => {
          if (width.kind !== 'number') throw new Error(`${what}'s widths are malformed.`)
          widths.set(first.value + offset, width.value)
        })
        index += 2
      } else {
        const width = items[index + 2]
        if (second?.kind !== 'number' || width?.kind !== 'number') {
          throw new Error(`${what}'s widths are malformed.`)
        }
        for (let at = first.value; at <= second.value; at++) widths.set(at, width.value)
        index += 3
      }
    }
  }
  return { widths, standard }
}

/** PDFDocEncoding's characters that differ from Latin-1 (Annex D.2), by byte. */
const PDF_DOC_ENCODING: Record<number, number> = {
  0x18: 0x02d8,
  0x19: 0x02c7,
  0x1a: 0x02c6,
  0x1b: 0x02d9,
  0x1c: 0x02dd,
  0x1d: 0x02db,
  0x1e: 0x02da,
  0x1f: 0x02dc,
  0x80: 0x2022,
  0x81: 0x2020,
  0x82: 0x2021,
  0x83: 0x2026,
  0x84: 0x2014,
  0x85: 0x2013,
  0x86: 0x0192,
  0x87: 0x2044,
  0x88: 0x2039,
  0x89: 0x203a,
  0x8a: 0x2212,
  0x8b: 0x2030,
  0x8c: 0x201e,
  0x8d: 0x201c,
  0x8e: 0x201d,
  0x8f: 0x2018,
  0x90: 0x2019,
  0x91: 0x201a,
  0x92: 0x2122,
  0x93: 0xfb01,
  0x94: 0xfb02,
  0x95: 0x0141,
  0x96: 0x0152,
  0x97: 0x0160,
  0x98: 0x0178,
  0x99: 0x017d,
  0x9a: 0x0131,
  0x9b: 0x0142,
  0x9c: 0x0153,
  0x9d: 0x0161,
  0x9e: 0x017e,
  0xa0: 0x20ac,
}

/** A text string (7.9.2.2): UTF-16BE after its byte order mark, else PDFDocEncoding. */
function textString(bytes: string): string {
  if (bytes.charCodeAt(0) === 0xfe && bytes.charCodeAt(1) === 0xff) {
    let out = ''
    for (let index = 2; index + 1 < bytes.length; index += 2) {
      out += String.fromCharCode((bytes.charCodeAt(index) << 8) | bytes.charCodeAt(index + 1))
    }
    return out
  }
  return [...bytes]
    .map((c) => String.fromCharCode(PDF_DOC_ENCODING[c.charCodeAt(0)] ?? c.charCodeAt(0)))
    .join('')
}

/**
 * Latin ligatures (U+FB00 to U+FB06: "fi" drawn as one glyph) written out, as PDFBox's text
 * stripper does: the backend's font shaping draws them, and a word list must still see "first".
 * Applied alike to painted glyphs and to an ActualText before they are compared.
 */
const withoutLigatures = (text: string) =>
  text.replace(/[\ufb00-\ufb06]/g, (ligature) => ligature.normalize('NFKC'))

/**
 * The content operators the backend's writer emits (SummaryPdfWriter.paintPage and text,
 * PdfChartPainter), the only ones this reader accepts: colours, line width and join, paths and
 * their painting; one text object per string with its font, position (Td, or Tm for an axis
 * title set upwards) and one Tj; a /Span with an ActualText around a figure drawn digit by
 * digit. Any other operator throws, naming it: `Do` (an XObject: the files have none), `TJ`,
 * `'` and `"` (text shown another way), `cm`, `q` and `Q`, `Tc`, `Tw`, `Tz`, `TL`, `Ts`, `Tr`
 * (text placed, spaced, scaled or hidden another way), `BI` (an inline image), `BMC` and others.
 */
const WRITER_OPERATORS = new Set([
  'rg',
  'RG',
  'w',
  'j',
  'm',
  'l',
  'c',
  'h',
  're',
  'f',
  'S',
  'BT',
  'ET',
  'Tf',
  'Td',
  'Tm',
  'Tj',
  'BDC',
  'EMC',
])
/** Inside an ActualText span, only the text of one figure (SummaryPdfWriter.text, digit cells). */
const SPAN_OPERATORS = new Set(['BT', 'ET', 'Tf', 'Td', 'Tj'])

/**
 * The fill colours the writer draws text in (PdfTokens TEXT #1B1F23, MUTED #57606A and WARNING
 * #8A5C00, as `rg` components): all dark, and text is painted after every fill, rule and chart
 * of its page (SummaryPdfWriter.paintPage), so no text is drawn white or hidden under a shape.
 * Text in any other colour is refused, so a light run cannot hide among the read text.
 */
const TEXT_COLOURS: readonly (readonly [number, number, number])[] = [
  [0x1b, 0x1f, 0x23],
  [0x57, 0x60, 0x6a],
  [0x8a, 0x5c, 0x00],
].map((rgb) => rgb.map((component) => component / 255) as unknown as [number, number, number])

interface PdfFont {
  toUnicode: Map<number, string>
  widths: Map<number, number>
  standard: number
}

/** One page's runs, in drawing order, from its content streams and resources. */
function pageRuns(
  objects: PdfObjects,
  page: PdfDict,
  resources: PdfDict,
  at: number,
): PdfTextRun[] {
  if (page.has('Annots')) throw new Error(`Page ${at} has annotations: not read here.`)
  for (const key of resources.keys()) {
    if (!['Font', 'Properties', 'ProcSet'].includes(key)) {
      throw new Error(`Page ${at}'s resources hold /${key}: not read here.`)
    }
  }
  const fonts = new Map<string, PdfFont>()
  const fontDicts = resources.has('Font')
    ? objects.dict(resources.get('Font'), `Page ${at}'s fonts`)
    : new Map<string, PdfToken>()
  for (const [name, reference] of fontDicts) {
    const what = `Page ${at}'s font ${name}`
    const font = objects.dict(reference, what)
    const subtype = objects.resolve(font.get('Subtype'))
    const encoding = objects.resolve(font.get('Encoding'))
    if (subtype?.kind !== 'name' || subtype.value !== 'Type0') {
      throw new Error(`${what} is not a Type0 font.`)
    }
    if (encoding?.kind !== 'name' || encoding.value !== 'Identity-H') {
      throw new Error(`${what} is not Identity-H.`)
    }
    fonts.set(name, {
      toUnicode: toUnicodeMap(objects.streamText(font.get('ToUnicode'), `${what}'s ToUnicode`)),
      ...cidWidths(objects, font, what),
    })
  }
  const properties = resources.has('Properties')
    ? objects.dict(resources.get('Properties'), `Page ${at}'s properties`)
    : new Map<string, PdfToken>()

  const contents = objects.resolve(page.get('Contents'))
  const parts = contents?.kind === 'array' ? contents.items : [page.get('Contents')]
  const content = parts
    .map((part, index) => objects.streamText(part, `Page ${at}'s content ${index + 1}`))
    .join('\n')

  const runs: PdfTextRun[] = []
  /** The open ActualText span: its ActualText and the run of the glyphs painted inside it. */
  let span: { actual: string; run: PdfTextRun | null } | null = null
  let inText = false
  let font: PdfFont | null = null
  let fontName = ''
  let size = 0
  // The text line matrix's origin (Td and Tm set it), the text position along the line (each
  // Tj advances it by its glyphs' widths), and whether Tm set the text upwards.
  let x = 0
  let y = 0
  let cursor = 0
  let rotated = false
  // The fill colour (`rg`; PDF's initial black is not a writer text colour) and the strings
  // shown in the current text object (the writer shows one, or a figure's glyphs in a span).
  let fill: number[] = [0, 0, 0]
  let shownInText = 0
  let operands: PdfToken[] = []

  /** The painted glyphs' text and advance (points), every code decoded through ToUnicode. */
  const decode = (bytes: string) => {
    if (!font) throw new Error(`Page ${at}: text shown before a font is set.`)
    if (bytes.length % 2 !== 0) throw new Error(`Page ${at}: an odd number of bytes in a string.`)
    let text = ''
    let advance = 0
    for (let index = 0; index < bytes.length; index += 2) {
      const code = (bytes.charCodeAt(index) << 8) | bytes.charCodeAt(index + 1)
      const unicode = font.toUnicode.get(code)
      if (unicode == null) throw new Error(`Page ${at}: code ${code} of ${fontName} has no text.`)
      text += unicode
      advance += ((font.widths.get(code) ?? font.standard) * size) / 1000
    }
    return { text: withoutLigatures(text), advance }
  }
  const show = (bytes: string) => {
    if (!inText) throw new Error(`Page ${at}: Tj outside a text object.`)
    if (!TEXT_COLOURS.some((colour) => colour.every((c, i) => Math.abs(c - fill[i]!) < 0.002))) {
      throw new Error(
        `Page ${at}: text in a colour the writer never draws text in (${fill.join(' ')} rg); not read here.`,
      )
    }
    shownInText++
    if (span == null && shownInText > 1) {
      throw new Error(`Page ${at}: more than one string in a text object; the writer draws one.`)
    }
    const { text, advance } = decode(bytes)
    // Upright text advances along x; text set upwards (a quarter turn) along y.
    const run: PdfTextRun = {
      text,
      x: rotated ? x : cursor,
      y: rotated ? cursor : y,
      end: cursor + advance,
      size,
      rotated,
    }
    cursor += advance
    if (span == null) {
      runs.push(run)
    } else if (span.run == null) {
      if (rotated) throw new Error(`Page ${at}: a figure set upwards; not read here.`)
      span.run = run
    } else {
      // The next digit cell, drawn left to right on the figure's baseline as the writer draws
      // it: the glyphs join the figure's run, which ends where this one does. A move back or off
      // the baseline is refused, so the glyphs read in the order they are seen.
      if (run.y !== span.run.y || run.x < span.run.end - 0.01) {
        throw new Error(`Page ${at}: a figure's glyphs move back or leave its baseline.`)
      }
      span.run.text += run.text
      span.run.end = run.end
    }
  }

  const lexer = new PdfLexer(content)
  for (let token = lexer.next(); token != null; token = lexer.next()) {
    if (token.kind !== 'op') {
      operands.push(token)
      continue
    }
    const op = token.value
    if (!WRITER_OPERATORS.has(op)) {
      throw new Error(
        `Page ${at}: the operator "${op}" is not one the summary's writer emits; not read here.`,
      )
    }
    // BDC inside a span is refused as nested, below; EMC closes the span.
    if (span != null && !SPAN_OPERATORS.has(op) && op !== 'EMC' && op !== 'BDC') {
      throw new Error(
        `Page ${at}: "${op}" inside an ActualText span; only a figure's text is read.`,
      )
    }
    const number = (index: number) => {
      const operand = operands[index]
      if (operand?.kind !== 'number') throw new Error(`Page ${at}: ${op} needs numbers.`)
      return operand.value
    }
    switch (op) {
      case 'BT':
        if (inText) throw new Error(`Page ${at}: BT inside a text object.`)
        inText = true
        shownInText = 0
        x = 0
        y = 0
        cursor = 0
        rotated = false
        break
      case 'ET':
        if (!inText) throw new Error(`Page ${at}: ET outside a text object.`)
        inText = false
        break
      case 'Tf': {
        const name = operands[0]
        if (name?.kind !== 'name' || !fonts.has(name.value)) {
          throw new Error(`Page ${at}: an unknown font.`)
        }
        font = fonts.get(name.value)!
        fontName = name.value
        size = number(1)
        break
      }
      case 'Td':
        if (rotated) throw new Error(`Page ${at}: Td after a rotated Tm; not read here.`)
        x += number(0)
        y += number(1)
        cursor = x
        break
      case 'Tm': {
        const [a, b, c, d] = [number(0), number(1), number(2), number(3)]
        const upright = Math.abs(a - 1) < 1e-6 && Math.abs(d - 1) < 1e-6
        const quarterTurn =
          Math.abs(a) < 1e-6 &&
          Math.abs(b - 1) < 1e-6 &&
          Math.abs(c + 1) < 1e-6 &&
          Math.abs(d) < 1e-6
        if (!(upright && Math.abs(b) < 1e-6 && Math.abs(c) < 1e-6) && !quarterTurn) {
          throw new Error(`Page ${at}: a text matrix that scales or skews text; not read here.`)
        }
        x = number(4)
        y = number(5)
        rotated = quarterTurn
        cursor = rotated ? y : x
        break
      }
      case 'rg':
        fill = [number(0), number(1), number(2)]
        if (operands.length !== 3) throw new Error(`Page ${at}: rg without three components.`)
        break
      case 'Tj': {
        const shown = operands[0]
        if (operands.length !== 1 || shown?.kind !== 'string') {
          throw new Error(`Page ${at}: Tj without one string.`)
        }
        show(shown.bytes)
        break
      }
      case 'BDC': {
        if (span != null) throw new Error(`Page ${at}: a span nested in an ActualText span.`)
        if (inText) throw new Error(`Page ${at}: a span opened inside a text object.`)
        const [tag, list] = operands
        if (tag?.kind !== 'name' || tag.value !== 'Span') {
          throw new Error(`Page ${at}: marked content other than a /Span; not read here.`)
        }
        const entries =
          list?.kind === 'dict'
            ? list.entries
            : list?.kind === 'name'
              ? objects.dict(properties.get(list.value), `Page ${at}'s property list ${list.value}`)
              : null
        if (entries == null) throw new Error(`Page ${at}: BDC without a property list.`)
        const actual = objects.resolve(entries.get('ActualText'))
        if (actual?.kind !== 'string' || entries.size !== 1) {
          throw new Error(`Page ${at}: a /Span other than one ActualText; not read here.`)
        }
        span = { actual: withoutLigatures(textString(actual.bytes)), run: null }
        break
      }
      case 'EMC': {
        if (span == null) throw new Error(`Page ${at}: EMC without a span.`)
        if (inText) throw new Error(`Page ${at}: a span closed inside a text object.`)
        const painted = span.run?.text ?? ''
        if (painted !== span.actual) {
          throw new Error(
            `Page ${at}: an ActualText ${JSON.stringify(span.actual)} that differs from the glyphs painted ${JSON.stringify(painted)}.`,
          )
        }
        if (span.run) runs.push(span.run)
        span = null
        break
      }
    }
    operands = []
  }
  if (span != null) throw new Error(`Page ${at}: a marked-content span is not closed.`)
  if (inText) throw new Error(`Page ${at}: a text object is not closed.`)
  return runs
}

/**
 * The text each page draws, page by page in the page tree's order: every
 * shown string as one run, and every figure drawn digit by digit as one run
 * of its painted glyphs (equal to its ActualText), in drawing order.
 */
export function pdfPageTexts(file: Buffer): PdfTextRun[][] {
  const objects = new PdfObjects(file)
  const text = asLatin1(file)
  const roots = [...text.matchAll(/\/Root\s+(\d+)\s+\d+\s+R\b/g)]
  if (roots.length === 0) throw new Error('No /Root in the trailer.')
  const catalog = objects.dict(
    { kind: 'ref', value: Number(roots[roots.length - 1]![1]) },
    'The catalog',
  )
  const pages: PdfTextRun[][] = []
  const walk = (node: PdfDict, inherited: PdfToken | undefined) => {
    const resources = node.get('Resources') ?? inherited
    const type = objects.resolve(node.get('Type'))
    if (type?.kind === 'name' && type.value === 'Pages') {
      const kids = objects.resolve(node.get('Kids'))
      if (kids?.kind !== 'array') throw new Error('A page tree node without /Kids.')
      for (const kid of kids.items) walk(objects.dict(kid, 'A page tree node'), resources)
      return
    }
    const at = pages.length + 1
    const runs = pageRuns(objects, node, objects.dict(resources, `Page ${at}'s resources`), at)
    refuseOverlaps(runs, at)
    pages.push(runs)
  }
  walk(objects.dict(catalog.get('Pages'), 'The page tree'), undefined)
  return pages
}

/**
 * Two runs on one baseline read as one word when the gap between them is under this share of
 * the font size: half of Public Sans's space (about 0.23 em), as PDFBox's text stripper inserts
 * a space only for a gap of about half a space. A wider gap reads as a space.
 */
const JOIN_GAP_EM = 0.12
/** Runs whose baselines differ by less than this (points) are on one line. */
const SAME_LINE = 0.5

/** Runs on one line overlap when one starts this far (points) before the previous one ends. */
const OVERLAP = 0.01

/** One line as displayed: its runs in reading order, and whether each joins the one before with no gap. */
interface DisplayedLine {
  runs: PdfTextRun[]
  joined: boolean[]
}

/** Where a run starts along its own direction (x upright, y set upwards), and its baseline across it. */
const along = (run: PdfTextRun) => (run.rotated ? run.y : run.x)
const across = (run: PdfTextRun) => (run.rotated ? run.x : run.y)

/**
 * The page's lines: upright runs grouped by baseline, top to bottom, each line left to right;
 * then runs set upwards grouped by their baseline across the page, left to right, each line
 * bottom to top (the direction they advance in). Within a line a run joins the one before
 * when the gap between them is under JOIN_GAP_EM of the smaller size.
 */
function displayedLines(runs: readonly PdfTextRun[]): DisplayedLine[] {
  const lines: DisplayedLine[] = []
  for (const rotated of [false, true]) {
    const group = runs
      .filter((run) => run.rotated === rotated)
      .sort((a, b) => (rotated ? a.x - b.x : b.y - a.y) || along(a) - along(b))
    let current: PdfTextRun[] = []
    const flush = () => {
      if (current.length === 0) return
      const sorted = [...current].sort((a, b) => along(a) - along(b))
      lines.push({
        runs: sorted,
        joined: sorted.map(
          (run, index) =>
            index > 0 &&
            along(run) - sorted[index - 1]!.end <
              JOIN_GAP_EM * Math.min(run.size, sorted[index - 1]!.size),
        ),
      })
      current = []
    }
    for (const run of group) {
      if (current.length > 0 && Math.abs(across(current[0]!) - across(run)) >= SAME_LINE) flush()
      current.push(run)
    }
    flush()
  }
  return lines
}

/**
 * Refuses a page where two runs of one line overlap (one starts before the previous one ends):
 * the writer never draws text over text, and overlapping runs have no reading order.
 */
function refuseOverlaps(runs: readonly PdfTextRun[], at: number) {
  for (const line of displayedLines(runs)) {
    line.runs.forEach((run, index) => {
      const before = line.runs[index - 1]
      if (before != null && along(run) < before.end - OVERLAP) {
        throw new Error(
          `Page ${at}: ${JSON.stringify(before.text)} and ${JSON.stringify(run.text)} overlap on one line; not read here.`,
        )
      }
    })
  }
}

/**
 * The page's text as a reader sees it (plan S3b.13 U6d review): one string per line, top to
 * bottom, its runs in x order joined with nothing where no visible gap separates them (so "Am"
 * then "picillin", or "P-" then a code, read as one word) and with a space where one does; a
 * rotated run is a line of its own. `leaveOut` runs (a key's name cells) are replaced by a
 * space, so the text either side never joins across them.
 */
export function pdfDisplayedText(
  runs: readonly PdfTextRun[],
  leaveOut: (run: PdfTextRun) => boolean = () => false,
): string[] {
  return displayedLines(runs).map((line) =>
    line.runs
      .map((run, index) => {
        const text = leaveOut(run) ? ' ' : run.text
        return index > 0 && !line.joined[index] ? ` ${text}` : text
      })
      .join('')
      .replace(/[\s\u00a0]+/g, ' ')
      .trim(),
  )
}

/**
 * Every text of a page a scan applies to: each run alone, the displayed lines, the runs in
 * drawing order joined by spaces (so a phrase split across lines, or drawn out of reading order,
 * is still one text), and, as a second net, each two runs drawn one after the other joined with
 * nothing (so two fragments drawn in turn are seen whole, wherever they sit). `leaveOut` runs
 * are left out of all four, and no pair is made across one.
 */
export function pdfScanTexts(
  runs: readonly PdfTextRun[],
  leaveOut: (run: PdfTextRun) => boolean = () => false,
): string[] {
  const kept = runs.filter((run) => !leaveOut(run))
  const pairs = runs.flatMap((run, index) => {
    const before = runs[index - 1]
    return before != null && !leaveOut(before) && !leaveOut(run) ? [before.text + run.text] : []
  })
  return [
    ...kept.map((run) => run.text),
    ...pdfDisplayedText(runs, leaveOut),
    ...pairs,
    kept
      .map((run) => run.text)
      .join(' ')
      .replace(/[\s\u00a0]+/g, ' ')
      .trim(),
  ]
}

/** The Microbiology summary's first antibiogram page (SummaryPdf.FIRST_ANTIBIOGRAM_PAGE). */
export const FIRST_ANTIBIOGRAM_PAGE = 3
/** The antibiogram's heading on its first page, and on each later one (AntibiogramCells). */
export const ANTIBIOGRAM_HEADING = 'Antibiogram'
export const ANTIBIOGRAM_CONTINUED = 'Antibiogram, continued'

/** What a Microbiology summary's antibiogram pages must hold, from the API's answers. */
export interface MicroPdfExpectation {
  /** The reference list's names (`GET /config/antibiotics`), every entry. */
  names: readonly string[]
  /**
   * The key's names in drawing order: each antibiotic of a table once, in the reference list's
   * order; none when no panel has an organism (then there is no table and no key).
   */
  key: readonly string[]
}

/**
 * What is wrong with a Microbiology summary's pages (plan S3b.13 rows 32 and 35, D118), as a
 * list so one assertion names every problem; empty when none:
 * - at least three pages, the count taken from the layout, never fixed: each page's footer is
 *   exactly "Page N of M" with its own number and the file's count;
 * - "Antibiogram" is the top line of page 3 and of no other page; "Antibiogram, continued" is the
 *   top line of every later page and of no earlier one;
 * - D51 as counts: a reference name is drawn only on the antibiogram pages, only as a whole
 *   string equal to the name with no other text joined to it on its line (a key name cell),
 *   and the names so drawn are exactly the key, in order;
 * - every other text of every page (each run, the displayed lines and the drawing order, see
 *   `pdfScanTexts`) matches neither D51 list (with and without word joiners), holds no
 *   reference name, no identifier and no word joiner.
 */
export function microPdfProblems(
  pages: readonly PdfTextRun[][],
  expected: MicroPdfExpectation,
): string[] {
  const problems: string[] = []
  const count = pages.length
  if (count < FIRST_ANTIBIOGRAM_PAGE) {
    problems.push(`${count} pages; a Microbiology summary has at least ${FIRST_ANTIBIOGRAM_PAGE}`)
  }
  const keyDrawn: string[] = []
  pages.forEach((runs, index) => {
    const page = index + 1
    const footers = runs.filter((run) => /^Page \d+ of \d+$/.test(run.text)).map((run) => run.text)
    if (footers.length !== 1 || footers[0] !== `Page ${page} of ${count}`) {
      problems.push(
        `page ${page}: footers ${JSON.stringify(footers)}, not "Page ${page} of ${count}"`,
      )
    }
    const heading =
      page < FIRST_ANTIBIOGRAM_PAGE
        ? null
        : page === FIRST_ANTIBIOGRAM_PAGE
          ? ANTIBIOGRAM_HEADING
          : ANTIBIOGRAM_CONTINUED
    const headings = runs
      .filter((run) => run.text === ANTIBIOGRAM_HEADING || run.text === ANTIBIOGRAM_CONTINUED)
      .map((run) => run.text)
    if (JSON.stringify(headings) !== JSON.stringify(heading == null ? [] : [heading])) {
      problems.push(`page ${page}: antibiogram headings ${JSON.stringify(headings)}`)
    }
    if (heading != null) {
      const top = runs.reduce<PdfTextRun | null>(
        (highest, run) => (highest == null || run.y > highest.y ? run : highest),
        null,
      )
      if (top?.text !== heading) {
        problems.push(`page ${page}: starts with ${JSON.stringify(top?.text)}, not "${heading}"`)
      }
    }
    // Key name cells: whole runs equal to a reference name, on an antibiogram page.
    const isKeyName = (run: PdfTextRun) =>
      page >= FIRST_ANTIBIOGRAM_PAGE && expected.names.includes(run.text)
    for (const run of runs) {
      if (isKeyName(run)) {
        keyDrawn.push(run.text)
      } else if (namesIn(run.text, expected.names).length > 0) {
        problems.push(`page ${page}: a reference name outside a key name cell: "${run.text}"`)
      }
    }
    for (const line of displayedLines(runs)) {
      line.runs.forEach((run, at) => {
        const joinedBefore = line.joined[at] === true
        const joinedAfter = line.joined[at + 1] === true
        if (isKeyName(run) && (joinedBefore || joinedAfter)) {
          problems.push(`page ${page}: a key name joined to other text on its line: "${run.text}"`)
        }
      })
    }
    const texts = pdfScanTexts(runs, isKeyName)
    const hits = [...new Set(texts.flatMap((text) => d51Hits(text)))]
    if (hits.length > 0) problems.push(`page ${page}: D51 wording ${JSON.stringify(hits)}`)
    const across = [...new Set(texts.flatMap((text) => namesIn(text, expected.names)))]
    if (across.length > 0) {
      problems.push(`page ${page}: reference names outside the key ${JSON.stringify(across)}`)
    }
    const identifiers = [...new Set([...findIdentifiers(texts), ...findInvisible(texts)])]
    if (identifiers.length > 0) {
      problems.push(`page ${page}: identifiers or word joiners ${JSON.stringify(identifiers)}`)
    }
  })
  if (JSON.stringify(keyDrawn) !== JSON.stringify(expected.key)) {
    problems.push(
      `the names drawn ${JSON.stringify(keyDrawn)}, not the key ${JSON.stringify(expected.key)}`,
    )
  }
  return problems
}

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']

/** A `yyyy-MM-dd` day as the summary's Title writes it: "24 Aug 2026", "1 Oct 2026". */
export function summaryDate(day: string): string {
  const [year, month, date] = day.split('-').map(Number)
  return `${date} ${MONTHS[month! - 1]} ${year}`
}

/** The summary's size bounds for the e2e (plan S3.10 U3-3): 10 KB to 2 MB. */
export const PDF_MIN_BYTES = 10 * 1024
export const PDF_MAX_BYTES = 2 * 1024 * 1024

/*
 * A cell of a summary table, found by its row label and its column header (plan S3.7, the demo
 * story's PDF check), from a page's decoded runs only. How the backend draws a table
 * (SummaryPdfWriter `wrappingTable`, `rowOfCells`, `placeLine` and the digit cells of `draw`):
 * a heading paragraph alone on its line, then the header row and one row per figure; every cell
 * of a row starts on the same first baseline, wrapped lines follow one leading lower, the next row
 * a row gap lower; a left-aligned column's lines start at its cell's left edge (cell plus the 3 pt
 * padding), a numeric column's lines end at its right edge, the header's included; a figure is
 * drawn glyph by glyph, each digit centred in a cell of the widest digit's advance, other
 * characters at their own advance. The measured positions are compared with the ideal ones only
 * within the allowances below, each taken from the writer and its font (Public Sans, 2,000 units
 * per em; advances below per 1,000 em), with its margin:
 *  - same line: baselines within 0.5 pt. A row's cells share one computed baseline (0 pt apart);
 *    distinct lines are a leading (11 pt for the key figures) or more apart: 10.5 pt of margin.
 *  - a column's edge: within DIGIT_INSET_EM × size + ROUNDING. A figure whose last glyph is a digit
 *    ends inside the edge by half the widest digit's advance less its own: at most for "1",
 *    Regular (647.5 − 407) / 2 = 120.25, SemiBold (660.5 − 418.5) / 2 = 121 per 1,000 em, so
 *    1.03 pt at 8.5 pt and 0.97 pt at 8 pt (other digits at most 25.75 per 1,000, for "2"; "%",
 *    ")", a letter of "hours" or the "–" of no value end exactly on the edge). ROUNDING (0.25 pt)
 *    covers widths rounded to 1/1,000 em (under 0.005 pt) and written coordinates, fifty times
 *    over. The tolerance is 1.28 pt at 8.5 pt. Every two columns' left edges, and every two right
 *    edges, must be more than twice the tolerance and COLUMN_MARGIN apart, checked on each call,
 *    so a piece can never line up with two columns.
 *  - one piece: runs closer than JOIN (3 pt). Inside a figure two glyphs are at most twice the
 *    digit inset apart (2.06 pt at 8.5 pt, "11"), with ROUNDING checked below JOIN on each call;
 *    two cells' texts are at least twice the 3 pt padding (6 pt) apart: 3 pt of margin.
 *  - the next row: a baseline step above 1.6 × size (13.6 pt at 8.5 pt). Within a row the step is
 *    the leading, 11 pt; between rows it is the text height, (1,900 + 450) / 2,000 × 8.5 =
 *    9.99 pt, plus twice the 3 pt padding, 15.99 pt: 2.6 and 2.4 pt of margin.
 *  - the table's lines: in the header's size, compared exactly (one Tf operand for the table).
 * Anything unexpected throws, naming it.
 */

/** The most a figure's last digit ends inside its column's edge, in em (see above). */
export const DIGIT_INSET_EM = 0.121
/** Allowance for rounded widths and coordinates, in points (see above). */
export const ROUNDING = 0.25
/** Runs closer than this (points) are one piece of a line (see above). */
const JOIN = 3
/** Beyond twice the edge tolerance, the least distance between two columns' edges (points). */
export const COLUMN_MARGIN = 1
/** The allowance on a column's edge at a font size (see above). */
export const edgeTolerance = (size: number) => DIGIT_INSET_EM * size + ROUNDING

/** Which table, which column, which row. */
export interface PdfTableQuery {
  /** The heading drawn just above the table, alone on its line: "Key figures". */
  heading: string
  /** The column's header, wrapped lines joined with a space; matched whole or as its start. */
  column: string
  /** The row's label in the first column, wrapped lines joined with a space; matched whole. */
  row: string
}

interface PdfPiece {
  text: string
  x: number
  end: number
  size: number
}

/** Upright runs as lines (top first), each line's touching runs joined into pieces (left first). */
function pdfLines(runs: readonly PdfTextRun[]): { y: number; pieces: PdfPiece[] }[] {
  const lines: { y: number; runs: PdfTextRun[] }[] = []
  for (const run of [...runs].filter((run) => !run.rotated).sort((a, b) => b.y - a.y)) {
    const line = lines.find((candidate) => Math.abs(candidate.y - run.y) <= 0.5)
    if (line) line.runs.push(run)
    else lines.push({ y: run.y, runs: [run] })
  }
  return lines.map((line) => {
    const pieces: PdfPiece[] = []
    for (const run of line.runs.sort((a, b) => a.x - b.x)) {
      const last = pieces[pieces.length - 1]
      if (last && run.x - last.end < JOIN) {
        // Within a line a cell's runs carry their own spaces (one showText per segment); a gap
        // inside a figure is a digit cell's inset, never a space.
        last.text += run.text
        last.end = run.end
      } else {
        pieces.push({ text: run.text, x: run.x, end: run.end, size: run.size })
      }
    }
    return { y: line.y, pieces }
  })
}

/** The text of one cell of a summary table (see above); throws when the layout is not the writer's. */
export function pdfTableCell(runs: readonly PdfTextRun[], query: PdfTableQuery): string {
  const lines = pdfLines(runs)
  const headings = lines.flatMap((line, index) =>
    line.pieces.length === 1 && line.pieces[0]!.text === query.heading ? [index] : [],
  )
  if (headings.length !== 1) {
    throw new Error(`"${query.heading}" is drawn alone on ${headings.length} lines, not one.`)
  }
  const first = lines[headings[0]! + 1]
  if (!first) throw new Error(`Nothing below "${query.heading}".`)
  const size = first.pieces[0]!.size
  const tolerance = edgeTolerance(size)
  if (2 * DIGIT_INSET_EM * size + ROUNDING >= JOIN) {
    throw new Error(
      `At ${size} pt a figure's glyphs may be ${JOIN} pt apart: no safe join distance.`,
    )
  }
  const columns = first.pieces.map((piece) => ({ text: piece.text, x: piece.x, end: piece.end }))
  // No piece can line up with two columns: their edges are far apart beyond the tolerance.
  for (const [index, column] of columns.entries()) {
    for (const other of columns.slice(index + 1)) {
      const apart = Math.min(Math.abs(column.x - other.x), Math.abs(column.end - other.end))
      if (apart <= 2 * tolerance + COLUMN_MARGIN) {
        throw new Error(
          `Columns "${column.text}" and "${other.text}" have edges ${apart.toFixed(2)} pt apart, within twice the ${tolerance.toFixed(2)} pt tolerance and the margin.`,
        )
      }
    }
  }
  const columnOf = (piece: PdfPiece) => {
    const found = columns.flatMap((column, index) =>
      Math.abs(piece.x - column.x) <= tolerance || Math.abs(piece.end - column.end) <= tolerance
        ? [index]
        : [],
    )
    return found.length === 1 ? found[0]! : -1
  }

  // The table's lines: from the header on, in its size, every piece in a column; then its rows.
  const rows: { y: number; pieces: PdfPiece[] }[][] = []
  for (const line of lines.slice(headings[0]! + 1)) {
    if (line.pieces.some((piece) => piece.size !== size || columnOf(piece) < 0)) break
    const row = rows[rows.length - 1]
    const previous = row?.[row.length - 1]
    if (row && previous && previous.y - line.y <= 1.6 * size) row.push(line)
    else rows.push([line])
  }
  const cells = rows.map((row) =>
    columns.map((_, index) =>
      row
        .flatMap((line) => line.pieces.filter((piece) => columnOf(piece) === index))
        .map((piece) => piece.text)
        .join(' '),
    ),
  )
  const [header, ...body] = cells
  const matching = header!.flatMap((text, index) =>
    text === query.column ||
    text.startsWith(`${query.column} `) ||
    text.startsWith(`${query.column},`)
      ? [index]
      : [],
  )
  if (matching.length !== 1) {
    throw new Error(
      `${matching.length} columns headed "${query.column}" under "${query.heading}": ${JSON.stringify(header)}`,
    )
  }
  const rowsFound = body.filter((cellsOfRow) => cellsOfRow[0] === query.row)
  if (rowsFound.length !== 1) {
    throw new Error(
      `${rowsFound.length} rows labelled "${query.row}" under "${query.heading}": ${JSON.stringify(body.map((cellsOfRow) => cellsOfRow[0]))}`,
    )
  }
  const cell = rowsFound[0]![matching[0]!]!
  if (cell === '') throw new Error(`The "${query.column}" cell of "${query.row}" is empty.`)
  return cell
}
