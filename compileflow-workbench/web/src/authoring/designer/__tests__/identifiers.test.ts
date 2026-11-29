import { afterEach, describe, expect, it, vi } from 'vitest'

const { createUniqueId } = vi.hoisted(() => ({ createUniqueId: vi.fn() }))

vi.mock('@/shared/identifiers', () => ({ createUniqueId }))

afterEach(() => {
  vi.restoreAllMocks()
  vi.resetModules()
  createUniqueId.mockReset()
})

describe('designer process identity', () => {
  it('generates XML-safe IDs when the random suffix starts with a digit or a hyphen', async () => {
    const { generateId } = await import('../identifiers')
    createUniqueId.mockReturnValueOnce('0-edge').mockReturnValueOnce('-edge')
    expect(generateId()).toBe('node_0-edge')
    expect(generateId('flow')).toBe('flow_-edge')
  })

  it('uses independent IDs for the same creation sequence in separate module instances', async () => {
    vi.spyOn(Date, 'now').mockReturnValue(1_800_000_000_000)
    createUniqueId
      .mockReturnValueOnce('a'.repeat(21))
      .mockReturnValueOnce('b'.repeat(21))
      .mockReturnValueOnce('c'.repeat(21))
      .mockReturnValueOnce('d'.repeat(21))

    vi.resetModules()
    const first = await import('../identifiers')
    const firstId = first.generateId()
    const firstCode = first.generateCode()

    vi.resetModules()
    const second = await import('../identifiers')
    const secondId = second.generateId()
    const secondCode = second.generateCode()

    expect(firstId).not.toBe(secondId)
    expect(firstCode).not.toBe(secondCode)
    expect(firstId).toBe(`node_${'a'.repeat(21)}`)
    expect(firstCode).toBe(`node_${'b'.repeat(21)}`)
    expect(secondId).toBe(`node_${'c'.repeat(21)}`)
    expect(secondCode).toBe(`node_${'d'.repeat(21)}`)
  })

  it('preserves a caller prefix and the server process-code alphabet', async () => {
    createUniqueId.mockReturnValue('Ab0_-'.repeat(4) + 'Z')
    const { generateCode } = await import('../identifiers')

    const code = generateCode('order.v2')

    expect(code).toBe('order.v2_Ab0_-Ab0_-Ab0_-Ab0_-Z')
    expect(code).toMatch(/^[A-Za-z0-9][A-Za-z0-9._-]*$/)
    expect(code.length).toBeLessThanOrEqual(128)
  })
})
