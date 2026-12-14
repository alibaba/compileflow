import type { APIRequestContext, Page } from '@playwright/test'
import { expect, test } from '@playwright/test'

import type { components } from '../../src/shared/contracts/generated/workbenchServerOpenApi'

import { completeWaitWithBundledSdk } from './support/durableSdk'
import { apiHeaders, browserUrl, serverUrl } from './support/integrationRuntime'
import { expectJson, postJson } from './support/workbenchApi'

type Schemas = components['schemas']
type Run = Schemas['DurableRunResponse']
type Effect = Schemas['DurableActiveEffect']
type Outbox = Schemas['DurableOutboxResponse']
type WorkPage = Schemas['DurablePageResponseDurableActiveWorkResponse']
type OutboxPage = Schemas['DurablePageResponseDurableOutboxResponse']
type Result = Schemas['DurableRunResultResponse']

type NetworkObservation = { at: number; method: string; path: string; status?: number }
const observations = new WeakMap<Page, NetworkObservation[]>()

function effectDefinition(code: string) {
  // A real admitted invocation with no external side effect. Removing from a new empty
  // queue throws, so the runtime must preserve its unknown outcome for manual review.
  return `<bpm code="${code}">
  <start id="start" g="0,0,32,32"><transition to="effect"/></start>
  <autoTask id="effect" name="Reviewable effect" g="100,0,120,40">
    <action type="class" execution="effect" class="java.util.ArrayDeque" method="remove"/>
    <transition to="end"/>
  </autoTask>
  <end id="end" g="280,0,32,32"/>
</bpm>`
}

function waitDefinition(code: string) {
  return `<bpm code="${code}">
  <start id="start" g="0,0,32,32"><transition to="wait"/></start>
  <waitTask id="wait" name="Await backend event" event="review.ready" g="100,0,120,40">
    <transition to="end"/>
  </waitTask>
  <end id="end" g="280,0,32,32"/>
</bpm>`
}

async function getJson<T>(request: APIRequestContext, path: string): Promise<T> {
  return expectJson<T>(await request.get(`${serverUrl}${path}`, { headers: apiHeaders() }))
}

async function admit(
  request: APIRequestContext,
  name: string,
  definition: (code: string) => string
) {
  const code = `workbench.operator.${crypto.randomUUID()}`
  const draft = await postJson<Schemas['ProcessDefinitionResponse']>(request, '/api/processes', {
    code,
    name,
    type: 'TBBPM',
    xml: definition(code),
    tags: [],
  })
  const version = await postJson<Schemas['ProcessVersionResponse']>(
    request,
    `/api/processes/${code}/publish`,
    { expectedRevision: draft.revision },
    { 'Idempotency-Key': crypto.randomUUID() }
  )
  const runId = crypto.randomUUID()
  const run = await postJson<Run>(request, '/api/durable/runs', {
    runId,
    processCode: code,
    routing: { version: version.version },
    params: {},
  })
  expect(run).toMatchObject({ runId, processCode: code, version: version.version })
  await test.info().attach('run-identity', {
    body: JSON.stringify({ runId, processCode: code, version: version.version }),
    contentType: 'application/json',
  })
  return { code, runId }
}

async function waitForReview(
  request: APIRequestContext,
  runId: string,
  previous?: Effect
): Promise<Effect> {
  let found: Effect | undefined
  await expect
    .poll(
      async () => {
        const work = await getJson<WorkPage>(request, `/api/durable/runs/${runId}/active-work`)
        found = work.items
          .filter((item) => item.kind === 'EFFECT')
          .map((item) => item.effect)
          .find(
            (effect) =>
              effect.status === 'UNKNOWN' &&
              Boolean(effect.reviewRequiredAt) &&
              (!previous ||
                (effect.effectId === previous.effectId &&
                  effect.dispatchAttempts > previous.dispatchAttempts &&
                  BigInt(effect.reviewRevision) > BigInt(previous.reviewRevision)))
          )
        return Boolean(found)
      },
      {
        timeout: 60_000,
        intervals: [250, 500, 1000],
        message: 'Real Effect requires manual review',
      }
    )
    .toBe(true)
  expect(found?.reviewReason).toBe('MANUAL_EFFECT_OUTCOME_UNKNOWN')
  return found!
}

async function openRun(page: Page, runId: string) {
  await page.goto(`${browserUrl}/operate/durable-runs?runId=${runId}`)
  await expect(page.getByRole('region', { name: 'Active work', exact: true })).toBeVisible()
}

async function refreshRun(page: Page) {
  const refresh = page.getByRole('button', { name: /Refresh$/ })
  await expect(refresh).not.toHaveClass(/ant-btn-loading/, { timeout: 45_000 })
  await refresh.click()
  await expect(refresh).not.toHaveClass(/ant-btn-loading/, { timeout: 45_000 })
}

