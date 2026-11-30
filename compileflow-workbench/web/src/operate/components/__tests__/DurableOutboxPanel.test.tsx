import { act, fireEvent, screen, waitFor } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'

import { listDurableOutboxEvents } from '@/shared/api/durable'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import { DurableOutboxPanel } from '../DurableOutboxPanel'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/shared/api/durable', () => ({
  listDurableOutboxEvents: vi.fn(),
  resolveDurableOutbox: vi.fn(),
}))

describe('Outbox query states', () => {
  it('distinguishes pending, successful empty, refresh and failure, and recovers on retry', async () => {
    let finish!: (value: Awaited<ReturnType<typeof listDurableOutboxEvents>>) => void
    vi.mocked(listDurableOutboxEvents).mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        })
    )
    render(
      <MemoryRouter>
        <DurableOutboxPanel operatorEnabled={false} />
      </MemoryRouter>
    )
    await waitFor(() => expect(listDurableOutboxEvents).toHaveBeenCalledOnce())
    expect(screen.queryByText('durable.noResults')).not.toBeInTheDocument()
    expect(document.querySelector('.ant-spin-spinning')).toBeInTheDocument()
    await act(async () => finish({ items: [], nextCursor: null }))
    expect(screen.getByText('durable.noResults')).toBeVisible()
    let fail!: (reason: Error) => void
    vi.mocked(listDurableOutboxEvents).mockImplementationOnce(
      () =>
        new Promise((_resolve, reject) => {
          fail = reject
        })
    )
    fireEvent.click(screen.getByRole('button', { name: 'durable.refresh' }))
    expect(screen.getByText('durable.refreshingList')).toBeInTheDocument()
    expect(screen.queryByText('durable.noResults')).not.toBeInTheDocument()
    await act(async () => fail(new Error('outbox unavailable')))
    expect(screen.getByText('outbox unavailable')).toBeVisible()
    expect(screen.queryByText('durable.noResults')).not.toBeInTheDocument()
    expect(document.querySelector('.ant-spin-spinning')).not.toBeInTheDocument()
    vi.mocked(listDurableOutboxEvents).mockResolvedValueOnce({ items: [], nextCursor: null })
    fireEvent.click(screen.getByRole('button', { name: 'durable.refresh' }))
    expect(await screen.findByText('durable.noResults')).toBeVisible()
    expect(screen.queryByText('outbox unavailable')).not.toBeInTheDocument()
  })
  it('does not let the disposed StrictMode request clear the current pending request', async () => {
    const pending: Array<(value: Awaited<ReturnType<typeof listDurableOutboxEvents>>) => void> = []
    vi.mocked(listDurableOutboxEvents)
      .mockReset()
      .mockImplementation(() => new Promise((resolve) => pending.push(resolve)))
    render(
      <MemoryRouter>
        <DurableOutboxPanel operatorEnabled={false} />
      </MemoryRouter>,
      { reactStrictMode: true }
    )
    await waitFor(() => expect(pending).toHaveLength(2))
    await act(async () => pending[0]({ items: [], nextCursor: null }))
    expect(document.querySelector('.ant-spin-spinning')).toBeInTheDocument()
    expect(screen.queryByText('durable.noResults')).not.toBeInTheDocument()
    await act(async () => pending[1]({ items: [], nextCursor: null }))
    expect(screen.getByText('durable.noResults')).toBeVisible()
    expect(document.querySelector('.ant-spin-spinning')).not.toBeInTheDocument()
  })
})
