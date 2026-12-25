import { describe, expect, it } from 'vitest'

import { safeRedirect } from './safeRedirect'

describe('safeRedirect', () => {
  it.each([
    ['/departments', '/departments'],
    ['/d/serology/results', '/d/serology/results'],
    ['/d/serology/results?range=30d', '/d/serology/results?range=30d'],
    // The hash is dropped from return paths.
    ['/d/serology/results?range=30d#top', '/d/serology/results?range=30d'],
    ['/departments#main-content', '/departments'],
    ['/d/haem-chem/../serology/results', '/d/serology/results'],
    ['/', '/'],
  ])('accepts the internal path %j', (value, expected) => {
    expect(safeRedirect(value)).toBe(expected)
  })

  it.each([
    ['an absolute URL', 'https://example.org/'],
    ['a protocol-relative URL', '//example.org/path'],
    ['a backslash trick', '/\\example.org'],
    ['a backslash later on', '/d/\\x'],
    ['a scheme', 'javascript:alert(1)'],
    ['a data URL', 'data:text/html,hello'],
    ['a relative path', 'd/serology/results'],
    ['a dot path', './departments'],
    ['an empty string', ''],
    ['a tab', '/\t/example.org'],
    ['a newline', '/d/x\n'],
    ['the sign-in page', '/login'],
    ['the sign-in page with params', '/login?redirect=%2Fdepartments'],
    ['a very long path', `/${'a'.repeat(2001)}`],
    // Inputs that only become protocol-relative after normalisation.
    ['a dot segment before //', '/.//example.org'],
    ['an encoded dot segment before //', '/%2e//example.org'],
    ['a parent segment before //', '/a/..//example.org/x'],
    ['an encoded parent segment before //', '/%2E%2E//evil.com'],
    ['an encoded backslash after a dot segment', '/.//%5Cexample.org'],
  ])('rejects %s', (_label, value) => {
    expect(safeRedirect(value)).toBeNull()
  })

  it.each([undefined, null, 42, { href: '/x' }])('rejects the non-string %j', (value) => {
    expect(safeRedirect(value)).toBeNull()
  })
})