async function resolveEffect(
  page: Page,
  runId: string,
  effect: Effect,
  decision: Schemas['Effect']['decision']
) {
  const active = page.getByRole('region', { name: 'Active work', exact: true })
  const row = active.getByRole('row').filter({
    has: page.getByText(effect.effectId, { exact: true }),
  })
  await row.getByRole('button', { name: 'Reconcile and resolve', exact: true }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog).toContainText(effect.effectId)
  const revision = dialog.locator('.ant-descriptions-row').filter({ hasText: 'Review revision' })
  await expect(revision).toContainText(effect.reviewRevision)
  await dialog.getByRole('combobox', { name: /Resolution decision$/ }).click()
  const labels = {
    CONFIRM_SUCCEEDED: 'Confirm external success',
    CONFIRM_NOT_EXECUTED_RETRY: 'Confirm not executed and retry',
    FAIL_RUN: 'Resolve as failed',
  } as const
  await page
    .locator('.ant-select-item-option-content')
    .getByText(labels[decision], { exact: true })
    .click()
  const reason = `Browser verified fixture: ${decision}`
  await dialog.getByLabel(/Reason$/).fill(reason)
  if (decision === 'CONFIRM_SUCCEEDED') {
    await dialog.getByLabel(/Confirmed successful result \(JSON\)$/).fill('{}')
  }
  const response = page.waitForResponse(
    (res) =>
      res.request().method() === 'POST' &&
      new URL(res.url()).pathname ===
        `/api/durable/runs/${runId}/effects/${effect.effectId}/resolve`
  )
  await dialog.getByRole('button', { name: /^(OK|确\s*定)$/ }).click()
  const received = await response
  expect(received.request().postDataJSON()).toMatchObject({
    expectedReviewRevision: effect.reviewRevision,
    decision,
    reason,
    ...(decision === 'CONFIRM_SUCCEEDED' ? { result: {} } : {}),
  })
  expect((await expectJson<Run>(received)).runId).toBe(runId)
  await expect(dialog).toBeHidden()
}

async function verifyTerminal(
  page: Page,
  request: APIRequestContext,
  runId: string,
  status: 'SUCCEEDED' | 'FAILED' | 'CANCELLED'
) {
  await expect
    .poll(async () => (await getJson<Run>(request, `/api/durable/runs/${runId}`)).status, {
      timeout: 45_000,
      intervals: [250, 500, 1000],
    })
    .toBe(status)
  await refreshRun(page)
  await expect(page.locator(`[data-status="${status}"]`)).toBeVisible()
  const result = await getJson<Result>(request, `/api/durable/runs/${runId}/result`)
  expect(result).toMatchObject({ runId, outcome: status })
  await page.getByRole('button', { name: 'Read result', exact: true }).click()
  const resultLabel = page.getByText(`Run result · ${status}`, { exact: true })
  await expect(resultLabel).toBeVisible()
  await resultLabel.click()
  const resultPanel = page.locator('.ant-collapse-item').filter({ has: resultLabel })
  await expect(resultPanel.locator('pre')).toBeVisible()
  expect(JSON.parse((await resultPanel.locator('pre').textContent())!)).toEqual(result)
  await expect(page.getByRole('button', { name: 'Request cancellation', exact: true })).toHaveCount(
    0
  )
}

test.beforeEach(async ({ page, request }) => {
  test.setTimeout(150_000)
  page.setDefaultTimeout(15_000)
  const network: NetworkObservation[] = []
  observations.set(page, network)
  page.on('request', (request) => {
    const path = new URL(request.url()).pathname
    if (path.startsWith('/api/')) network.push({ at: Date.now(), method: request.method(), path })
  })
  page.on('response', (response) => {
    const path = new URL(response.url()).pathname
    if (path.startsWith('/api/'))
      network.push({
        at: Date.now(),
        method: response.request().method(),
        path,
        status: response.status(),
      })
  })
  expect(browserUrl, 'A secured browser endpoint is required').toBeTruthy()
  const capabilities = await getJson(request, '/api/execution-capabilities')
  expect(capabilities).toMatchObject({
    target: 'DURABLE',
    admissionEnabled: true,
    operatorEnabled: true,
    resultsEnabled: true,
  })
  await page.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
})

test.afterEach(async ({ page }, info) => {
  await info.attach('browser-request-observations', {
    body: JSON.stringify(observations.get(page) ?? []),
    contentType: 'application/json',
  })
})

