import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { beforeEach, expect, it, vi } from 'vitest'

import * as api from '@/shared/api/durable'
import * as buildConfig from '@/shared/config/buildConfig'
import { renderWithAntd as render } from '@/test/renderWithAntd'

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
}))

beforeEach(() => {
  vi.clearAllMocks()
})

it('displays the original result JSON without rounding numeric output', async () => {
  const id = '5296dccf-5a13-4aef-929c-271f5dce4872'
  const json = `{"runId":"${id}","outcome":"SUCCEEDED","output":{"large":9007199254740993,"amount":1.00}}`
  vi.mocked(api.getDurableRun).mockRejectedValue(new Error('Run unavailable'))
  vi.mocked(api.getDurableDefinition).mockRejectedValue(new Error('Source unavailable'))
  vi.mocked(api.listDurableTimelineEvents).mockResolvedValue({
    runId: id,
    items: [],
    snapshotSequence: '1',
    nextCursor: null,
  })
  vi.mocked(api.listDurableActiveWork).mockResolvedValue({ items: [], nextCursor: null })
  vi.mocked(api.getDurableResult).mockResolvedValue({ outcome: 'SUCCEEDED', json })
  render(
    <DurableRunDetails
      runId={id}
      capabilities={{
        target: 'DURABLE',
        environment: 'PRODUCTION',
        admissionEnabled: true,
        previewEnabled: false,
        resultsEnabled: true,
        operatorEnabled: false,
        routeCompletion: 'AUTHORITY_VISIBLE',
      }}
    />
  )

  await screen.findByText(/Run unavailable/)
  fireEvent.click(screen.getByRole('button', { name: 'durable.readResult' }))
  fireEvent.click(await screen.findByText('durable.result · SUCCEEDED'))

  expect(await screen.findByText(json, { selector: 'pre' })).toBeVisible()
})

