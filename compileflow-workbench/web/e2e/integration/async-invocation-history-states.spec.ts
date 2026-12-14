import { expect, test, type BrowserContext, type Page } from '@playwright/test'

const recordedAt = '2026-12-11T12:00:00Z'
const invocation = {
  invocationId: '9cc0f9f6-783a-4a9f-b97c-82d70d9922a3',
  processCode: 'order-checkout-review',
  status: 'dead_letter',
  createdAt: recordedAt,
  updatedAt: recordedAt,
  currentAttemptCount: 3,
  totalAttemptCount: 3,
  maxAttempts: 3,
  redriveCount: 0,
  retryDelayMs: 0,
  routing: { namespace: 'default', effectiveVersion: 'release-2026.12.11' },
}
const attempt = {
  attemptId: 'history-attempt-3',
  invocationId: invocation.invocationId,
  sequence: '3',
  attemptNumber: 3,
  redriveCount: 0,
  outcome: 'failed',
  disposition: 'dead_lettered',
  workerId: 'history-evidence-worker',
  startedAt: recordedAt,
  finishedAt: recordedAt,
  durationMs: 20,
}
type AttemptReply = { status?: number; json: unknown }
const successfulHistory: AttemptReply = { json: { data: [attempt], hasMore: false } }
const failedHistory: AttemptReply = {
  status: 503,
  json: { message: 'Synthetic unavailable attempt history' },
}

function deferredReply() {
  let resolve!: (reply: AttemptReply) => void
  const promise = new Promise<AttemptReply>((complete) => {
    resolve = complete
  })
  return { promise, resolve }
}

const monitoringFixtures: Record<string, unknown> = {
  '/api/execution-capabilities': {
    target: 'PROCESS',
    environment: 'PREVIEW',
    admissionEnabled: false,
    previewEnabled: true,
    resultsEnabled: true,
    operatorEnabled: true,
    routeCompletion: 'AUTHORITY_VISIBLE',
  },
  '/api/monitoring/metrics': {
    scope: 'workbench_server',
    totalExecutions: 3,
    successExecutions: 0,
    failedExecutions: 3,
    averageDurationMs: 20,
    processesWithAliases: 1,
    timeRange: '24h',
    windowStart: recordedAt,
    windowEnd: recordedAt,
    timestamp: recordedAt,
  },
  '/api/monitoring/deploy-runtime': {
    available: false,
    started: false,
    timestamp: recordedAt,
    message: 'Read-only browser fixture: no installed runtime.',
  },
  '/api/monitoring/async-invocations': {
    status: 'healthy',
    checkedAt: recordedAt,
    concurrency: 1,
    deadLetterCount: 1,
    delayedQueuedCount: 0,
    dispatchedCount: 0,
    expiredRunningCount: 0,
    leaseDurationMs: 30000,
    localRunningCount: 0,
    oldestReadyAgeMs: 0,
    queuedCount: 0,
    readyQueuedCount: 0,
    runningCount: 0,
    succeededCount: 0,
    workerId: 'history-evidence-worker',
  },
  '/api/deployment-control/health': {
    status: 'UP',
    checkedAt: recordedAt,
    dispatcherRunning: true,
    expiredClaimCount: 0,
    failedCount: 0,
    outboxStateAvailable: true,
    pendingCount: 0,
    processingCount: 0,
  },
}

async function installReadOnlyFixtures(
  context: BrowserContext,
  replies: Array<AttemptReply | Promise<AttemptReply>>,
  summary = invocation,
  listInvocations?: (params: URLSearchParams) => unknown
) {
  const evidence = { blockedWrites: [] as string[], attemptReads: 0 }
  await context.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
  await context.route('**/api/**', async (route) => {
    const request = route.request()
    const pathname = new URL(request.url()).pathname
    if (request.method() !== 'GET') {
      evidence.blockedWrites.push(request.method() + ' ' + pathname)
      await route.abort()
      return
    }
    if (pathname === '/api/async-invocations/' + summary.invocationId + '/attempts') {
      const reply = await replies[evidence.attemptReads++]
      await route.fulfill(reply ?? { status: 500, json: { message: 'Unexpected attempts read' } })
    } else if (pathname === '/api/async-invocations/' + summary.invocationId) {
      await route.fulfill({ json: summary })
    } else if (pathname === '/api/async-invocations') {
      await route.fulfill({
        json: listInvocations?.(new URL(request.url()).searchParams) ?? {
          data: [summary],
          page: 1,
          pageSize: 20,
          total: 1,
        },
      })
    } else if (pathname in monitoringFixtures) {
      await route.fulfill({ json: monitoringFixtures[pathname] })
    } else if (pathname.startsWith('/api/monitoring/')) {
      await route.fulfill({ json: [] })
    } else {
      await route.continue()
    }
  })
  return evidence
}

async function openHistory(page: Page) {
  await page.goto('/operate/monitoring')
  const row = page.getByRole('row').filter({ hasText: invocation.invocationId })
  await row.getByRole('button', { name: /View$/ }).click()
  const drawer = page.getByRole('dialog', { name: 'Async invocation detail', exact: true })
  await expect(drawer).toBeVisible()
  return drawer
}

