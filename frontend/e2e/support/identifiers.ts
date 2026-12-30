/*
 * The identifiers an export must never contain (D37, plan S3.1 and S3.2):
 * patient codes, accession numbers, user logins and internal ids. Used by
 * export.spec.ts on the downloaded files; export-scan.spec.ts proves each
 * kind is caught. Also the invisible word joiner (U+2060) the Microbiology
 * dashboard puts into on-screen facility names, which no export may carry
 * (plan S3b.12).
 */

/** Every seeded login (DevUserSeeder), plus the role logins of later departments. */
export const SEEDED_LOGINS = [
  'admin',
  'director',
  'haemchem.head',
  'haemchem.entry',
  'serology.head',
  'serology.entry',
  'micro.head',
  'micro.entry',
] as const

const escape = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')

export const IDENTIFIER_PATTERNS: readonly (readonly [string, RegExp])[] = [
  ['patient code', /\bP-[0-9A-Z]{6}\b/],
  ['accession number', /NPHRL-\d{6}-\d{4}/],
  [
    'login',
    new RegExp(
      `(?<![\\w.-])(?:${SEEDED_LOGINS.map(escape).join('|')}|[a-z]+\\.(?:head|entry))(?![\\w-])`,
    ),
  ],
  ['UUID', /\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b/i],
]

/**
 * What in `texts` (cells, or a whole file) looks like an identifier, plus any
 * of the given accession numbers (those the page showed). Empty when clean.
 */
export function findIdentifiers(texts: Iterable<string>, accessions: readonly string[] = []) {
  const found: string[] = []
  for (const text of texts) {
    for (const [name, pattern] of IDENTIFIER_PATTERNS) {
      const match = pattern.exec(text)
      if (match) found.push(`${name}: ${match[0]}`)
    }
    for (const accession of accessions) {
      if (text.includes(accession)) found.push(`accession number shown on the page: ${accession}`)
    }
  }
  return found
}

/** The word joiner the dashboard's titles use to keep "(made-up)" whole on screen (S3b.9c). */
export const WORD_JOINER = '\u2060'

/**
 * Every text in `texts` that holds the invisible word joiner (U+2060), shown
 * with the joiner made visible as `<U+2060>`. Empty when clean (S3b.12).
 */
export function findInvisible(texts: Iterable<string>): string[] {
  const found: string[] = []
  for (const text of texts) {
    if (text.includes(WORD_JOINER)) found.push(text.split(WORD_JOINER).join('<U+2060>'))
  }
  return found
}