it.each([
  { decision: 'CONFIRM_NOT_EXECUTED_RETRY', resultJson: '{}' },
  { decision: 'FAIL_RUN', resultJson: '{}' },
  {
    decision: 'CONFIRM_SUCCEEDED',
    resultJson: '{"negativeZero":-0.0,"amount":1.00,"largeInteger":9007199254740993}',
  },
])(
  'sends the exact Effect identity, review revision and raw result for $decision',
  async ({ decision, resultJson }) => {
    const id = '5296dccf-5a13-4aef-929c-271f5dce4872'
    const run: api.DurableRun = {
      runId: id,
      namespace: 'default',
      processCode: 'order',
      status: 'WAITING',
      control: { state: 'ACTIVE', revision: '2' },
      activeWork: {
        waits: 0,
        timers: 0,
        effects: 2,
        runningEffects: 0,
        unknownEffects: 2,
        reviewRequiredEffects: 2,
      },
      availableAt: '2026-10-14T00:00:00Z',
      createdAt: '2026-10-14T00:00:00Z',
      updatedAt: '2026-10-14T00:00:00Z',
    }
    vi.mocked(api.getDurableRun).mockResolvedValue(run)
    vi.mocked(api.getDurableDefinition).mockRejectedValue(new Error('No source access'))
    vi.mocked(api.listDurableTimelineEvents).mockResolvedValue({
      runId: id,
      items: [],
      snapshotSequence: '1',
      nextCursor: null,
    })
    vi.mocked(api.listDurableActiveWork).mockResolvedValue({
      items: ['effect-first', 'effect-second'].map((effectId, index) => ({
        kind: 'EFFECT',
        effect: {
          effectId,
          elementId: 'charge',
          frontierId: `i${index}:root`,
          occurrenceSequence: String(index + 1),
          status: index === 0 ? 'PENDING' : 'UNKNOWN',
          dispatchAttempts: 1,
          reconcileAttempts: 0,
          ...(index === 0 ? {} : { unknownSince: '2026-10-13T20:30:00Z' }),
          reviewRevision: (9007199254740992n + BigInt(index)).toString(),
          reviewRequiredAt: '2026-10-14T00:00:00Z',
          reviewReason: 'UNKNOWN',
        },
      })),
      nextCursor: null,
    })
    vi.mocked(api.resolveDurableEffect).mockResolvedValue(run)
    render(
      <DurableRunDetails
        runId={id}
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
    const second = await screen.findByText('effect-second')
    expect(screen.getByText('effect-first')).toBeVisible()
    expect(screen.getByText('i1:root · #2')).toBeVisible()
    expect(screen.getByText('2026-10-13T20:30:00Z')).toBeVisible()
    const row = second.closest('tr')!
    fireEvent.click(within(row).getByRole('button', { name: 'durable.resolve' }))
    const dialog = await screen.findByRole('dialog')
    await waitFor(() => expect(within(dialog).getByText(id)).toBeVisible())
    expect(within(dialog).getByText('effect-second')).toBeVisible()
    expect(within(dialog).queryByText('effect-first')).not.toBeInTheDocument()
    expect(within(dialog).getByText('9007199254740993')).toBeVisible()
    expect(within(dialog).queryByLabelText('durable.confirmedResult')).not.toBeInTheDocument()
    await userEvent.click(within(dialog).getByRole('combobox'))
    fireEvent.click(
      await screen.findByText(`durable.decision.${decision}`, {
        selector: '.ant-select-item-option-content',
      })
    )
    fireEvent.change(within(dialog).getByLabelText('durable.reason'), {
      target: { value: 'Checked external ledger' },
    })
    if (decision === 'CONFIRM_SUCCEEDED') {
      fireEvent.change(await within(dialog).findByLabelText('durable.confirmedResult'), {
        target: { value: resultJson },
      })
    } else {
      expect(within(dialog).queryByLabelText('durable.confirmedResult')).not.toBeInTheDocument()
    }
    fireEvent.click(within(dialog).getByRole('button', { name: 'OK' }))
    await waitFor(() =>
      expect(api.resolveDurableEffect).toHaveBeenCalledWith(id, 'effect-second', {
        expectedReviewRevision: '9007199254740993',
        decision,
        reason: 'Checked external ledger',
        resultJson,
      })
    )
    expect(api.controlDurableRun).not.toHaveBeenCalled()
    expect(api.getDurableResult).not.toHaveBeenCalled()
  }
)

it.each([2, 0])(
  'shows the original seal separately from %i currently uncertain outcomes',
  async (unknownEffects) => {
    const id = '5296dccf-5a13-4aef-929c-271f5dce4872'
    const deadline = '2026-10-14T00:00:30Z'
    vi.mocked(api.getDurableRun).mockResolvedValue({
      runId: id,
      namespace: 'default',
      processCode: 'order',
      status: 'CANCELLED',
      control: { state: 'ACTIVE', revision: '2' },
      activeWork: {
        waits: 0,
        timers: 0,
        effects: unknownEffects,
        runningEffects: 0,
        unknownEffects,
        reviewRequiredEffects: unknownEffects,
      },
      availableAt: '2026-10-14T00:00:00Z',
      createdAt: '2026-10-14T00:00:00Z',
      updatedAt: deadline,
      completedAt: deadline,
      termination: {
        kind: 'CANCELLED',
        requestedAt: '2026-10-14T00:00:00Z',
        failureCode: null,
        failureMessage: null,
        intentId: '9c5e0324-e6d5-4e93-b7d4-bf3dc3122d3e',
        origin: 'APPLICATION_CANCEL',
        policy: {
          mode: 'BOUNDED_DRAIN',
          drainDuration: 'PT30S',
          authorizationRef: 'internal-policy-v1',
        },
        drainDeadline: deadline,
        unresolvedAtSeal: [
          '7ef90ade-eaae-49ea-a8f7-4326f9cb47f1',
          '3e17dd1b-c168-4b4d-8975-3e476ea9f627',
        ],
      },
    })
    vi.mocked(api.getDurableDefinition).mockRejectedValue(new Error('No source access'))
    vi.mocked(api.listDurableTimelineEvents).mockResolvedValue({
      runId: id,
      items: [],
      snapshotSequence: '1',
      nextCursor: null,
    })
    vi.mocked(api.listDurableActiveWork).mockResolvedValue({ items: [], nextCursor: null })
    render(
      <DurableRunDetails
        runId={id}
        capabilities={{
          target: 'DURABLE',
          environment: 'PRODUCTION',
          admissionEnabled: true,
          previewEnabled: false,
          resultsEnabled: true,
          operatorEnabled: true,
          routeCompletion: 'AUTHORITY_VISIBLE',
        }}
      />
    )

    expect(await screen.findByText('durable.boundedDrain')).toBeVisible()
    expect(screen.getByText(deadline)).toBeVisible()
    const pendingRow = screen.getByText('durable.unresolvedAtSeal').closest('tr')!
    expect(within(pendingRow).getByText('2')).toBeVisible()
    expect(screen.getByText('durable.sealHistory')).toBeVisible()
    if (unknownEffects > 0) {
      expect(screen.getByText('durable.sealedUncertain')).toBeVisible()
      expect(screen.getByText('durable.sealedUncertainExplanation')).toBeVisible()
    } else {
      expect(screen.queryByText('durable.sealedUncertain')).not.toBeInTheDocument()
    }
    expect(screen.queryByText('internal-policy-v1')).not.toBeInTheDocument()
    expect(screen.queryByText('durable.draining')).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'durable.resume' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'durable.cancel' })).not.toBeInTheDocument()
  }
)

