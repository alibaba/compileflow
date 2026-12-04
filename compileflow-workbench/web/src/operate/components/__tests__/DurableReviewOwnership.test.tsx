import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { Activity, type ReactNode } from 'react'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import * as api from '@/shared/api/durable'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import { DurableOutboxPanel } from '../DurableOutboxPanel'
import { DurableRunDetails } from '../DurableRunDetails'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/shared/api/durable', () => ({
  getDurableRun: vi.fn(),
  getDurableDefinition: vi.fn(),
  listDurableTimelineEvents: vi.fn(),
  listDurableActiveWork: vi.fn(),
  getDurableResult: vi.fn(),
  resolveDurableEffect: vi.fn(),
  controlDurableRun: vi.fn(),
  listDurableOutboxEvents: vi.fn(),
  resolveDurableOutbox: vi.fn(),
}))

const runId = '5296dccf-5a13-4aef-929c-271f5dce4872'
const createdAt = '2026-11-10T00:00:00Z'
const firstRevision = '9007199254740992'
const run: api.DurableRun = {
  runId,
  namespace: 'default',
  processCode: 'order',
  status: 'WAITING',
  control: { state: 'ACTIVE', revision: '2' },
  activeWork: {
    waits: 0,
    timers: 0,
    effects: 1,
    runningEffects: 0,
    unknownEffects: 1,
    reviewRequiredEffects: 1,
  },
  availableAt: createdAt,
  createdAt,
  updatedAt: createdAt,
}

function effect(effectId: string, reviewRevision: string): api.DurableWork {
  return {
    kind: 'EFFECT',
    effect: {
      effectId,
      elementId: 'charge',
      frontierId: 'root',
      occurrenceSequence: '1',
      status: 'UNKNOWN',
      unknownSince: createdAt,
      reviewRevision,
      reviewRequiredAt: createdAt,
      reviewReason: 'UNKNOWN',
    },
  }
}

function outbox(eventId: string, revision: string): api.DurableOutbox {
  return {
    runId,
    processCode: 'order',
    eventId,
    eventType: eventId,
    status: 'PENDING',
    revision,
    attemptCount: 1,
    createdAt,
  }
}

function renderReview(children: ReactNode) {
  const page = (mode: 'visible' | 'hidden') => <Activity mode={mode}>{children}</Activity>
  const view = render(page('visible'))
  return async () => {
    view.rerender(page('hidden'))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    view.rerender(page('visible'))
    return screen.findByRole('dialog')
  }
}

async function chooseDecision(dialog: HTMLElement, decision: string) {
  await userEvent.click(within(dialog).getByRole('combobox'))
  fireEvent.click(
    await screen.findByText(decision, { selector: '.ant-select-item-option-content' })
  )
}

async function cancelReview(dialog: HTMLElement) {
  fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }))
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
}

beforeEach(() => {
  vi.resetAllMocks()
  vi.mocked(api.getDurableRun).mockResolvedValue(run)
  vi.mocked(api.getDurableDefinition).mockResolvedValue({
    runId,
    namespace: 'default',
    processCode: 'order',
    version: null,
    modelType: 'TBBPM',
    definitionDigest: 'definition-digest',
    xml: '<bpm code="order"/>',
  })
  vi.mocked(api.listDurableTimelineEvents).mockResolvedValue({
    runId,
    items: [],
    snapshotSequence: '1',
    nextCursor: null,
  })
})

