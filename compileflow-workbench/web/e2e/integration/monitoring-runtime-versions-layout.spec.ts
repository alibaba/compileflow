import { expect, test, type BrowserContext } from '@playwright/test'

const recordedAt = '2026-12-11T12:00:00Z'
const versions = [
  { id: 'normal', namespace: 'default', code: 'checkout-normal-release', version: '1.0.0' },
  {
    id: 'git-sha',
    namespace: 'default',
    code: 'checkout-git-release',
    version: 'a1b2c3d4'.repeat(5),
  },
  {
    id: 'sha256',
    namespace: 'default',
    code: 'checkout-digest-release',
    version: 'a1b2c3d4'.repeat(8),
  },
]
const runtime = {
  timestamp: recordedAt,
  available: true,
  started: true,
  topology: 'embedded',
  desiredAliasCount: 0,
  localReadyAliasCount: 0,
  pendingAliasCount: 0,
  failedAliasCount: 0,
  aliases: [],
  inflightCount: 0,
  inflightCapacity: 8,
  inflightAvailablePermits: 8,
  failureBackoffMs: 1000,
  retainedRuntimeCount: versions.length,
  inflightVersions: [],
  demandedVersions: versions,
  pendingReleaseVersions: [],
  backedOffVersions: [],
  deployedVersions: versions.map((version) => ({
    namespace: version.namespace,
    code: version.code,
    versions: [version.version],
  })),
}
const fixtures: Record<string, unknown> = {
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
    totalExecutions: 0,
    successExecutions: 0,
    failedExecutions: 0,
    averageDurationMs: 0,
    processesWithAliases: 0,
    timeRange: '24h',
    windowStart: recordedAt,
    windowEnd: recordedAt,
    timestamp: recordedAt,
  },
  '/api/monitoring/deploy-runtime': runtime,
  '/api/monitoring/async-invocations': {
    status: 'healthy',
    checkedAt: recordedAt,
    concurrency: 1,
    deadLetterCount: 0,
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
    workerId: 'read-only-layout-fixture',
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
  '/api/async-invocations': { data: [], page: 1, pageSize: 20, total: 0 },
}

async function installReadOnlyFixtures(context: BrowserContext) {
  const blockedWrites: string[] = []
  await context.addInitScript(() => localStorage.setItem('compileflow:language', 'en'))
  await context.route('**/api/**', async (route) => {
    const request = route.request()
    const pathname = new URL(request.url()).pathname
    if (request.method() !== 'GET') {
      blockedWrites.push(request.method() + ' ' + pathname)
      await route.abort()
    } else if (pathname in fixtures) {
      await route.fulfill({ json: fixtures[pathname] })
    } else if (pathname.startsWith('/api/monitoring/')) {
      await route.fulfill({ json: [] })
    } else {
      await route.continue()
    }
  })
  return blockedWrites
}

for (const width of [390, 768, 1440]) {
  test(
    'runtime process identities and full versions remain readable at ' + width + 'px',
    async ({ context, page }, testInfo) => {
      await page.setViewportSize({ width, height: 900 })
      const blockedWrites = await installReadOnlyFixtures(context)
      const pageErrors: string[] = []
      page.on('pageerror', (error) => pageErrors.push(error.message))
      await page.goto('/operate/monitoring')
      const measurements = []
      for (const surface of [
        { title: 'Required versions', prefix: '' },
        { title: 'Installed locally', prefix: 'default/' },
      ]) {
        const section = page.getByRole('region', { name: surface.title, exact: true })
        await expect(section).toBeVisible()
        for (const version of versions) {
          const code = section.getByText(surface.prefix + version.code, { exact: true })
          await expect(code).toBeVisible()
          const row = code.locator('..')
          await expect(row.locator('strong')).toHaveText(version.version)
          const measured = await code.evaluate((element) => {
            const rowElement = element.parentElement!
            const versionElement = rowElement.querySelector('strong')!
            const bounds = (target: Element) => {
              const box = target.getBoundingClientRect()
              const range = document.createRange()
              range.selectNodeContents(target)
              return {
                x: box.x,
                right: box.right,
                bottom: box.bottom,
                width: box.width,
                clientWidth: target.clientWidth,
                scrollWidth: target.scrollWidth,
                textOverflow: getComputedStyle(target).textOverflow,
                textBounds: Array.from(range.getClientRects()).map((rect) => ({
                  x: rect.x,
                  right: rect.right,
                  bottom: rect.bottom,
                })),
              }
            }
            return {
              row: bounds(rowElement),
              code: bounds(element),
              version: bounds(versionElement),
            }
          })
          expect(measured.code.width).toBeGreaterThan(80)
          for (const identity of [measured.code, measured.version]) {
            expect(identity.textOverflow).not.toBe('ellipsis')
            expect(identity.scrollWidth).toBeLessThanOrEqual(identity.clientWidth + 1)
            for (const line of identity.textBounds) {
              expect(line.x).toBeGreaterThanOrEqual(measured.row.x - 1)
              expect(line.right).toBeLessThanOrEqual(measured.row.right + 1)
              expect(line.bottom).toBeLessThanOrEqual(measured.row.bottom + 1)
            }
          }
          measurements.push({
            surface: surface.title,
            processCode: version.code,
            versionLength: version.version.length,
            ...measured,
          })
        }
        await section.screenshot({
          path: testInfo.outputPath(
            surface.title.toLowerCase().replaceAll(' ', '-') + '-' + width + '.png'
          ),
        })
      }
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(width)
      expect(blockedWrites).toEqual([])
      expect(pageErrors).toEqual([])
      await testInfo.attach('runtime-version-layout.json', {
        body: JSON.stringify({ width, measurements, blockedWrites, pageErrors }, null, 2),
        contentType: 'application/json',
      })
    }
  )
}
