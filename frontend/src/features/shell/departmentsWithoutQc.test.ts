import { describe, expect, it } from 'vitest'

import type { Department } from '@/api/entry'

import { departmentsWithoutQc } from './departmentsWithoutQc'

/*
 * The one rule the navigation and the QC guard share (M1-U3 review round 1): the departments
 * list is used only while its last read succeeded.
 */

const LIST: Department[] = [
  {
    code: 'haem-chem',
    name: 'Haematology and Chemistry',
    facilityRequired: false,
    qcConfigured: true,
  },
  { code: 'micro', name: 'Microbiology', facilityRequired: true, qcConfigured: false },
  { code: 'serology', name: 'Serology', facilityRequired: false, qcConfigured: true },
]

describe('departmentsWithoutQc', () => {
  it('names the departments without QC from a list whose last read succeeded', () => {
    expect([...departmentsWithoutQc({ status: 'success', data: LIST })]).toEqual(['micro'])
  })

  it('names none when every department has QC', () => {
    const configured = LIST.map((department) => ({ ...department, qcConfigured: true }))
    expect(departmentsWithoutQc({ status: 'success', data: configured }).size).toBe(0)
  })

  it.each([
    ['nothing has asked for the list', undefined],
    ['the first read is on its way', { status: 'pending' as const, data: undefined }],
    ['the first read failed', { status: 'error' as const, data: undefined }],
    ['a refresh failed and the old list is kept', { status: 'error' as const, data: LIST }],
  ])('names none while %s (QC_READ alone decides)', (_, state) => {
    expect(departmentsWithoutQc(state).size).toBe(0)
  })
})
