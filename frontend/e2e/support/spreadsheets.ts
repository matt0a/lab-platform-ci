import { inflateRawSync } from 'node:zlib'

/*
 * Just enough reading of the export files for the E2E checks (plan S3.2),
 * with Node's own zlib so the suite needs no spreadsheet library:
 *  - an .xlsx workbook (a ZIP of XML parts): each sheet's cells as text,
 *    numbers or booleans, by sheet name;
 *  - a CSV file (UTF-8 with byte order mark, RFC 4180) as records of fields.
 * Not a general parser: no ZIP64, no encryption, no formulas.
 */

export type CellValue = string | number | boolean | null

export interface Sheet {
  /** Rows by position (row 1 first); each row's cells by column (A first); gaps are null. */
  rows: CellValue[][]
}

/** The parts of a ZIP archive by name (stored or deflated entries). */
function unzip(file: Buffer): Map<string, Buffer> {
  const EOCD = 0x06054b50
  let eocd = -1
  for (let i = file.length - 22; i >= Math.max(0, file.length - 22 - 0xffff); i--) {
    if (file.readUInt32LE(i) === EOCD) {
      eocd = i
      break
    }
  }
  if (eocd < 0) throw new Error('Not a ZIP file: no end of central directory')
  const entries = file.readUInt16LE(eocd + 10)
  let offset = file.readUInt32LE(eocd + 16)
  const parts = new Map<string, Buffer>()
  for (let n = 0; n < entries; n++) {
    if (file.readUInt32LE(offset) !== 0x02014b50) throw new Error('Bad ZIP central directory')
    const method = file.readUInt16LE(offset + 10)
    const compressedSize = file.readUInt32LE(offset + 20)
    const nameLength = file.readUInt16LE(offset + 28)
    const extraLength = file.readUInt16LE(offset + 30)
    const commentLength = file.readUInt16LE(offset + 32)
    const localOffset = file.readUInt32LE(offset + 42)
    const name = file.toString('utf8', offset + 46, offset + 46 + nameLength)
    offset += 46 + nameLength + extraLength + commentLength

    if (file.readUInt32LE(localOffset) !== 0x04034b50) throw new Error('Bad ZIP local header')
    const localName = file.readUInt16LE(localOffset + 26)
    const localExtra = file.readUInt16LE(localOffset + 28)
    const start = localOffset + 30 + localName + localExtra
    const data = file.subarray(start, start + compressedSize)
    if (method === 0) parts.set(name, Buffer.from(data))
    else if (method === 8) parts.set(name, inflateRawSync(data))
    else throw new Error(`Unsupported ZIP compression method ${method} for ${name}`)
  }
  return parts
}

