import { describe, expect, it } from 'vitest'

import { requireProcessRevision } from '@/shared/contracts/processContract'

import {
  createMockProcess,
  deleteMockProcess,
  getMockProcessByCode,
  publishMockProcess,
  updateMockProcess,
} from '../mockProcessData'

const draft = (code: string) =>
  createMockProcess({ code, name: code, type: 'TBBPM', xml: '<bpm/>', tags: [] })

describe('draft snapshot identity', () => {
  it('rejects old editor updates and deletes after a code is reused', () => {
    const original = draft('snapshot.recreated')
    deleteMockProcess(original.code, original.revision)
    const replacement = draft(original.code)
    expect(replacement.revision).not.toBe(original.revision)
    expect(() =>
      updateMockProcess(original.code, {
        name: 'Stale',
        xml: 'stale',
        tags: [],
        expectedRevision: original.revision,
      })
    ).toThrow('revision mismatch')
    expect(() => deleteMockProcess(original.code, original.revision)).toThrow('revision mismatch')
    expect(getMockProcessByCode(original.code)).toMatchObject(replacement)
  })

  it('refreshes tokens even for identical saves and binds publication retries to the snapshot', () => {
    const original = draft('snapshot.publication')
    const published = publishMockProcess(
      original.code,
      original.revision,
      'publish-snapshot',
      'Release'
    )
    const saved = updateMockProcess(original.code, {
      name: original.name,
      xml: original.xml,
      tags: [],
      expectedRevision: original.revision,
    })
    expect(saved.revision).not.toBe(original.revision)
    expect(
      publishMockProcess(original.code, original.revision, 'publish-snapshot', 'Release')
    ).toEqual(published)
    expect(() =>
      publishMockProcess(saved.code, saved.revision, 'publish-snapshot', 'Release')
    ).toThrow('different publication request')
    deleteMockProcess(saved.code, saved.revision)
    expect(
      publishMockProcess(original.code, original.revision, 'publish-snapshot', 'Release')
    ).toEqual(published)
  })

  it.each([0, 1, null, '', '7', 'not-a-token'])(
    'rejects a malformed response token: %s',
    (value) => {
      expect(() => requireProcessRevision(value)).toThrow('UUID snapshot token')
    }
  )
})
