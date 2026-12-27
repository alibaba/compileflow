import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { listDurableOutboxEvents } from '@/shared/api/durable'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import { DurableOutboxPanel } from '../DurableOutboxPanel'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/shared/api/durable', () => ({
  listDurableOutboxEvents: vi.fn(),
  resolveDurableOutbox: vi.fn(),
}))

beforeEach(() => {
  vi.mocked(listDurableOutboxEvents).mockReset()
})

describe('Outbox authority delivery decisions', () => {
  it.each([
    { eventType: 'WAIT_COMMITTED', status: 'PENDING', decisions: ['RETRY'] },
    { eventType: 'WAIT_COMMITTED', status: 'ABANDONED', decisions: [] },
    { eventType: 'RUN_CANCELLED', status: 'ABANDONED', decisions: ['RETRY', 'ABANDON'] },
  ])(
    '$eventType / $status offers only permitted decisions',
    async ({ eventType, status, decisions }) => {
      vi.mocked(listDurableOutboxEvents)
        .mockReset()
        .mockResolvedValue({
          items: [
            {
              runId: '5296dccf-5a13-4aef-929c-271f5dce4872',
              processCode: 'wait-review',
              eventId: '6a4f46ec-006d-470f-a659-7d89b05d3f49',
              eventType,
              status,
              revision: '3',
              attemptCount: 0,
              createdAt: '2026-11-10T00:00:00Z',
            },
          ],
          nextCursor: null,
        })
      render(
        <MemoryRouter>
          <DurableOutboxPanel operatorEnabled />
        </MemoryRouter>
      )
      await screen.findByText(eventType)
      const resolve = screen.queryByRole('button', { name: 'durable.resolve' })
      if (decisions.length === 0) {
        expect(resolve).not.toBeInTheDocument()
        return
      }
      fireEvent.click(resolve!)
      const dialog = await screen.findByRole('dialog')
      await waitFor(() =>
        expect(within(dialog).getByText('5296dccf-5a13-4aef-929c-271f5dce4872')).toBeVisible()
      )
      expect(within(dialog).getByText('6a4f46ec-006d-470f-a659-7d89b05d3f49')).toBeVisible()
      expect(within(dialog).getByText('3', { exact: true })).toBeVisible()
      expect(within(dialog).getByText(status, { exact: true })).toBeVisible()
      expect(
        within(dialog).getByText(
          eventType === 'WAIT_COMMITTED'
            ? 'durable.outboxWaitReview'
            : 'durable.outboxDeliveryReview'
        )
      ).toBeVisible()
      for (const decision of ['RETRY', 'ABANDON']) {
        const option = within(dialog).queryByRole('radio', {
          name: `durable.outboxDecision.${decision}`,
        })
        if (decisions.includes(decision)) {
          expect(option).toBeEnabled()
          expect(
            within(dialog).getByText(`durable.outboxDecision.${decision}`, { exact: true })
          ).toBeVisible()
          expect(option).not.toBeChecked()
        } else expect(option).not.toBeInTheDocument()
      }
    }
  )
})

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