describe('Run control intent ownership', () => {
  const capabilities = {
    target: 'DURABLE',
    environment: 'PRODUCTION',
    admissionEnabled: true,
    previewEnabled: false,
    resultsEnabled: false,
    operatorEnabled: true,
    routeCompletion: 'AUTHORITY_VISIBLE',
  } as const

  function deferredRun() {
    let resolve!: (value: api.DurableRun) => void
    const promise = new Promise<api.DurableRun>((accept) => {
      resolve = accept
    })
    return { promise, resolve }
  }

  it('does not rebind a pending pause confirmation to a newer control revision', async () => {
    const refresh = deferredRun()
    const updated = { ...run, control: { ...run.control, revision: '9007199254740993' } }
    vi.mocked(api.getDurableRun)
      .mockResolvedValueOnce(run)
      .mockReturnValueOnce(refresh.promise)
      .mockResolvedValue(updated)
    vi.mocked(api.listDurableActiveWork).mockResolvedValue({ items: [], nextCursor: null })
    vi.mocked(api.controlDurableRun).mockResolvedValue(updated)
    render(<DurableRunDetails runId={runId} capabilities={capabilities} />)
    const pause = await screen.findByRole('button', { name: 'durable.pause' })

    fireEvent.click(screen.getByRole('button', { name: 'durable.refresh' }))
    fireEvent.click(pause)
    const dialog = await screen.findByRole('dialog')
    await act(async () => {
      refresh.resolve(updated)
    })
    await screen.findByText('ACTIVE · 9007199254740993')
    fireEvent.change(within(dialog).getByLabelText('durable.reason'), {
      target: { value: 'Original pause intent' },
    })
    await act(async () => {
      fireEvent.click(within(dialog).getByRole('button', { name: 'OK' }))
    })

    expect(api.controlDurableRun).not.toHaveBeenCalled()
    expect(await screen.findByText('durable.operationViewChanged')).toBeVisible()
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
  })

  it('retains the receipt of an admitted control mutation across a read refresh', async () => {
    const command = deferredRun()
    const updated: api.DurableRun = { ...run, control: { state: 'PAUSED', revision: '3' } }
    vi.mocked(api.listDurableActiveWork).mockResolvedValue({ items: [], nextCursor: null })
    vi.mocked(api.controlDurableRun).mockReturnValue(command.promise)
    render(<DurableRunDetails runId={runId} capabilities={capabilities} />)
    fireEvent.click(await screen.findByRole('button', { name: 'durable.pause' }))
    const dialog = await screen.findByRole('dialog')
    fireEvent.change(within(dialog).getByLabelText('durable.reason'), {
      target: { value: 'Operator pause' },
    })
    fireEvent.click(within(dialog).getByRole('button', { name: 'OK' }))
    await waitFor(() =>
      expect(api.controlDurableRun).toHaveBeenCalledWith(runId, 'pause', '2', 'Operator pause')
    )

    vi.mocked(api.getDurableRun).mockResolvedValue(updated)
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'durable.refresh' }))
    })
    await screen.findByText('PAUSED · 3')
    await act(async () => {
      command.resolve(updated)
    })

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(api.getDurableRun).toHaveBeenCalledTimes(3)
    expect(api.controlDurableRun).toHaveBeenCalledTimes(1)
  })
})

describe('Effect review form ownership', () => {
  it.each([
    { nextId: 'effect-b', nextRevision: '9007199254740993' },
    { nextId: 'effect-a', nextRevision: '9007199254740994' },
  ])(
    'clears the previous review before opening $nextId at revision $nextRevision',
    async ({ nextId, nextRevision }) => {
      vi.mocked(api.listDurableActiveWork).mockResolvedValue({
        items: [effect('effect-a', firstRevision)],
        nextCursor: null,
      })
      vi.mocked(api.resolveDurableEffect).mockRejectedValue(new Error('Effect review conflict'))
      const replayEffects = renderReview(
        <DurableRunDetails
          runId={runId}
          capabilities={{
            target: 'DURABLE',
            environment: 'PRODUCTION',
            admissionEnabled: true,
            previewEnabled: false,
            resultsEnabled: false,
            operatorEnabled: true,
            routeCompletion: 'AUTHORITY_VISIBLE',
          }}
        />
      )
      const first = await screen.findByRole('row', { name: /effect-a/ })
      fireEvent.click(within(first).getByRole('button', { name: 'durable.resolve' }))
      let dialog = await screen.findByRole('dialog')
      await chooseDecision(dialog, 'CONFIRM_SUCCEEDED')
      fireEvent.change(within(dialog).getByLabelText('durable.confirmedResult'), {
        target: { value: '{"receipt":"first"}' },
      })
      fireEvent.change(within(dialog).getByLabelText('durable.reason'), {
        target: { value: 'Evidence for the first review' },
      })
      await cancelReview(dialog)

      vi.mocked(api.listDurableActiveWork).mockResolvedValue({
        items: [effect(nextId, nextRevision)],
        nextCursor: null,
      })
      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'durable.refresh' }))
      })
      const next = await screen.findByRole('row', { name: new RegExp(nextId) })
      fireEvent.click(within(next).getByRole('button', { name: 'durable.resolve' }))
      dialog = await screen.findByRole('dialog')
      await waitFor(() => expect(within(dialog).getByText(nextRevision)).toBeVisible())
      expect(within(dialog).getByLabelText('durable.reason')).toHaveValue('')
      expect(within(dialog).getByLabelText('durable.confirmedResult')).toHaveValue('')
      expect(within(dialog).queryByTitle('CONFIRM_SUCCEEDED')).not.toBeInTheDocument()
      await act(async () => {
        fireEvent.click(within(dialog).getByRole('button', { name: 'OK' }))
      })
      expect(api.resolveDurableEffect).not.toHaveBeenCalled()

      const resultJson = '{"receipt":"current"}'
      await chooseDecision(dialog, 'CONFIRM_SUCCEEDED')
      fireEvent.change(within(dialog).getByLabelText('durable.confirmedResult'), {
        target: { value: resultJson },
      })
      fireEvent.change(within(dialog).getByLabelText('durable.reason'), {
        target: { value: 'Evidence for this review' },
      })
      fireEvent.click(within(dialog).getByRole('button', { name: 'OK' }))

      expect(await screen.findByText('Effect review conflict')).toBeVisible()
      expect(api.resolveDurableEffect).toHaveBeenCalledOnce()
      expect(api.resolveDurableEffect).toHaveBeenCalledWith(runId, nextId, {
        expectedReviewRevision: nextRevision,
        decision: 'CONFIRM_SUCCEEDED',
        reason: 'Evidence for this review',
        resultJson,
      })
      dialog = await replayEffects()
      expect(within(dialog).getByLabelText('durable.reason')).toHaveValue(
        'Evidence for this review'
      )
      expect(within(dialog).getByLabelText('durable.confirmedResult')).toHaveValue(resultJson)
      await waitFor(() => expect(within(dialog).getByTitle('CONFIRM_SUCCEEDED')).toBeVisible())
    }
  )
})

