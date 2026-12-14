import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { ConfigProvider } from 'antd'
import type { MessageInstance } from 'antd/es/message/interface'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { listLogs, purgeLogs } from '@/operate/api/logs'
import { mockLogs } from '@/operate/api/mockLogData'
import Logs from '@/operate/pages/Logs'
import i18n from '@/shared/i18n'

vi.mock('@/operate/api/logs', () => ({
  exportLogs: vi.fn(),
  getLogById: vi.fn(),
  listLogs: vi.fn(),
  purgeLogs: vi.fn(),
}))

const message = { error: vi.fn(), success: vi.fn() } as unknown as MessageInstance

vi.mock('antd', async (importOriginal) => {
  const actual = await importOriginal<typeof import('antd')>()
  return {
    ...actual,
    App: {
      ...actual.App,
      useApp: () => ({ message }),
    },
  }
})

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((resolvePromise) => {
    resolve = resolvePromise
  })
  return { promise, resolve }
}

function renderLogs(initialEntry = '/') {
  return render(
    <ConfigProvider theme={{ token: { motion: false } }}>
      <MemoryRouter initialEntries={[initialEntry]}>
        <Logs />
      </MemoryRouter>
    </ConfigProvider>
  )
}

describe('Logs purge dialog', () => {
  beforeEach(async () => {
    vi.clearAllMocks()
    await i18n.changeLanguage('zh')
    vi.mocked(listLogs).mockResolvedValue({ data: [], total: 0, page: 1, pageSize: 20 })
  })

  it('keeps fixed twenty-row requests when more than fifty logs exist', async () => {
    vi.mocked(listLogs).mockImplementation(async (params) => {
      const page = params?.page ?? 1
      return {
        data: Array.from({ length: 20 }, (_, index) => ({
          ...mockLogs[0],
          id: `page-${page}-log-${index}`,
          processCode: `page-${page}-flow-${index}`,
        })),
        total: 60,
        page,
        pageSize: 20,
      }
    })
    const { container } = renderLogs()
    await screen.findByText('page-1-flow-0')

    expect(container.querySelector('.ant-pagination-options-size-changer')).toBeNull()
    fireEvent.click(within(screen.getByTitle('2')).getByRole('button'))
    await screen.findByText('page-2-flow-0')
    expect(listLogs).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2, pageSize: 20 }))
  })

  it('recovers the last valid page after purging the only row on the final page', async () => {
    const source = { ...mockLogs[0], id: 'removed-log', processCode: 'removed-flow' }
    const retained = Array.from({ length: 20 }, (_, index) => ({
      ...mockLogs[0],
      id: `retained-log-${index}`,
      processCode: `retained-flow-${index}`,
    }))
    let purged = false
    vi.mocked(listLogs).mockImplementation(async (params) => {
      const page = params?.page ?? 1
      return {
        data: page === 2 ? (purged ? [] : [source]) : retained,
        total: purged ? 20 : 21,
        page,
        pageSize: 20,
      }
    })
    vi.mocked(purgeLogs).mockImplementation(async () => {
      purged = true
      return { deletedCount: 1, hasMore: false, purgedAt: '2026-09-08T00:00:00Z' }
    })
    renderLogs('/?page=2&keyword=flow')
    await screen.findByText(source.processCode)

    fireEvent.click(screen.getByRole('button', { name: /清理日志/ }))
    fireEvent.click(screen.getByRole('button', { name: /确认清理/ }))

    await waitFor(() => expect(screen.queryByText(source.processCode)).not.toBeInTheDocument())
    await waitFor(() =>
      expect(listLogs).toHaveBeenLastCalledWith(
        expect.objectContaining({ page: 1, keyword: 'flow' })
      )
    )
    // The obsolete page can disappear before the recovered page has rendered.
    expect(await screen.findByText(retained[0].processCode)).toBeInTheDocument()
    expect(screen.getByTitle('1')).toHaveClass('ant-pagination-item-active')
  })

  it('cannot be dismissed while an irreversible purge is running', async () => {
    const request = deferred<{ deletedCount: number; hasMore: boolean; purgedAt: string }>()
    vi.mocked(purgeLogs).mockReturnValue(request.promise)
    const { container } = renderLogs()

    fireEvent.click(await screen.findByRole('button', { name: /清理日志/ }))
    fireEvent.click(screen.getByRole('button', { name: /确认清理/ }))
    await waitFor(() => expect(purgeLogs).toHaveBeenCalledOnce())

    expect(screen.getByRole('button', { name: /取\s*消/ })).toBeDisabled()
    expect(container.ownerDocument.querySelector('.ant-modal-close')).toBeNull()
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(screen.getByRole('dialog')).toBeInTheDocument()

    request.resolve({ deletedCount: 1, hasMore: false, purgedAt: '2026-09-08T00:00:00Z' })
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
  })

  it('keeps the dialog open when the purge fails', async () => {
    vi.mocked(purgeLogs).mockRejectedValue(new Error('unavailable'))
    renderLogs()

    fireEvent.click(await screen.findByRole('button', { name: /清理日志/ }))
    fireEvent.click(screen.getByRole('button', { name: /确认清理/ }))

    await waitFor(() => expect(message.error).toHaveBeenCalled())
    expect(screen.getByRole('dialog')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: /确认清理/ })).toBeEnabled()
  })
})
