import { act, fireEvent, screen, waitFor } from '@testing-library/react'
import { MemoryRouter, useLocation } from 'react-router-dom'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { listDurableRuns, startDurableRun } from '@/shared/api/durable'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import DurableRuns from '../DurableRuns'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/shared/api/durable', () => ({
  listDurableRuns: vi.fn(),
  startDurableRun: vi.fn(),
}))
vi.mock('@/shared/hooks/useExecutionCapabilities', () => ({
  useExecutionCapabilities: () => ({
    capabilities: {
      target: 'DURABLE',
      environment: 'PRODUCTION',
      admissionEnabled: true,
      previewEnabled: false,
      resultsEnabled: false,
      operatorEnabled: true,
      routeCompletion: 'AUTHORITY_VISIBLE',
    },
    error: null,
    refresh: vi.fn(),
  }),
}))
vi.mock('@/operate/components/DurableOutboxPanel', () => ({ DurableOutboxPanel: () => null }))
vi.mock('@/operate/components/DurableRunDetails', () => ({
  DurableRunDetails: ({ runId }: { runId: string }) => <div>Run: {runId}</div>,
}))

const runId = '5296dccf-5a13-4aef-929c-271f5dce4872'

function Location() {
  const location = useLocation()
  return <output aria-label="location">{location.search}</output>
}

function renderRuns() {
  render(
    <MemoryRouter initialEntries={['/operate/durable-runs?code=order&version=1.0']}>
      <DurableRuns />
      <Location />
    </MemoryRouter>
  )
}

describe('Durable Run JSON input', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(listDurableRuns).mockResolvedValue({ items: [], nextCursor: null })
    vi.spyOn(crypto, 'randomUUID').mockReturnValue(runId)
    vi.spyOn(window, 'scrollTo').mockImplementation(() => {})
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('submits the original JSON and retains the reserved identity after an ambiguous response', async () => {
    const paramsJson = '{"negativeZero":-0.0,"amount":1.00,"largeInteger":9007199254740993}'
    let reject!: (error: Error) => void
    vi.mocked(startDurableRun).mockImplementation(
      () =>
        new Promise((_resolve, rejected) => {
          reject = rejected
        })
    )
    renderRuns()
    await waitFor(() => expect(listDurableRuns).toHaveBeenCalledOnce())
    fireEvent.change(screen.getByLabelText('durable.params'), { target: { value: paramsJson } })
    const button = screen.getByRole('button', { name: 'durable.start' })
    fireEvent.click(button)
    fireEvent.click(button)

    await waitFor(() =>
      expect(startDurableRun).toHaveBeenCalledWith({
        runId,
        processCode: 'order',
        routing: { version: '1.0' },
        paramsJson,
      })
    )
    expect(startDurableRun).toHaveBeenCalledOnce()
    expect(crypto.randomUUID).toHaveBeenCalledOnce()
    await waitFor(() =>
      expect(screen.getByLabelText('location')).toHaveTextContent(`?runId=${runId}`)
    )
    expect(screen.getByRole('button', { name: 'durable.backToRuns' })).toBeDisabled()

    reject(new Error('response lost'))
    await screen.findByText('response lost · durable.ambiguous')
    expect(screen.getByLabelText('location')).toHaveTextContent(`?runId=${runId}`)
    expect(screen.getByText(`Run: ${runId}`)).toBeVisible()
    expect(startDurableRun).toHaveBeenCalledOnce()
  })

  it.each(['success', 'failure'] as const)(
    'reserves one Run for queued form submissions after an immediate %s, then permits a new intent',
    async (outcome) => {
      const nextRunId = '6296dccf-5a13-4aef-929c-271f5dce4872'
      vi.mocked(crypto.randomUUID).mockReturnValueOnce(runId).mockReturnValueOnce(nextRunId)
      vi.mocked(startDurableRun)
        .mockReset()
        .mockResolvedValue({
          runId,
          namespace: 'default',
          processCode: 'order',
          version: '1.0',
          status: 'RUNNABLE',
          control: { state: 'ACTIVE', revision: '0' },
          activeWork: {
            waits: 0,
            timers: 0,
            effects: 0,
            runningEffects: 0,
            unknownEffects: 0,
            reviewRequiredEffects: 0,
          },
          availableAt: '2026-11-13T00:00:00Z',
          createdAt: '2026-11-13T00:00:00Z',
          updatedAt: '2026-11-13T00:00:00Z',
        })
      if (outcome === 'failure') {
        vi.mocked(startDurableRun).mockRejectedValueOnce(new Error('response lost'))
      }
      renderRuns()
      const form = screen.getByRole('button', { name: 'durable.start' }).closest('form')!
      fireEvent.submit(form)
      fireEvent.submit(form)

      await screen.findByText(/^Run: /)
      expect(startDurableRun).toHaveBeenCalledOnce()
      expect(crypto.randomUUID).toHaveBeenCalledOnce()
      expect(screen.getByLabelText('location')).toHaveTextContent(`?runId=${runId}`)

      fireEvent.click(screen.getByRole('button', { name: 'durable.backToRuns' }))
      fireEvent.change(screen.getByLabelText('durable.code', { selector: 'input[id]' }), {
        target: { value: 'order' },
      })
      fireEvent.change(screen.getByLabelText('durable.target'), { target: { value: '1.0' } })
      fireEvent.click(screen.getByRole('button', { name: 'durable.start' }))

      await waitFor(() => expect(startDurableRun).toHaveBeenCalledTimes(2))
      expect(vi.mocked(startDurableRun).mock.calls[1][0].runId).toBe(nextRunId)
      expect(crypto.randomUUID).toHaveBeenCalledTimes(2)
      expect(await screen.findByText(`Run: ${nextRunId}`)).toBeVisible()
    }
  )

  it.each(['null', '[]', '1', '{"incomplete":'])(
    'rejects %s before reserving a Run ID',
    async (paramsJson) => {
      renderRuns()
      await waitFor(() => expect(listDurableRuns).toHaveBeenCalledOnce())
      fireEvent.change(screen.getByLabelText('durable.params'), { target: { value: paramsJson } })
      fireEvent.click(screen.getByRole('button', { name: 'durable.start' }))

      await waitFor(() => expect(document.querySelector('.ant-alert-error')).toBeInTheDocument())
      if (paramsJson !== '{"incomplete":') {
        expect(screen.getByText('durable.objectParams')).toBeVisible()
      }
      expect(crypto.randomUUID).not.toHaveBeenCalled()
      expect(startDurableRun).not.toHaveBeenCalled()
      expect(screen.getByLabelText('location')).toHaveTextContent('?code=order&version=1.0')
    }
  )
})