describe('Outbox review form ownership', () => {
  it.each([
    { nextId: 'event-b', nextRevision: '9007199254740993' },
    { nextId: 'event-a', nextRevision: '9007199254740994' },
  ])(
    'clears the previous review before opening $nextId at revision $nextRevision',
    async ({ nextId, nextRevision }) => {
      vi.mocked(api.listDurableOutboxEvents).mockResolvedValue({
        items: [outbox('event-a', firstRevision)],
        nextCursor: null,
      })
      vi.mocked(api.resolveDurableOutbox).mockRejectedValue(new Error('Outbox review conflict'))
      const replayEffects = renderReview(
        <MemoryRouter>
          <DurableOutboxPanel operatorEnabled />
        </MemoryRouter>
      )
      const first = await screen.findByRole('row', { name: /event-a/ })
      fireEvent.click(within(first).getByRole('button', { name: 'durable.resolve' }))
      let dialog = await screen.findByRole('dialog')
      await chooseDecision(dialog, 'ABANDON')
      fireEvent.change(within(dialog).getByLabelText('durable.reason'), {
        target: { value: 'Evidence for the first event' },
      })
      await cancelReview(dialog)

      vi.mocked(api.listDurableOutboxEvents).mockResolvedValue({
        items: [outbox(nextId, nextRevision)],
        nextCursor: null,
      })
      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'durable.refresh' }))
      })
      const next = await screen.findByRole('row', { name: new RegExp(nextId) })
      fireEvent.click(within(next).getByRole('button', { name: 'durable.resolve' }))
      dialog = await screen.findByRole('dialog')
      expect(within(dialog).getByLabelText('durable.reason')).toHaveValue('')
      expect(within(dialog).queryByTitle('ABANDON')).not.toBeInTheDocument()
      await act(async () => {
        fireEvent.click(within(dialog).getByRole('button', { name: 'OK' }))
      })
      expect(api.resolveDurableOutbox).not.toHaveBeenCalled()

      await chooseDecision(dialog, 'RETRY')
      fireEvent.change(within(dialog).getByLabelText('durable.reason'), {
        target: { value: 'Evidence for this event' },
      })
      fireEvent.click(within(dialog).getByRole('button', { name: 'OK' }))

      expect(await screen.findByText('Outbox review conflict')).toBeVisible()
      expect(api.resolveDurableOutbox).toHaveBeenCalledOnce()
      expect(api.resolveDurableOutbox).toHaveBeenCalledWith(runId, nextId, {
        expectedRevision: nextRevision,
        decision: 'RETRY',
        reason: 'Evidence for this event',
      })
      dialog = await replayEffects()
      expect(within(dialog).getByLabelText('durable.reason')).toHaveValue('Evidence for this event')
      await waitFor(() => expect(within(dialog).getByTitle('RETRY')).toBeVisible())
    }
  )
})