const readRunId = '5296dccf-5a13-4aef-929c-271f5dce4872'
const readCapabilities = {
  target: 'DURABLE',
  environment: 'PRODUCTION',
  admissionEnabled: true,
  previewEnabled: false,
  resultsEnabled: false,
  operatorEnabled: false,
  routeCompletion: 'AUTHORITY_VISIBLE',
} as const

function prepareReadDetails(overrides: Partial<api.DurableRun> = {}) {
  vi.mocked(api.getDurableRun).mockResolvedValue({
    runId: readRunId,
    namespace: 'default',
    processCode: 'order',
    status: 'WAITING',
    control: { state: 'ACTIVE', revision: '2' },
    activeWork: {
      waits: 1,
      timers: 0,
      effects: 0,
      runningEffects: 0,
      unknownEffects: 0,
      reviewRequiredEffects: 0,
    },
    availableAt: '2026-11-15T00:00:00Z',
    createdAt: '2026-11-15T00:00:00Z',
    updatedAt: '2026-11-15T00:00:00Z',
    ...overrides,
  })
  vi.mocked(api.getDurableDefinition).mockRejectedValue(new Error('No source access'))
  vi.mocked(api.listDurableTimelineEvents).mockResolvedValue({
    runId: readRunId,
    items: [],
    snapshotSequence: '1',
    nextCursor: null,
  })
  vi.mocked(api.listDurableActiveWork).mockResolvedValue({ items: [], nextCursor: null })
}

it('shows the sandbox summary and expanded result before the event history', async ({
  onTestFinished,
}) => {
  const mode = vi.spyOn(buildConfig, 'isStandaloneMode').mockReturnValue(true)
  onTestFinished(() => {
    mode.mockRestore()
  })
  prepareReadDetails({
    status: 'SUCCEEDED',
    activeWork: {
      waits: 0,
      timers: 0,
      effects: 0,
      runningEffects: 0,
      unknownEffects: 0,
      reviewRequiredEffects: 0,
    },
  })
  const json = '{"output":{"approved":true}}'
  vi.mocked(api.getDurableResult).mockResolvedValue({ outcome: 'SUCCEEDED', json })
  render(
    <DurableRunDetails
      runId={readRunId}
      capabilities={{ ...readCapabilities, resultsEnabled: true }}
    />
  )

  const summary = await screen.findByText('0 Wait / 0 Timer / 0 Effect')
  fireEvent.click(screen.getByRole('button', { name: 'durable.readResult' }))
  const result = await screen.findByText(json, { selector: 'pre' })
  expect(result).toBeVisible()
  expect(screen.getByRole('region', { name: 'Simulated run' })).toAppearBefore(summary)
  expect(summary).toAppearBefore(result)
  expect(result).toAppearBefore(screen.getByRole('region', { name: 'durable.timeline' }))
  expect(screen.queryByRole('region', { name: 'durable.active' })).not.toBeInTheDocument()
})

