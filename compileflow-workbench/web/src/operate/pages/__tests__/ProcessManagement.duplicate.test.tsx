import { act, renderHook, screen, waitFor } from '@testing-library/react'
import { App } from 'antd'
import type { PropsWithChildren } from 'react'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { listMockProcesses } from '@/shared/api/mockProcessData'
import { createProcess, duplicateProcess, listProcesses } from '@/shared/api/processes'
import i18n from '@/shared/i18n'
import * as identifiers from '@/shared/identifiers'

import { useProcessManagementData } from '../ProcessManagement'

vi.mock('@/shared/api/processes', () => ({
  createProcess: vi.fn(),
  deleteProcess: vi.fn(),
  duplicateProcess: vi.fn(),
  listProcesses: vi.fn(),
  importProcessXml: vi.fn(),
  publishProcess: vi.fn(),
}))

vi.mock('@/shared/config/buildConfig', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/shared/config/buildConfig')>()
  return { ...actual, isOperateMockMode: () => false }
})

function wrapper({ children }: PropsWithChildren) {
  return (
    <MemoryRouter>
      <App>{children}</App>
    </MemoryRouter>
  )
}

describe('process duplication identity', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(listProcesses).mockResolvedValue(listMockProcesses())
  })

  it.each([
    ['en', 'Order', 'Order (copy)'],
    ['zh', '订单', '订单（副本）'],
    ['en', 'a'.repeat(256), `${'a'.repeat(249)} (copy)`],
    ['zh', '单'.repeat(256), `${'单'.repeat(252)}（副本）`],
    ['en', '😀'.repeat(256), `${'😀'.repeat(249)} (copy)`],
    ['zh', '😀'.repeat(256), `${'😀'.repeat(252)}（副本）`],
  ])(
    'copies a legal %s name without exceeding the server identity limits',
    async (locale, name, expectedName) => {
      await i18n.changeLanguage(locale)
      const code = `process.${'a'.repeat(120)}`
      const { result } = renderHook(() => useProcessManagementData(i18n.t.bind(i18n), vi.fn()), {
        wrapper,
      })
      await act(async () => result.current.handleDuplicate(code, name))

      expect(duplicateProcess).toHaveBeenCalledOnce()
      const [sourceCode, newCode, newName] = vi.mocked(duplicateProcess).mock.calls[0]
      expect(sourceCode).toBe(code)
      expect(newCode).not.toBe(code)
      expect(newCode).toHaveLength(128)
      expect(newCode).toMatch(/^process\.a+_copy_[A-Za-z0-9_-]{21}$/)
      expect(newName).toBe(expectedName)
      expect([...newName].length).toBeLessThanOrEqual(256)
    }
  )

  it('generates distinct codes for successive copies at the same clock time', async () => {
    vi.spyOn(Date, 'now').mockReturnValue(1_800_000_000_000)
    try {
      const { result } = renderHook(() => useProcessManagementData(i18n.t.bind(i18n), vi.fn()), {
        wrapper,
      })
      await act(async () => result.current.handleDuplicate('order', 'Order'))
      await act(async () => result.current.handleDuplicate('order', 'Order'))

      const calls = vi.mocked(duplicateProcess).mock.calls
      expect(calls).toHaveLength(2)
      expect(calls[0][1]).toMatch(/^order_copy_[A-Za-z0-9_-]{21}$/)
      expect(calls[1][1]).toMatch(/^order_copy_[A-Za-z0-9_-]{21}$/)
      expect(calls[0][1]).not.toBe(calls[1][1])
    } finally {
      vi.restoreAllMocks()
    }
  })

  it('surfaces a server conflict without retrying or reporting a successful copy', async () => {
    await i18n.changeLanguage('en')
    vi.mocked(duplicateProcess).mockRejectedValue({
      isAxiosError: true,
      response: { status: 409, data: { detail: 'Process code already exists' } },
    })
    const { result } = renderHook(() => useProcessManagementData(i18n.t.bind(i18n), vi.fn()), {
      wrapper,
    })
    await waitFor(() => expect(result.current.loading).toBe(false))
    const reads = vi.mocked(listProcesses).mock.calls.length
    await act(async () => result.current.handleDuplicate('order', 'Order'))

    expect(duplicateProcess).toHaveBeenCalledOnce()
    expect(listProcesses).toHaveBeenCalledTimes(reads)
    expect(screen.getByText(i18n.t('process.duplicateError'))).toBeInTheDocument()
    expect(screen.queryByText(i18n.t('process.duplicateSuccess'))).not.toBeInTheDocument()
  })

  it.each(['TBBPM', 'BPMN'] as const)(
    'creates distinct %s process codes in separate mounted pages at the same clock time',
    async (type) => {
      vi.spyOn(Date, 'now').mockReturnValue(1_800_000_000_000)
      vi.spyOn(identifiers, 'createUniqueId')
        .mockReturnValueOnce('a'.repeat(21))
        .mockReturnValueOnce('b'.repeat(21))
      try {
        const first = renderHook(() => useProcessManagementData(i18n.t.bind(i18n), vi.fn()), {
          wrapper,
        })
        const second = renderHook(() => useProcessManagementData(i18n.t.bind(i18n), vi.fn()), {
          wrapper,
        })
        await act(async () => first.result.current.handleCreateProcess(type))
        await act(async () => second.result.current.handleCreateProcess(type))

        const calls = vi.mocked(createProcess).mock.calls
        expect(calls).toHaveLength(2)
        expect(calls.map(([request]) => request.code)).toEqual([
          `process-${'a'.repeat(21)}`,
          `process-${'b'.repeat(21)}`,
        ])
        for (const [request] of calls) {
          if (!request.xml) throw new Error('Expected generated process XML')
          const document = new DOMParser().parseFromString(request.xml, 'application/xml')
          const code =
            type === 'TBBPM'
              ? document.documentElement.getAttribute('code')
              : document
                  .getElementsByTagNameNS(
                    'http://www.omg.org/spec/BPMN/20100524/MODEL',
                    'process'
                  )[0]
                  .getAttribute('id')
          expect(code).toBe(request.code)
        }
      } finally {
        vi.restoreAllMocks()
      }
    }
  )
})