describe('Durable Run list loading ownership', () => {
  it('keeps a newer query pending when an older request resolves and shows empty only after success', async () => {
    const pending: Array<(value: Awaited<ReturnType<typeof listDurableRuns>>) => void> = []
    vi.mocked(listDurableRuns).mockImplementation(
      () => new Promise((resolve) => pending.push(resolve))
    )
    renderRuns()
    await waitFor(() => expect(pending).toHaveLength(1))
    expect(screen.queryByText('durable.noResults')).not.toBeInTheDocument()
    expect(document.querySelector('.ant-spin-spinning')).toBeInTheDocument()
    fireEvent.change(screen.getAllByRole('textbox', { name: 'durable.code' })[0], {
      target: { value: 'new-query' },
    })
    await waitFor(() => expect(pending).toHaveLength(2))
    await act(async () => pending[0]({ items: [], nextCursor: null }))
    expect(document.querySelector('.ant-spin-spinning')).toBeInTheDocument()
    expect(screen.queryByText('durable.noResults')).not.toBeInTheDocument()
    await act(async () => pending[1]({ items: [], nextCursor: null }))
    expect(screen.getByText('durable.noResults')).toBeVisible()
    expect(document.querySelector('.ant-spin-spinning')).not.toBeInTheDocument()
  })

  it('shows a failed request separately from an empty successful result and can retry', async () => {
    vi.mocked(listDurableRuns).mockRejectedValueOnce(new Error('list unavailable'))
    renderRuns()
    await screen.findByText('list unavailable')
    expect(screen.queryByText('durable.noResults')).not.toBeInTheDocument()
    vi.mocked(listDurableRuns).mockResolvedValueOnce({ items: [], nextCursor: null })
    fireEvent.click(screen.getByRole('button', { name: 'durable.refresh' }))
    expect(await screen.findByText('durable.noResults')).toBeVisible()
    expect(screen.queryByText('list unavailable')).not.toBeInTheDocument()
  })
})