it.each([
  ['TURN_EXECUTION_FAULT', 'durable.retryTurnFault', 'ACTIVE'],
  ['CONTINUATION_INVALID', 'durable.retryContinuationInvalid', 'PAUSED'],
  ['OCCURRENCE_RESULT_INVALID', 'durable.retryOccurrenceResultInvalid', 'PAUSED'],
  ['PUBLICATION_SEAL_UNSUPPORTED', 'durable.retryPublicationSealUnsupported', 'PAUSE_REQUESTED'],
  ['PUBLICATION_CLOSED', 'durable.retryPublicationClosed', 'PAUSED'],
] as const)(
  'shows the %s diagnostic without an error message or operator access',
  async (code, reason, state) => {
    prepareReadDetails({
      status: 'RUNNABLE',
      control: { state, revision: '3' },
      retry: { code, consecutiveTurnFaults: 3, observedAt: '2026-11-15T00:01:00Z' },
    })
    render(<DurableRunDetails runId={readRunId} capabilities={readCapabilities} />)

    const diagnostic = await screen.findByRole('region', { name: 'durable.retryDiagnostic' })
    expect(within(diagnostic).getByText(reason)).toBeVisible()
    expect(within(diagnostic).getByText(code)).toBeVisible()
    expect(within(diagnostic).getByText('3')).toBeVisible()
    expect(within(diagnostic).getByText('2026-11-15T00:01:00Z')).toBeVisible()
    expect(screen.queryByRole('button', { name: 'durable.resume' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'durable.pause' })).not.toBeInTheDocument()
    expect(api.controlDurableRun).not.toHaveBeenCalled()
  }
)

it('preserves an unknown retry code and valid diagnostic fields for newer servers', async () => {
  prepareReadDetails({
    retry: {
      code: 'FUTURE_RETRY_CODE',
      consecutiveTurnFaults: 7,
      observedAt: '2026-11-15T00:02:00+00:00',
      futureField: { detail: 'not a display value' },
    },
  })
  render(<DurableRunDetails runId={readRunId} capabilities={readCapabilities} />)

  const diagnostic = await screen.findByRole('region', { name: 'durable.retryDiagnostic' })
  expect(within(diagnostic).getByText('durable.retryUnknown')).toBeVisible()
  expect(within(diagnostic).getByText('FUTURE_RETRY_CODE')).toBeVisible()
  expect(within(diagnostic).getByText('7')).toBeVisible()
  expect(within(diagnostic).getByText('2026-11-15T00:02:00+00:00')).toBeVisible()
  expect(screen.queryByText('not a display value')).not.toBeInTheDocument()
})

it.each([
  {},
  { code: { unexpected: true }, consecutiveTurnFaults: '3', observedAt: 42 },
  { code: ' ', consecutiveTurnFaults: -1, observedAt: ' ' },
])('safely displays incomplete retry diagnostics: %j', async (retry) => {
  prepareReadDetails({ retry })
  render(<DurableRunDetails runId={readRunId} capabilities={readCapabilities} />)

  const diagnostic = await screen.findByRole('region', { name: 'durable.retryDiagnostic' })
  expect(within(diagnostic).getByText('durable.retryUnknown')).toBeVisible()
  expect(within(diagnostic).getAllByText('durable.retryUnavailable')).toHaveLength(3)
})

it('keeps resume available to operators when a publication diagnostic is present', async () => {
  prepareReadDetails({
    status: 'RUNNABLE',
    control: { state: 'PAUSED', revision: '3' },
    retry: {
      code: 'PUBLICATION_CLOSED',
      consecutiveTurnFaults: 1,
      observedAt: '2026-11-15T00:01:00Z',
    },
  })
  render(
    <DurableRunDetails
      runId={readRunId}
      capabilities={{ ...readCapabilities, operatorEnabled: true }}
    />
  )

  expect(await screen.findByRole('region', { name: 'durable.retryDiagnostic' })).toBeVisible()
  expect(screen.getByRole('button', { name: 'durable.resume' })).toBeEnabled()
  expect(api.controlDurableRun).not.toHaveBeenCalled()
})

it('omits retry diagnostics when the run has no retry episode', async () => {
  prepareReadDetails()
  render(<DurableRunDetails runId={readRunId} capabilities={readCapabilities} />)

  expect(await screen.findByText('1 Wait / 0 Timer / 0 Effect')).toBeVisible()
  expect(screen.queryByRole('region', { name: 'durable.retryDiagnostic' })).not.toBeInTheDocument()
})