for (const width of [390, 1440]) {
  test(`invocation history recovers after its last page disappears at ${width}px`, async ({
    context,
    page,
  }, testInfo) => {
    await page.setViewportSize({ width, height: 900 })
    let total = 11
    const requestedPages: number[] = []
    const records = Array.from({ length: total }, (_, index) => ({
      ...invocation,
      invocationId: `page-recovery-${index}`,
      processCode: `remaining-process-${index}`,
    }))
    const evidence = await installReadOnlyFixtures(context, [], invocation, (params) => {
      const current = Number(params.get('page'))
      const pageSize = Number(params.get('pageSize'))
      requestedPages.push(current)
      return {
        data: records.slice(0, total).slice((current - 1) * pageSize, current * pageSize),
        page: current,
        pageSize,
        total,
      }
    })
    await page.goto('/operate/monitoring')
    const ledger = page.locator('section').filter({
      has: page.getByRole('heading', { name: 'Async invocation history', exact: true }),
    })
    const rows = ledger.locator('.ant-table-tbody > tr[data-row-key]')
    await expect(rows).toHaveCount(10)
    await ledger.locator('.ant-pagination-item[title="2"]').click()
    await expect(rows).toHaveCount(1)
    await expect(rows.first()).toContainText('remaining-process-10')

    total = 10
    await ledger.getByRole('button', { name: /Refresh$/ }).click()
    await expect(rows).toHaveCount(10)
    await expect(rows.first()).toContainText('remaining-process-0')
    await expect(ledger.locator('.ant-pagination-item-active')).toHaveAttribute('title', '1')
    expect(requestedPages.slice(-2)).toEqual([2, 1])
    expect(evidence.blockedWrites).toEqual([])
    await page.screenshot({
      path: testInfo.outputPath(`recovered-page-${width}.png`),
      fullPage: true,
    })
  })
}

for (const width of [390, 768]) {
  test(
    'invocation history keeps pending and failed reads distinct from empty at ' + width + 'px',
    async ({ context, page }, testInfo) => {
      await page.setViewportSize({ width, height: 900 })
      const firstRead = deferredReply()
      const refreshRead = deferredReply()
      const evidence = await installReadOnlyFixtures(context, [
        firstRead.promise,
        successfulHistory,
        refreshRead.promise,
        successfulHistory,
      ])
      const drawer = await openHistory(page)
      const empty = drawer.getByText('No execution attempts', { exact: true })
      const loading = drawer.getByRole('status')
      const failure = drawer.getByText('Could not load invocation details', { exact: true })
      const refresh = drawer.getByRole('button', { name: /Refresh$/ })
      const record = drawer.getByRole('listitem').filter({ hasText: attempt.workerId })

      await expect(loading).toHaveAttribute('aria-busy', 'true')
      await expect(loading).toContainText('Loading')
      await expect(empty).toHaveCount(0)
      await loading.scrollIntoViewIfNeeded()
      await page.screenshot({ path: testInfo.outputPath('history-pending-' + width + '.png') })

      firstRead.resolve(failedHistory)
      await expect(failure).toBeVisible()
      await expect(loading).toHaveCount(0)
      await expect(empty).toHaveCount(0)
      await page.screenshot({ path: testInfo.outputPath('history-error-' + width + '.png') })

      await drawer.getByRole('button', { name: 'Retry', exact: true }).click()
      await expect(record).toBeVisible()
      await expect(failure).toHaveCount(0)
      await expect(empty).toHaveCount(0)

      await refresh.click()
      await expect(refresh).toHaveClass(/ant-btn-loading/)
      await expect(record).toBeVisible()
      await expect(empty).toHaveCount(0)
      refreshRead.resolve(failedHistory)
      await expect(failure).toBeVisible()
      await expect(record).toBeVisible()

      await drawer.getByRole('button', { name: 'Retry', exact: true }).click()
      await expect.poll(() => evidence.attemptReads).toBe(4)
      await expect(refresh).not.toHaveClass(/ant-btn-loading/)
      await expect(failure).toHaveCount(0)
      await expect(record).toBeVisible()
      expect(evidence.attemptReads).toBe(4)
      expect(evidence.blockedWrites).toEqual([])
      await testInfo.attach('history-read-evidence.json', {
        body: JSON.stringify(evidence, null, 2),
        contentType: 'application/json',
      })
    }
  )

  test(
    'invocation history shows empty only after a successful zero-result read at ' + width + 'px',
    async ({ context, page }) => {
      await page.setViewportSize({ width, height: 900 })
      const firstRead = deferredReply()
      const evidence = await installReadOnlyFixtures(context, [firstRead.promise], {
        ...invocation,
        status: 'queued',
        currentAttemptCount: 0,
        totalAttemptCount: 0,
      })
      const drawer = await openHistory(page)
      const empty = drawer.getByText('No execution attempts', { exact: true })
      await expect(drawer.getByRole('status')).toHaveAttribute('aria-busy', 'true')
      await expect(empty).toHaveCount(0)

      firstRead.resolve({ json: { data: [], hasMore: false } })
      await expect(empty).toBeVisible()
      await expect(drawer.getByRole('status')).toHaveCount(0)
      await expect(
        drawer.getByText('Could not load invocation details', { exact: true })
      ).toHaveCount(0)
      expect(evidence.attemptReads).toBe(1)
      expect(evidence.blockedWrites).toEqual([])
    }
  )
}
