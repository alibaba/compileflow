import { afterEach, describe, expect, it, vi } from 'vitest'

import { createRandomUuid } from '../identifiers'

afterEach(() => vi.unstubAllGlobals())

describe('execution and revision UUIDs', () => {
  it('uses native secure-context UUID generation when available', () => {
    const randomUuid = vi.fn(() => '00000000-0000-4000-8000-000000000001')
    vi.stubGlobal('crypto', { randomUUID: randomUuid })
    expect(createRandomUuid()).toBe('00000000-0000-4000-8000-000000000001')
    expect(randomUuid).toHaveBeenCalledOnce()
  })
  it('uses cryptographic entropy and sets the exact UUID version and variant on ordinary HTTP', () => {
    const getRandomValues = vi.fn((bytes: Uint8Array) => bytes.fill(255))
    vi.stubGlobal('crypto', { getRandomValues })
    expect(createRandomUuid()).toBe('ffffffff-ffff-4fff-bfff-ffffffffffff')
    expect(getRandomValues).toHaveBeenCalledOnce()
  })
  it('does not fall back to non-cryptographic randomness', () => {
    vi.stubGlobal('crypto', {
      getRandomValues: () => {
        throw new Error('entropy unavailable')
      },
    })
    expect(() => createRandomUuid()).toThrow('entropy unavailable')
  })
})