it.each([
  { kind: 'work', label: 'durable.active', unavailable: 'durable.workUnavailable' },
  { kind: 'timeline', label: 'durable.timeline', unavailable: 'durable.timelineUnavailable' },
] as const)(
  'shows an unreadable $kind panel instead of an empty table, then recovers on retry',
  async ({ kind, label, unavailable }) => {
    prepareReadDetails()
    let rejectRead!: (reason: Error) => void
    const pendingRead = new Promise<never>((_, reject) => {
      rejectRead = reject
    })
    if (kind === 'timeline') {
      vi.mocked(api.listDurableTimelineEvents).mockReturnValueOnce(pendingRead)
    } else {
      vi.mocked(api.listDurableActiveWork).mockReturnValueOnce(pendingRead)
    }
    render(<DurableRunDetails runId={readRunId} capabilities={readCapabilities} />)

    const panel = screen.getByRole('region', { name: label })
    expect(within(panel).getByRole('status')).toHaveTextContent('durable.loadingList')
    expect(within(panel).queryByRole('table')).not.toBeInTheDocument()
    await act(async () => {
      rejectRead(new Error('Panel unavailable'))
    })
    expect(await within(panel).findByText(unavailable)).toBeVisible()
    expect(within(panel).queryByRole('table')).not.toBeInTheDocument()
    expect(screen.getAllByText('Panel unavailable')).toHaveLength(1)
    expect(screen.getByText('1 Wait / 0 Timer / 0 Effect')).toBeVisible()

    fireEvent.click(within(panel).getByRole('button', { name: 'common.retry' }))
    await waitFor(() => expect(within(panel).queryByText(unavailable)).not.toBeInTheDocument())
    expect(within(panel).getByRole('table')).toBeVisible()
    expect(screen.queryByText('Panel unavailable')).not.toBeInTheDocument()
  }
)

it.each([
  { kind: 'work', label: 'durable.active', unavailable: 'durable.workUnavailable' },
  { kind: 'timeline', label: 'durable.timeline', unavailable: 'durable.timelineUnavailable' },
] as const)(
  'retains the last successful $kind page when the next page fails',
  async ({ kind, label, unavailable }) => {
    prepareReadDetails()
    const timelinePage = (value: string, nextCursor: string | null): api.DurableTimeline => ({
      runId: readRunId,
      items: [
        {
          sequence: value === 'first-page' ? '1' : '2',
          eventCode: value,
          recordedAt: '2026-11-15T00:00:00Z',
        },
      ],
      snapshotSequence: '2',
      nextCursor,
    })
    const workPage = (
      value: string,
      nextCursor: string | null
    ): Awaited<ReturnType<typeof api.listDurableActiveWork>> => ({
      items: [
        {
          kind: 'WAIT',
          waitOccurrence: {
            elementId: value,
            occurrenceSequence: '1',
            frontierId: 'root',
            createdAt: '2026-11-15T00:00:00Z',
          },
        },
      ],
      nextCursor,
    })
    const read = kind === 'timeline' ? api.listDurableTimelineEvents : api.listDurableActiveWork
    if (kind === 'timeline') {
      vi.mocked(api.listDurableTimelineEvents)
        .mockResolvedValueOnce(timelinePage('first-page', 'page-2'))
        .mockRejectedValueOnce(new Error('Next page unavailable'))
        .mockResolvedValueOnce(timelinePage('second-page', null))
    } else {
      vi.mocked(api.listDurableActiveWork)
        .mockResolvedValueOnce(workPage('first-page', 'page-2'))
        .mockRejectedValueOnce(new Error('Next page unavailable'))
        .mockResolvedValueOnce(workPage('second-page', null))
    }
    render(<DurableRunDetails runId={readRunId} capabilities={readCapabilities} />)
    const panel = screen.getByRole('region', { name: label })
    expect(await within(panel).findByText('first-page')).toBeVisible()

    fireEvent.click(within(panel).getByRole('button', { name: 'durable.more' }))
    expect(await within(panel).findByText(unavailable)).toBeVisible()
    expect(within(panel).getByText('first-page')).toBeVisible()
    expect(within(panel).getByText('durable.lastSuccessfulPage')).toBeVisible()
    expect(within(panel).queryByRole('button', { name: 'durable.more' })).not.toBeInTheDocument()

    fireEvent.click(within(panel).getByRole('button', { name: 'common.retry' }))
    expect(await within(panel).findByText('second-page')).toBeVisible()
    expect(read).toHaveBeenLastCalledWith(readRunId, 'page-2')
    expect(within(panel).queryByText(unavailable)).not.toBeInTheDocument()
    expect(within(panel).queryByText('durable.lastSuccessfulPage')).not.toBeInTheDocument()
    expect(within(panel).queryByText('first-page')).not.toBeInTheDocument()
  }
)