test('real Effect retry and confirmed success converge from browser decisions', async ({
  page,
  request,
}) => {
  const { runId } = await admit(request, 'Durable review and retry evidence', effectDefinition)
  const initial = await waitForReview(request, runId)
  await openRun(page, runId)
  await resolveEffect(page, runId, initial, 'CONFIRM_NOT_EXECUTED_RETRY')
  const retried = await waitForReview(request, runId, initial)
  await refreshRun(page)
  await resolveEffect(page, runId, retried, 'CONFIRM_SUCCEEDED')
  await verifyTerminal(page, request, runId, 'SUCCEEDED')
  await page.screenshot({
    path: test.info().outputPath('effect-confirmed-success.png'),
    fullPage: true,
  })
})

test('real Effect can be reconciled to a failed Run from the browser', async ({
  page,
  request,
}) => {
  const { runId } = await admit(request, 'Durable failed review evidence', effectDefinition)
  const effect = await waitForReview(request, runId)
  await openRun(page, runId)
  await resolveEffect(page, runId, effect, 'FAIL_RUN')
  await verifyTerminal(page, request, runId, 'FAILED')
  await page.screenshot({ path: test.info().outputPath('effect-failed-run.png'), fullPage: true })
})

test('backend SDK completion and replay become a successful Run in the browser', async ({
  page,
  request,
}) => {
  const { code, runId } = await admit(
    request,
    'Durable backend Wait completion evidence',
    waitDefinition
  )
  await expect
    .poll(
      async () => {
        const run = await getJson<Run>(request, `/api/durable/runs/${runId}`)
        return run.activeWork.waits
      },
      { timeout: 45_000, intervals: [250, 500, 1000] }
    )
    .toBe(1)
  await openRun(page, runId)
  await expect(page.getByRole('region', { name: 'Active work', exact: true })).toContainText(
    'review.ready'
  )
  expect(await completeWaitWithBundledSdk(runId)).toMatchObject({
    runId,
    completionAccepted: true,
    replayAccepted: true,
  })
  await verifyTerminal(page, request, runId, 'SUCCEEDED')
  const work = await getJson<WorkPage>(request, `/api/durable/runs/${runId}/active-work`)
  expect(work.items).toEqual([])
  const events = await getJson<OutboxPage>(
    request,
    `/api/durable/outbox?code=${encodeURIComponent(code)}`
  )
  expect(events.items.find((event) => event.eventType === 'WAIT_COMMITTED')).toMatchObject({
    runId,
    status: 'DELIVERED',
  })
  await page.screenshot({ path: test.info().outputPath('wait-sdk-completed.png'), fullPage: true })
})