function decodeXml(text: string): string {
  return text
    .replace(/&#x([0-9a-f]+);/gi, (_, hex: string) => String.fromCodePoint(parseInt(hex, 16)))
    .replace(/&#(\d+);/g, (_, dec: string) => String.fromCodePoint(Number(dec)))
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&apos;/g, "'")
    .replace(/&amp;/g, '&')
}

/** The text of every `<t>` inside a fragment (rich text runs joined). */
function textOf(fragment: string): string {
  return [...fragment.matchAll(/<t(?:\s[^>]*)?>([\s\S]*?)<\/t>|<t(?:\s[^>]*)?\/>/g)]
    .map((match) => decodeXml(match[1] ?? ''))
    .join('')
}

function attribute(attributes: string, name: string): string | undefined {
  return new RegExp(`(?:^|\\s)${name}="([^"]*)"`).exec(attributes)?.[1]
}

/** Column letters to a 0-based index: A → 0, Z → 25, AA → 26. */
function columnIndex(reference: string): number {
  const letters = /^[A-Z]+/.exec(reference)?.[0] ?? 'A'
  let index = 0
  for (const letter of letters) index = index * 26 + (letter.charCodeAt(0) - 64)
  return index - 1
}

function parseSheet(xml: string, shared: readonly string[]): Sheet {
  const rows: CellValue[][] = []
  for (const row of xml.matchAll(/<row\b([^>]*?)(?:\/>|>([\s\S]*?)<\/row>)/g)) {
    const rowNumber = Number(attribute(row[1]!, 'r'))
    const cells: CellValue[] = []
    for (const cell of (row[2] ?? '').matchAll(/<c\b([^>]*?)(?:\/>|>([\s\S]*?)<\/c>)/g)) {
      const attributes = cell[1]!
      const body = cell[2] ?? ''
      const reference = attribute(attributes, 'r')
      const index = reference ? columnIndex(reference) : cells.length
      const type = attribute(attributes, 't')
      const raw = /<v>([\s\S]*?)<\/v>/.exec(body)?.[1]
      let value: CellValue = null
      if (type === 'inlineStr') value = textOf(body)
      else if (type === 's') value = raw === undefined ? null : (shared[Number(raw)] ?? null)
      else if (type === 'str') value = raw === undefined ? null : decodeXml(raw)
      else if (type === 'b') value = raw === undefined ? null : raw === '1'
      else if (raw !== undefined) value = Number(raw)
      while (cells.length < index) cells.push(null)
      cells[index] = value
    }
    while (rows.length < rowNumber - 1) rows.push([])
    rows[(Number.isFinite(rowNumber) ? rowNumber : rows.length + 1) - 1] = cells
  }
  return { rows }
}

/** Every sheet of an .xlsx workbook, by its name. */
export function readWorkbook(file: Buffer): Map<string, Sheet> {
  const parts = unzip(file)
  const text = (name: string) => {
    const part = parts.get(name)
    if (!part) throw new Error(`Workbook part ${name} is missing`)
    return part.toString('utf8')
  }
  const shared = parts.has('xl/sharedStrings.xml')
    ? [...text('xl/sharedStrings.xml').matchAll(/<si>([\s\S]*?)<\/si>/g)].map((si) =>
        textOf(si[1]!),
      )
    : []
  const targets = new Map<string, string>()
  for (const relation of text('xl/_rels/workbook.xml.rels').matchAll(
    /<Relationship\b([^>]*)\/>/g,
  )) {
    const id = attribute(relation[1]!, 'Id')
    const target = attribute(relation[1]!, 'Target')
    if (id && target) targets.set(id, target.replace(/^\/?(xl\/)?/, 'xl/'))
  }
  const sheets = new Map<string, Sheet>()
  for (const sheet of text('xl/workbook.xml').matchAll(/<sheet\b([^>]*)\/>/g)) {
    const name = decodeXml(attribute(sheet[1]!, 'name') ?? '')
    const target = targets.get(attribute(sheet[1]!, 'r:id') ?? '')
    if (!target) throw new Error(`No part for sheet ${name}`)
    sheets.set(name, parseSheet(text(target), shared))
  }
  return sheets
}

/** An Excel date serial (1900 system) as a `yyyy-MM-dd` calendar day. */
export function excelDay(serial: number): string {
  return new Date(Math.round((serial - 25569) * 86_400_000)).toISOString().slice(0, 10)
}

/** RFC 4180 records of a CSV file; a leading UTF-8 byte order mark is required and dropped. */
export function readCsv(file: Buffer): string[][] {
  const BOM = '﻿'
  const text = file.toString('utf8')
  if (!text.startsWith(BOM)) throw new Error('The CSV file has no UTF-8 byte order mark')
  const records: string[][] = []
  let record: string[] = []
  let field = ''
  let quoted = false
  let i = BOM.length
  while (i < text.length) {
    const char = text[i]!
    if (quoted) {
      if (char === '"' && text[i + 1] === '"') {
        field += '"'
        i += 2
        continue
      }
      if (char === '"') quoted = false
      else field += char
      i++
      continue
    }
    if (char === '"' && field === '') quoted = true
    else if (char === ',') {
      record.push(field)
      field = ''
    } else if (char === '\r' && text[i + 1] === '\n') {
      record.push(field)
      records.push(record)
      record = []
      field = ''
      i++
    } else if (char === '\n') {
      record.push(field)
      records.push(record)
      record = []
      field = ''
    } else field += char
    i++
  }
  if (quoted) throw new Error('The CSV file ends inside a quoted field')
  if (field !== '' || record.length > 0) {
    record.push(field)
    records.push(record)
  }
  return records
}
