import { describe, expect, it } from 'vitest'

import { readUtf8File } from '../fileText'

function fileBytes(bytes: readonly number[]) {
  return { arrayBuffer: async () => new Uint8Array(bytes).buffer }
}

describe('readUtf8File', () => {
  it('retains Chinese, supplementary characters, and a literal replacement character', async () => {
    const text = '支付🚀\uFFFD'
    await expect(readUtf8File(fileBytes([...new TextEncoder().encode(text)]))).resolves.toBe(text)
  })

  it('accepts and removes a UTF-8 BOM without removing later BOM characters', async () => {
    const text = '<bpm name="支付\uFEFF"/>'
    await expect(
      readUtf8File(fileBytes([0xef, 0xbb, 0xbf, ...new TextEncoder().encode(text)]))
    ).resolves.toBe(text)
  })

  it.each([
    ['invalid leading byte', [0xff]],
    ['incomplete sequence', [0xe4, 0xb8]],
    ['invalid continuation byte', [0xc3, 0x28]],
    ['overlong sequence', [0xc0, 0xaf]],
    ['encoded surrogate', [0xed, 0xa0, 0x80]],
  ] as const)('rejects an %s instead of replacing its bytes', async (_label, bytes) => {
    await expect(readUtf8File(fileBytes(bytes))).rejects.toThrow(
      'Imported file must contain valid UTF-8 text'
    )
  })

  it('preserves an asynchronous read error for the owning caller', async () => {
    const error = new Error('File is no longer readable')
    await expect(
      readUtf8File({
        arrayBuffer: async () => {
          throw error
        },
      })
    ).rejects.toBe(error)
  })
})
