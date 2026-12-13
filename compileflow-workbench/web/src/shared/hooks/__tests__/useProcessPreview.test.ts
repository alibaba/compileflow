import { act, renderHook } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'

import { executePreview } from '@/shared/api/execution'

import { useProcessPreview } from '../useProcessPreview'

vi.mock('@/shared/api/execution', () => ({
  executePreview: vi.fn(),
}))

const request = { code: 'review', modelType: 'BPMN' as const, xml: '<definitions />' }

describe('Process preview reservation', () => {
  it('shares the pending request across consumers and releases on rejection', async () => {
    let reject!: (reason: Error) => void
    vi.mocked(executePreview).mockReturnValueOnce(
      new Promise((_, fail) => {
        reject = fail
      })
    )
    const first = renderHook(() => useProcessPreview())
    const second = renderHook(() => useProcessPreview())

    let response: ReturnType<typeof first.result.current.startPreview> = null
    act(() => {
      response = first.result.current.startPreview(request)
      expect(second.result.current.startPreview(request)).toBeNull()
    })
    expect(first.result.current.executing).toBe(true)
    expect(second.result.current.executing).toBe(true)
    expect(executePreview).toHaveBeenCalledOnce()
    first.unmount()

    const failure = new Error('Network response lost')
    await act(async () => {
      reject(failure)
      await expect(response).rejects.toBe(failure)
    })
    expect(second.result.current.executing).toBe(false)
    vi.mocked(executePreview).mockRejectedValueOnce(new Error('Rejected preview'))
    await act(async () => {
      await expect(second.result.current.startPreview(request)).rejects.toThrow('Rejected preview')
    })
    expect(executePreview).toHaveBeenCalledTimes(2)
    expect(second.result.current.executing).toBe(false)
  })
})
