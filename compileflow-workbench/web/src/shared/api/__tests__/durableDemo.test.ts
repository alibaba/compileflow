import { describe, expect, it, vi } from 'vitest'

import apiClient from '../client'
import {
  controlDurableRun,
  getDurableDefinition,
  getDurableResult,
  getDurableRun,
  listDurableActiveWork,
  listDurableOutboxEvents,
  listDurableRuns,
  listDurableTimelineEvents,
  resolveDurableEffect,
  resolveDurableOutbox,
  startDurablePreview,
  startDurableRun,
} from '../durable'

vi.mock('@/shared/config/buildConfig', async (original) => ({
  ...(await original<typeof import('@/shared/config/buildConfig')>()),
  isStandaloneMode: () => true,
}))
vi.mock('../client', () => ({ default: { get: vi.fn(), post: vi.fn() } }))

const research = 'agent-research-tbbpm'
const sample = (n: number) => '10000000-0000-4000-8000-00000000000' + n
const submit = (processCode: string, version: string) =>
  startDurableRun({
    runId: crypto.randomUUID(),
    processCode,
    routing: { version },
    paramsJson: '{}',
  })

describe('standalone Durable simulation', () => {
  it('links the cross-day wait to the frozen XML and protects it behind the control revision', async () => {
    const id = sample(1)
    const first = await listDurableRuns({ code: research, statuses: 'WAITING', limit: 1 })
    expect(first.items[0]?.runId).toBe(id)
    const definition = await getDurableDefinition(id)
    expect(definition.xml).toContain('id="reviewBrief"')
    expect(definition.definitionDigest).toMatch(/^[a-f0-9]{64}$/)
    const timeline = await listDurableTimelineEvents(id)
    expect(
      Date.parse(timeline.items[timeline.items.length - 1]!.recordedAt) -
        Date.parse(timeline.items[0]!.recordedAt)
    ).toBeGreaterThan(24 * 3600000)
    expect((await getDurableResult(id)).outcome).toBe('NOT_COMPLETED')
    const wait = (await listDurableActiveWork(id)).items[0]!.waitOccurrence!
    expect(wait).toMatchObject({ event: 'research.approved', elementId: 'reviewBrief' })
    const demo = await import('../durableDemo')
    const paused = await controlDurableRun(id, 'pause', '0', 'Review')
    expect(paused.control.state).toBe('PAUSED')
    expect(() => demo.advance(id, String(wait.frontierId), '0')).toThrow()
    await expect(controlDurableRun(id, 'resume', '0', 'replica')).rejects.toThrow()
    const resumed = await controlDurableRun(id, 'resume', paused.control.revision, 'Reviewed')
    demo.advance(id, String(wait.frontierId), resumed.control.revision)
    expect((await getDurableRun(id)).status).toBe('SUCCEEDED')
    expect((await listDurableActiveWork(id)).items).toHaveLength(0)
    expect(
      (await listDurableTimelineEvents(id)).items.slice(-2).map((item) => item.eventCode)
    ).toEqual(['WAIT_COMPLETED', 'RUN_SUCCEEDED'])
    expect((await getDurableResult(id)).json).toContain('approved')
    expect(() => demo.advance(id, String(wait.frontierId), resumed.control.revision)).toThrow()
  })

  it('selects a published version once, keeps one run on resubmission and retains exact input text', async () => {
    const request = {
      runId: crypto.randomUUID(),
      processCode: research,
      routing: { alias: 'production' },
      paramsJson: '{"amount":9007199254740993}',
    }
    const run = await startDurableRun(request)
    expect(await startDurableRun(request)).toEqual(run)
    await expect(startDurableRun({ ...request, paramsJson: '{}' })).rejects.toThrow()
    expect((await getDurableDefinition(run.runId)).aliasOrigin?.alias).toBe('production')
    const wait = (await listDurableActiveWork(run.runId)).items[0]!.waitOccurrence!
    ;(await import('../durableDemo')).advance(run.runId, String(wait.frontierId), '0')
    expect((await getDurableResult(run.runId)).json).toContain('9007199254740993')
    await expect(submit(research, 'missing')).rejects.toThrow()
  })

  it('uses the actual BPMN message and can cancel a pending order', async () => {
    const run = await submit('order-approval-bpmn', '1.2.0')
    const wait = (await listDurableActiveWork(run.runId)).items[0]!.waitOccurrence
    expect(wait?.event).toBe('order.approved')
    await controlDurableRun(run.runId, 'cancel', '0', '')
    expect((await getDurableResult(run.runId)).outcome).toBe('CANCELLED')
    expect((await listDurableActiveWork(run.runId)).items).toEqual([])
  })

  it('advances a timer and lets an inline preview keep its own source', async () => {
    const run = await submit('refund-workflow-tbbpm', '1.1.0')
    const timer = (await listDurableActiveWork(run.runId)).items[0]!.timer!
    expect(timer.elementId).toBe('refundDelay')
    const demo = await import('../durableDemo')
    demo.advance(run.runId, String(timer.frontierId), '0')
    expect((await getDurableResult(run.runId)).outcome).toBe('SUCCEEDED')
    const xml = '<bpm code="demo"><start id="a"><transition to="b"/></start><end id="b"/></bpm>'
    const preview = await startDurablePreview({
      runId: crypto.randomUUID(),
      modelType: 'TBBPM',
      code: 'demo',
      xml,
      paramsJson: '{}',
    })
    expect(await getDurableDefinition(preview.runId)).toMatchObject({ xml, version: null })
    expect((await getDurableResult(preview.runId)).outcome).toBe('SUCCEEDED')
  })

  it.each(['CONFIRM_SUCCEEDED', 'CONFIRM_NOT_EXECUTED_RETRY', 'FAIL_RUN'])(
    'resolves payment review once with %s',
    async (decision) => {
      const { runId } = await submit('payment-process-tbbpm', '2.0.1')
      const effect = (await listDurableActiveWork(runId)).items[0]!.effect!
      const request = {
        expectedReviewRevision: effect.reviewRevision,
        reason: 'Checked receipt',
        decision,
        resultJson: '{"amount":1.00}',
      }
      await expect(
        resolveDurableEffect(runId, effect.effectId, { ...request, expectedReviewRevision: '0' })
      ).rejects.toThrow()
      const reviewed = await resolveDurableEffect(runId, effect.effectId, request)
      expect(reviewed.status).toBe(decision === 'FAIL_RUN' ? 'FAILED' : 'SUCCEEDED')
      if (decision === 'CONFIRM_SUCCEEDED')
        expect((await getDurableResult(runId)).json).toContain('1.00')
      await expect(resolveDurableEffect(runId, effect.effectId, request)).rejects.toThrow()
    }
  )

  it('keeps an unresolved charge open until review, preserving the original cancellation intent', async () => {
    const { runId } = await submit('payment-process-tbbpm', '2.0.1')
    const pending = await controlDurableRun(runId, 'cancel', '0', '')
    expect(pending.activeWork.unknownEffects).toBe(1)
    const effect = (await listDurableActiveWork(runId)).items[0]!.effect!
    const closed = await resolveDurableEffect(runId, effect.effectId, {
      expectedReviewRevision: effect.reviewRevision,
      reason: 'Verified',
      decision: 'CONFIRM_SUCCEEDED',
    })
    expect(closed.status).toBe('CANCELLED')
    expect(closed.termination?.intentId).toBe(pending.termination?.intentId)
  })

  it('keeps outbox delivery separate from the run outcome and rejects stale decisions', async () => {
    const event = (await listDurableOutboxEvents('order-approval-bpmn')).items.find(
      (item) => item.status === 'PENDING'
    )!
    const { runId, eventId } = event
    const request = { expectedRevision: event.revision, decision: 'ABANDON', reason: 'Stopped' }
    const stopped = await resolveDurableOutbox(runId, eventId, request)
    expect(stopped.status).toBe('ABANDONED')
    await expect(resolveDurableOutbox(runId, eventId, request)).rejects.toThrow()
    await resolveDurableOutbox(runId, eventId, {
      ...request,
      expectedRevision: stopped.revision,
      decision: 'RETRY',
    })
    expect(
      (await listDurableOutboxEvents()).items.find((item) => item.eventId === eventId)?.status
    ).toBe('DELIVERED')
    expect((await getDurableRun(runId)).status).toBe('WAITING')
    expect(apiClient.get).not.toHaveBeenCalled()
    expect(apiClient.post).not.toHaveBeenCalled()
  })
})