test('real Wait and terminal Outbox decisions preserve their different authority contracts', async ({
  page,
  request,
}) => {
  const errors: string[] = []
  const credentialRequests: string[] = []
  page.on('pageerror', (error) => errors.push(error.message))
  page.on('request', (req) => {
    const path = new URL(req.url()).pathname
    if (path.startsWith('/api/') && req.headers()['x-api-key']) credentialRequests.push(path)
  })
  const { code, runId } = await admit(request, 'Durable Wait delivery evidence', waitDefinition)
  const readEvents = () =>
    getJson<OutboxPage>(request, `/api/durable/outbox?code=${encodeURIComponent(code)}`)
  let waitEvent: Outbox | undefined
  await expect
    .poll(
      async () => {
        waitEvent = (await readEvents()).items.find((event) => event.eventType === 'WAIT_COMMITTED')
        return waitEvent?.status
      },
      { timeout: 45_000, intervals: [250, 500, 1000] }
    )
    .toBe('PENDING')
  const work = await getJson<WorkPage>(request, `/api/durable/runs/${runId}/active-work`)
  expect(work.items).toEqual(
    expect.arrayContaining([
      expect.objectContaining({
        kind: 'WAIT',
        waitOccurrence: expect.objectContaining({ elementId: 'wait', event: 'review.ready' }),
      }),
    ])
  )
  // Public documents describe the event; the backend completion capability is never materialized here.
  expect(
    /waitToken|tokenDigest|notificationPayload|payloadBytes/.test(
      JSON.stringify({ work, waitEvent })
    )
  ).toBe(false)
  await openRun(page, runId)
  await expect(page.getByRole('region', { name: 'Active work', exact: true })).toContainText(
    'review.ready'
  )
  await page.getByRole('button', { name: 'Back to runs', exact: true }).click()
  await page.getByRole('tab', { name: 'Outbox', exact: true }).click()
  const waitRow = page.locator(`tr[data-row-key="${waitEvent!.eventId}"]`)
  await expect(waitRow).toContainText('PENDING')

  async function resolve(event: Outbox, decision: 'RETRY' | 'ABANDON') {
    const row = page.locator(`tr[data-row-key="${event.eventId}"]`)
    await row.getByRole('button', { name: 'Reconcile and resolve', exact: true }).click()
    const dialog = page.getByRole('dialog')
    await expect(dialog.getByText(event.eventId, { exact: true })).toBeVisible()
    await expect(dialog.getByText(runId, { exact: true })).toBeVisible()
    await expect(dialog.getByText(event.revision, { exact: true })).toBeVisible()
    if (event.eventType === 'WAIT_COMMITTED') {
      await expect(
        dialog.getByRole('radio', { name: 'Abandon delivery', exact: true })
      ).toHaveCount(0)
    }
    await dialog
      .getByRole('radio', {
        name: decision === 'RETRY' ? 'Retry delivery' : 'Abandon delivery',
        exact: true,
      })
      .check()
    const reason = `Browser delivery review: ${decision}`
    await dialog.getByLabel(/Reason$/).fill(reason)
    const response = page.waitForResponse(
      (res) =>
        res.request().method() === 'POST' &&
        new URL(res.url()).pathname === `/api/durable/runs/${runId}/outbox/${event.eventId}/resolve`
    )
    await dialog.getByRole('button', { name: /^(OK|确\s*定)$/ }).click()
    const received = await response
    expect(received.request().postDataJSON()).toEqual({
      expectedRevision: event.revision,
      decision,
      reason,
    })
    const result = await expectJson<Outbox>(received)
    expect(result).toMatchObject({
      runId,
      eventId: event.eventId,
      status: decision === 'ABANDON' ? 'ABANDONED' : 'PENDING',
    })
    await expect(dialog).toBeHidden()
    await expect(row).toContainText(result.status)
    expect(
      (await readEvents()).items.find((candidate) => candidate.eventId === event.eventId)
    ).toMatchObject({ status: result.status, revision: result.revision })
    return result
  }

  // RETRY of already-PENDING delivery is idempotent; an operator cannot revoke an active Wait.
  const retriedWait = await resolve(waitEvent!, 'RETRY')
  expect(retriedWait.revision).toBe(waitEvent!.revision)
  const forbidden = await request.post(
    `${serverUrl}/api/durable/runs/${runId}/outbox/${waitEvent!.eventId}/resolve`,
    {
      headers: apiHeaders(),
      data: {
        expectedRevision: retriedWait.revision,
        decision: 'ABANDON',
        reason: 'Verify authority guard',
      },
    }
  )
  expect(forbidden.status()).toBe(400)
  expect(
    (await readEvents()).items.find((event) => event.eventId === waitEvent!.eventId)
  ).toMatchObject({ status: 'PENDING', revision: retriedWait.revision })
  await page.screenshot({
    path: test.info().outputPath('wait-delivery-retry-only.png'),
    fullPage: true,
  })

  await waitRow.getByRole('link', { name: runId, exact: true }).click()
  await page.getByRole('button', { name: 'Request cancellation', exact: true }).click()
  const cancellation = page.getByRole('dialog')
  const response = page.waitForResponse(
    (res) =>
      res.request().method() === 'POST' &&
      new URL(res.url()).pathname === `/api/durable/runs/${runId}/cancel`
  )
  await cancellation.getByRole('button', { name: /^(OK|确\s*定)$/ }).click()
  expect((await expectJson<Run>(await response)).runId).toBe(runId)
  await expect(cancellation).toBeHidden()
  await verifyTerminal(page, request, runId, 'CANCELLED')
  await page.screenshot({ path: test.info().outputPath('wait-cancelled.png'), fullPage: true })

  const afterCancellation = await readEvents()
  expect(
    afterCancellation.items.find((event) => event.eventId === waitEvent!.eventId)
  ).toMatchObject({ status: 'ABANDONED' })
  let terminalEvent = afterCancellation.items.find((event) => event.eventType === 'RUN_CANCELLED')
  expect(terminalEvent?.status).toBe('PENDING')
  await page.getByRole('button', { name: 'Back to runs', exact: true }).click()
  await page.getByRole('tab', { name: 'Outbox', exact: true }).click()
  await expect(waitRow).toContainText('ABANDONED')
  await expect(
    waitRow.getByRole('button', { name: 'Reconcile and resolve', exact: true })
  ).toHaveCount(0)
  for (const decision of ['ABANDON', 'RETRY'] as const) {
    const revision = terminalEvent!.revision
    terminalEvent = await resolve(terminalEvent!, decision)
    expect(BigInt(terminalEvent.revision)).toBeGreaterThan(BigInt(revision))
  }
  expect(credentialRequests).toEqual([])
  expect(errors).toEqual([])
  await page.screenshot({
    path: test.info().outputPath('terminal-outbox-retried.png'),
    fullPage: true,
  })
})