it.each([
  { kind: 'work', label: 'durable.active', otherLabel: 'durable.timeline' },
  { kind: 'timeline', label: 'durable.timeline', otherLabel: 'durable.active' },
] as const)(
  'retries the failed $kind panel without replacing the other page or dismissing command feedback',
  async ({ kind, label, otherLabel }) => {
    prepareReadDetails()
    vi.mocked(api.getDurableDefinition).mockResolvedValue({
      runId: readRunId,
      namespace: 'default',
      processCode: 'order',
      version: 'v1',
      modelType: 'TBBPM',
      definitionDigest: 'definition-digest',
      xml: '<bpm code="order"/>',
    })
    const otherRead =
      kind === 'timeline' ? api.listDurableActiveWork : api.listDurableTimelineEvents
    const timelinePage = (value: string, nextCursor: string | null): api.DurableTimeline => ({
      runId: readRunId,
      items: [
        {
          sequence: value === 'first-page' ? '1' : '2',
          eventCode: value,
          recordedAt: '2026-11-15T00:00:00Z',
        },
      ],
      snapshotSequence: '2',
      nextCursor,
    })
    const workPage = (
      value: string,
      nextCursor: string | null
    ): Awaited<ReturnType<typeof api.listDurableActiveWork>> => ({
      items: [
        {
          kind: 'WAIT',
          waitOccurrence: {
            elementId: value,
            occurrenceSequence: '1',
            frontierId: 'root',
            createdAt: '2026-11-15T00:00:00Z',
          },
        },
      ],
      nextCursor,
    })
    if (kind === 'work') {
      vi.mocked(api.listDurableActiveWork).mockRejectedValueOnce(new Error('Panel unavailable'))
      vi.mocked(api.listDurableTimelineEvents)
        .mockResolvedValue(timelinePage('first-page', 'page-2'))
        .mockResolvedValueOnce(timelinePage('first-page', 'page-2'))
        .mockResolvedValueOnce(timelinePage('second-page', null))
    } else {
      vi.mocked(api.listDurableTimelineEvents).mockRejectedValueOnce(new Error('Panel unavailable'))
      vi.mocked(api.listDurableActiveWork)
        .mockResolvedValue(workPage('first-page', 'page-2'))
        .mockResolvedValueOnce(workPage('first-page', 'page-2'))
        .mockResolvedValueOnce(workPage('second-page', null))
    }
    vi.mocked(api.controlDurableRun).mockRejectedValueOnce(new Error('Command rejected'))
    render(
      <DurableRunDetails
        runId={readRunId}
        capabilities={{ ...readCapabilities, operatorEnabled: true }}
      />
    )

    const panel = screen.getByRole('region', { name: label })
    const otherPanel = screen.getByRole('region', { name: otherLabel })
    expect(await within(panel).findByText('Panel unavailable')).toBeVisible()
    fireEvent.click(within(otherPanel).getByRole('button', { name: 'durable.more' }))
    expect(await within(otherPanel).findByText('second-page')).toBeVisible()

    fireEvent.click(screen.getByRole('button', { name: 'durable.cancel' }))
    const dialog = await screen.findByRole('dialog')
    fireEvent.click(within(dialog).getByRole('button', { name: 'OK' }))
    expect(await screen.findByText('Command rejected')).toBeVisible()
    fireEvent.click(within(dialog).getByRole('button', { name: /^Cancel$/ }))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())

    fireEvent.click(within(panel).getByRole('button', { name: 'common.retry' }))
    await waitFor(() =>
      expect(within(panel).queryByText('Panel unavailable')).not.toBeInTheDocument()
    )
    expect(within(panel).getByRole('table')).toBeVisible()
    expect(within(otherPanel).getByText('second-page')).toBeVisible()
    expect(otherRead).toHaveBeenCalledTimes(2)
    expect(api.getDurableRun).toHaveBeenCalledTimes(1)
    expect(api.getDurableDefinition).toHaveBeenCalledTimes(1)
    expect(api.controlDurableRun).toHaveBeenCalledTimes(1)
    expect(screen.getByText('Command rejected')).toBeVisible()
  }
)
